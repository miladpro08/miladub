package com.miladub.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Plays synthesized Persian speech with AudioTrack (float PCM, mono).
 *
 * The audio is marked ALLOW_CAPTURE_BY_NONE and the manifest also disables
 * playback capture for this app, so the dub can never be captured again by
 * miladub's own internal-audio recorder. This prevents feedback loops.
 */
class AudioPlayer {
    private val lock = ReentrantLock()
    private val hasAudio = lock.newCondition()
    private val queue = ArrayDeque<FloatArray>()
    @Volatile
    private var running = false
    private var thread: Thread? = null

    /** Starts (or restarts) playback at [rate] Hz. Safe to call from any thread. */
    fun start(rate: Int) {
        stop()
        lock.withLock {
            running = true
            thread = Thread({ playbackLoop(rate) }, "miladub-tts-play").also { it.start() }
        }
    }

    /**
     * Queues a clip. With [dropOld] the player keeps at most two clips pending
     * and discards older ones, which keeps live dubbing close to real time.
     */
    fun enqueue(samples: FloatArray, dropOld: Boolean = true) {
        if (samples.isEmpty()) return
        lock.withLock {
            if (!running) return
            if (dropOld) {
                while (queue.size >= 2) queue.removeFirst()
            }
            queue.addLast(samples)
            hasAudio.signalAll()
        }
    }

    fun stop() {
        val t: Thread?
        lock.withLock {
            running = false
            queue.clear()
            hasAudio.signalAll()
            t = thread
            thread = null
        }
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(1500) }
        }
    }

    private fun playbackLoop(rate: Int) {
        val minBuf = AudioTrack.getMinBufferSize(
            rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT
        )
        if (minBuf <= 0) {
            Log.w(TAG, "AudioTrack does not support float PCM at $rate Hz")
            return
        }
        val bufferSize = maxOf(minBuf * 2, rate / 4 * 4)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .setSampleRate(rate)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        try {
            track.play()
            while (true) {
                var clip: FloatArray? = null
                lock.withLock {
                    while (running && queue.isEmpty()) {
                        hasAudio.await(500, TimeUnit.MILLISECONDS)
                    }
                    if (!running) return
                    clip = queue.removeFirstOrNull()
                }
                val samples = clip ?: continue
                var offset = 0
                while (offset < samples.size) {
                    if (!running) return
                    val written = track.write(samples, offset, samples.size - offset, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    offset += written
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "Playback failed", e)
        } finally {
            runCatching { track.pause() }
            runCatching { track.flush() }
            runCatching { track.release() }
        }
    }

    companion object {
        private const val TAG = "AudioPlayer"
    }
}
