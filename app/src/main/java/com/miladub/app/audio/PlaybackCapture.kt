package com.miladub.app.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.util.Log
import kotlin.math.abs
import kotlin.math.max

/**
 * Captures other apps' media playback (Android 10+ AudioPlaybackCapture API).
 * The microphone is never used. The stream is delivered as 16 kHz mono floats.
 */
class PlaybackCapture(
    private val projection: MediaProjection,
    private val onSamples: (FloatArray) -> Unit,
    private val onError: (String) -> Unit,
    private val onSilenceChanged: (Boolean) -> Unit
) {
    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()

        var rec = buildRecord(config, 16000)
        var rate = 16000
        if (rec == null) {
            rec = buildRecord(config, 48000)
            rate = 48000
        }
        if (rec == null) {
            onError("Could not open internal audio capture on this phone.")
            return false
        }
        record = rec
        return try {
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                runCatching { rec.release() }
                record = null
                onError("Internal audio capture did not start. Please try again.")
                return false
            }
            running = true
            thread = Thread({ readLoop(rec, rate) }, "miladub-capture").also { it.start() }
            true
        } catch (e: Exception) {
            Log.e(TAG, "Capture start failed", e)
            runCatching { rec.release() }
            record = null
            onError("Internal audio capture failed: ${e.message ?: "unknown error"}")
            false
        }
    }

    @SuppressLint("MissingPermission")
    private fun buildRecord(config: AudioPlaybackCaptureConfiguration, rate: Int): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        return try {
            val rec = AudioRecord.Builder()
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build()
                )
                .setBufferSizeInBytes(max(minBuf * 2, rate / 5 * 2))
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                runCatching { rec.release() }
                null
            } else {
                rec
            }
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord init failed at $rate Hz", e)
            null
        }
    }

    private fun readLoop(rec: AudioRecord, rate: Int) {
        val chunk = ShortArray(rate / 10) // 100 ms
        val resampler = if (rate == 16000) null else StreamingResampler(rate, 16000)
        var silentSeconds = 0f
        var reportedSilence = false
        try {
            while (running) {
                val n = rec.read(chunk, 0, chunk.size)
                if (n < 0) {
                    if (running) onError("Internal audio capture stopped (error $n).")
                    break
                }
                if (n == 0) {
                    Thread.sleep(5)
                    continue
                }
                var peak = 0
                val floats = FloatArray(n) {
                    val s = chunk[it].toInt()
                    if (abs(s) > peak) peak = abs(s)
                    s / 32768f
                }
                val out = resampler?.process(floats) ?: floats

                // A source app that blocks capture delivers an exact digital
                // silence stream from the playback-capture API.
                if (peak < ZERO_PEAK) {
                    silentSeconds += n.toFloat() / rate
                    if (!reportedSilence && silentSeconds >= SILENCE_REPORT_SECONDS) {
                        reportedSilence = true
                        onSilenceChanged(true)
                    }
                } else {
                    silentSeconds = 0f
                    if (reportedSilence) {
                        reportedSilence = false
                        onSilenceChanged(false)
                    }
                }
                if (out.isNotEmpty()) onSamples(out)
            }
        } catch (e: Exception) {
            if (running) {
                Log.e(TAG, "Capture loop failed", e)
                onError("Internal audio capture failed: ${e.message ?: "unknown error"}")
            }
        }
    }

    fun stop() {
        running = false
        val rec = record
        record = null
        runCatching { rec?.stop() }
        val t = thread
        thread = null
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(1500) }
        }
        runCatching { rec?.release() }
    }

    companion object {
        private const val TAG = "PlaybackCapture"
        private const val ZERO_PEAK = 1 // int16 peak of 0 = exact silence
        private const val SILENCE_REPORT_SECONDS = 6f
    }
}
