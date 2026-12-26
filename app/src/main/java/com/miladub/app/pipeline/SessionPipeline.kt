package com.miladub.app.pipeline

import android.util.Log
import com.miladub.app.audio.AudioPlayer
import com.miladub.app.vad.SpeechSegmenter
import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Live dubbing session: VAD segmentation -> ASR -> translation -> TTS.
 * Audio capture and TTS playback run on separate threads; the worker thread
 * processes completed speech segments in order.
 */
class SessionPipeline(
    private val engines: Engines,
    private val listener: Listener,
    private val speed: Float = 1.0f
) : Closeable {

    interface Listener {
        fun onResult(result: SegmentResult, latencyMs: Long)
        fun onBacklogDropped()
    }

    private val processor = DubProcessor(engines)
    private val segmenter = SpeechSegmenter(engines.vadModel)
    private val queue = ArrayBlockingQueue<FloatArray>(3)
    private val speechQueue = ArrayBlockingQueue<SegmentResult>(2)
    private val player = AudioPlayer()

    @Volatile
    private var running = false
    private var worker: Thread? = null
    private var synthesisWorker: Thread? = null

    fun start() {
        if (running) return
        running = true
        player.start(engines.tts.sampleRate)
        synthesisWorker = Thread({ synthesisLoop() }, "miladub-synthesis").also { it.start() }
        worker = Thread({ workLoop() }, "miladub-pipeline").also { it.start() }
    }

    /** Called on the audio capture thread. */
    fun acceptSamples(samples: FloatArray) {
        if (!running) return
        try {
            segmenter.accept(samples) { _, segment -> enqueue(segment) }
        } catch (e: Exception) {
            Log.w(TAG, "VAD failed", e)
        }
    }

    private fun enqueue(segment: FloatArray) {
        if (queue.remainingCapacity() == 0) {
            queue.poll()
            listener.onBacklogDropped()
        }
        queue.offer(segment)
    }

    private fun workLoop() {
        while (running) {
            val segment = try {
                queue.poll(200, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                break
            } ?: continue
            if (!running) break

            try {
                val prepared = processor.prepare(segment, SAMPLE_RATE) ?: continue
                if (!running) break
                if (!speechQueue.offer(prepared)) {
                    speechQueue.poll()
                    listener.onBacklogDropped()
                    speechQueue.offer(prepared)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Recognition/translation failed", e)
            }
        }
    }

    private fun synthesisLoop() {
        while (running) {
            val prepared = try {
                speechQueue.poll(200, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                break
            } ?: continue
            if (!running) break
            try {
                val result = processor.synthesize(prepared, speed)
                if (!running) break
                val latency = result.asrMs + result.pivotMs + result.mtMs + result.ttsMs
                listener.onResult(result, latency)
                if (result.ttsSamples.isNotEmpty()) player.enqueue(result.ttsSamples, dropOld = true)
            } catch (e: Exception) {
                Log.e(TAG, "Synthesis failed", e)
            }
        }
    }

    /** Stops the worker and releases native resources. Call after capture has stopped. */
    override fun close() {
        running = false
        worker?.interrupt()
        synthesisWorker?.interrupt()
        // Called from the service's IO executor after capture has stopped.
        // Do not release native models until both workers have exited.
        for (t in listOf(worker, synthesisWorker)) {
            if (t != null && t !== Thread.currentThread()) {
                var interrupted = false
                while (t.isAlive) {
                    try { t.join() } catch (e: InterruptedException) { interrupted = true }
                }
                if (interrupted) Thread.currentThread().interrupt()
            }
        }
        worker = null
        synthesisWorker = null
        queue.clear()
        speechQueue.clear()
        player.stop()
        runCatching { segmenter.close() }
    }

    companion object {
        private const val TAG = "SessionPipeline"
        const val SAMPLE_RATE = 16000
    }
}
