package com.miladub.app.vad

import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.Closeable
import java.io.File
import java.util.Arrays

/**
 * Wraps sherpa-onnx Silero VAD. Feed 16 kHz mono samples; completed speech
 * segments are returned with their start sample counted from the beginning of
 * the stream. Not thread-safe: call from one thread.
 */
class SpeechSegmenter(vadModel: File, val sampleRate: Int = 16000) : Closeable {
    private val vad = Vad(
        assetManager = null,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadModel.absolutePath,
                threshold = 0.5f,
                minSilenceDuration = 0.35f,
                minSpeechDuration = 0.25f,
                windowSize = WINDOW,
                maxSpeechDuration = 6.0f
            ),
            sampleRate = sampleRate,
            numThreads = 1,
            provider = "cpu",
            debug = false
        )
    )
    private val window = FloatArray(WINDOW)
    private var windowLen = 0

    fun accept(samples: FloatArray, onSegment: (startSample: Int, samples: FloatArray) -> Unit) {
        var offset = 0
        while (offset < samples.size) {
            val take = minOf(WINDOW - windowLen, samples.size - offset)
            System.arraycopy(samples, offset, window, windowLen, take)
            windowLen += take
            offset += take
            if (windowLen == WINDOW) {
                vad.acceptWaveform(window)
                windowLen = 0
                drain(onSegment)
            }
        }
    }

    fun flush(onSegment: (startSample: Int, samples: FloatArray) -> Unit) {
        if (windowLen > 0) {
            Arrays.fill(window, windowLen, WINDOW, 0f)
            vad.acceptWaveform(window)
            windowLen = 0
            drain(onSegment)
        }
        vad.flush()
        drain(onSegment)
    }

    private fun drain(onSegment: (startSample: Int, samples: FloatArray) -> Unit) {
        while (!vad.empty()) {
            val segment = vad.front()
            vad.pop()
            if (segment.samples.isNotEmpty()) {
                onSegment(segment.start, segment.samples)
            }
        }
    }

    override fun close() {
        runCatching { vad.release() }
    }

    companion object {
        const val WINDOW = 512 // 32 ms at 16 kHz, required by Silero VAD
    }
}
