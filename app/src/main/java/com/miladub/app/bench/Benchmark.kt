package com.miladub.app.bench

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.miladub.app.audio.WavUtils
import com.miladub.app.pipeline.DubProcessor
import com.miladub.app.pipeline.Engines
import com.miladub.app.pipeline.SegmentResult
import java.util.Locale

/**
 * On-phone benchmark of the complete chain on a 6.6 s English speech clip
 * bundled in assets: Whisper ASR -> Marian en-fa -> Persian TTS.
 * Results can be shared as text from the main screen.
 */
object Benchmark {

    fun run(context: Context, onStage: (String) -> Unit): String {
        val app = context.applicationContext
        val engines = Engines.load(app)
        try {
            val samples = app.assets.open("benchmark_en.wav").use { WavUtils.readPcm16Mono(it, 16000) }
            val audioSec = samples.size / 16000f
            val processor = DubProcessor(engines)
            val lines = ArrayList<String>()

            lines += "miladub benchmark v1.0.0"
            lines += "Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})"
            lines += "Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
            lines += "ABI: ${Build.SUPPORTED_ABIS.joinToString(", ")}"
            lines += "CPU cores: ${Runtime.getRuntime().availableProcessors()}"
            lines += "Threads: ASR ${Engines.recommendedThreads()}, translation 2, TTS 2"
            lines += "Clip: ${fmt(audioSec)} s of English speech"
            lines += "Models: Whisper tiny int8, Marian en-fa int8, Piper fa_IR gyro int8"
            lines += ""

            onStage("warming up models")
            runCatching { processor.process(samples, 16000, 1.0f) }

            val runs = 3
            var asrTotal = 0L
            var pivotTotal = 0L
            var mtTotal = 0L
            var ttsTotal = 0L
            var endToEndTotal = 0L
            var last: SegmentResult? = null

            for (i in 1..runs) {
                onStage("run $i of $runs")
                val started = SystemClock.elapsedRealtime()
                val result = processor.process(samples, 16000, 1.0f)
                    ?: throw IllegalStateException("The benchmark clip was not recognized.")
                val endToEnd = SystemClock.elapsedRealtime() - started
                last = result
                asrTotal += result.asrMs
                pivotTotal += result.pivotMs
                mtTotal += result.mtMs
                ttsTotal += result.ttsMs
                endToEndTotal += endToEnd
                val processing = result.asrMs + result.pivotMs + result.mtMs + result.ttsMs
                lines += "Run $i: ASR ${result.asrMs} ms, pivot pass ${result.pivotMs} ms, translation ${result.mtMs} ms, TTS ${result.ttsMs} ms | processing $processing ms, end-to-end $endToEnd ms"
            }

            val avgAsr = asrTotal / runs
            val avgPivot = pivotTotal / runs
            val avgMt = mtTotal / runs
            val avgTts = ttsTotal / runs
            val avgEnd = endToEndTotal / runs
            lines += ""
            lines += "Average: ASR $avgAsr ms, pivot $avgPivot ms, translation $avgMt ms, TTS $avgTts ms"
            lines += "Average end-to-end: $avgEnd ms for ${fmt(audioSec)} s of speech"
            lines += "Real-time factor (end-to-end / audio): ${fmt(avgEnd / (audioSec * 1000f))}"
            lines += "Detected language: ${last?.sourceLang ?: "?"}"
            lines += "Transcript: ${last?.transcript ?: ""}"
            val pivot = last?.pivotEnglish
            if (pivot != null && pivot != last?.transcript) lines += "English pivot: $pivot"
            lines += "Persian: ${last?.persian ?: ""}"
            val ttsSec = (last?.ttsSamples?.size ?: 0) / (last?.ttsSampleRate ?: 22050).toFloat()
            lines += "Persian speech generated: ${fmt(ttsSec)} s"
            lines += ""
            lines += "Note: this clip is English, so no extra Whisper translate pass is timed. A real-time factor below 1.0 means the phone processes audio faster than real time."
            return lines.joinToString("\n")
        } finally {
            runCatching { engines.close() }
        }
    }

    private fun fmt(v: Float): String = String.format(Locale.US, "%.2f", v)
}
