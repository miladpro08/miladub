package com.miladub.app.pipeline

import android.os.SystemClock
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
    private val player = AudioPlayer()

    @Volatile
    private var running = false
    private var worker: Thread? = null

    fun start() {
        if (running) return
        running = true
        player.start(engines.tts.sampleRate)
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
                val start = SystemClock.elapsedRealtime()
                val result = processor.process(segment, SAMPLE_RATE, speed)
                val latency = SystemClock.elapsedRealtime() - start
                if (result != null && running) {
                    listener.onResult(result, latency)
                    if (result.ttsSamples.isNotEmpty()) {
                        player.enqueue(result.ttsSamples, dropOld = true)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Segment processing failed", e)
            }
        }
    }

    /** Stops the worker and releases native resources. Call after capture has stopped. */
    override fun close() {
        running = false
        worker?.interrupt()
        val t = worker
        worker = null
        if (t != null && t !== Thread.currentThread()) {
            // Wait for an in-flight segment so native models are never released
            // while the worker is still inside them.
            runCatching { t.join(30_000) }
        }
        player.stop()
        runCatching { segmenter.close() }
    }

    companion object {
        private const val TAG = "SessionPipeline"
        const val SAMPLE_RATE = 16000
    }
}
