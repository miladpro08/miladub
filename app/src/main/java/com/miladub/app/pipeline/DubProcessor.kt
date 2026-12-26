package com.miladub.app.pipeline

import android.os.SystemClock
import kotlin.math.sqrt

data class SegmentResult(
    val sourceLang: String,
    val transcript: String,
    /** English text used as the translation input, or null for Persian source. */
    val pivotEnglish: String?,
    val persian: String,
    val ttsSamples: FloatArray,
    val ttsSampleRate: Int,
    val audioMs: Long,
    val asrMs: Long,
    val pivotMs: Long,
    val mtMs: Long,
    val ttsMs: Long
)

/**
 * One speech segment -> Persian text and Persian speech.
 *
 * Language routing:
 *  - Persian: use the transcript directly (no translation).
 *  - English: transcript -> Marian en-fa.
 *  - Any other language Whisper knows: Whisper translate -> English -> Marian en-fa.
 */
class DubProcessor(private val engines: Engines) {

    /** Sequential entry point for file mode and benchmarks. */
    fun process(samples: FloatArray, sampleRate: Int = 16000, speed: Float = 1.0f): SegmentResult? {
        val prepared = prepare(samples, sampleRate) ?: return null
        return synthesize(prepared, speed)
    }

    /** ASR and translation only. Called by the live recognition worker. */
    fun prepare(samples: FloatArray, sampleRate: Int = 16000): SegmentResult? {
        if (samples.isEmpty()) return null
        val audioMs = samples.size * 1000L / sampleRate
        if (rms(samples) < MIN_RMS) return null

        var t = SystemClock.elapsedRealtime()
        val asrResult = engines.asr.run(samples, sampleRate)
        val asrMs = SystemClock.elapsedRealtime() - t
        val lang = asrResult.lang.lowercase()
        val transcript = asrResult.text.trim()
        if (transcript.isEmpty() || looksLikeHallucination(transcript, lang)) return null

        val persian: String
        val pivot: String?
        var pivotMs = 0L
        var mtMs = 0L

        if (lang == "fa") {
            persian = transcript
            pivot = null
        } else {
            val english: String
            if (lang == "en" || lang.startsWith("en-")) {
                english = transcript
            } else {
                t = SystemClock.elapsedRealtime()
                english = engines.translateAsr().run(samples, sampleRate).text.trim()
                pivotMs = SystemClock.elapsedRealtime() - t
            }
            if (english.isEmpty() || looksLikeHallucination(english, lang)) return null
            pivot = english
            t = SystemClock.elapsedRealtime()
            val translated = engines.translator.translate(english).trim()
            mtMs = SystemClock.elapsedRealtime() - t
            if (translated.isEmpty()) return null
            persian = translated
        }

        return SegmentResult(
            sourceLang = lang,
            transcript = transcript,
            pivotEnglish = pivot,
            persian = persian,
            ttsSamples = FloatArray(0),
            ttsSampleRate = 0,
            audioMs = audioMs,
            asrMs = asrMs,
            pivotMs = pivotMs,
            mtMs = mtMs,
            ttsMs = 0
        )
    }

    /** Called by a separate live synthesis worker, or by process() in file mode. */
    fun synthesize(prepared: SegmentResult, speed: Float = 1.0f): SegmentResult {
        val start = SystemClock.elapsedRealtime()
        val samples = engines.tts.synthesize(prepared.persian, speed)
        return prepared.copy(
            ttsSamples = samples,
            ttsSampleRate = engines.tts.sampleRate,
            ttsMs = SystemClock.elapsedRealtime() - start
        )
    }

    private fun rms(samples: FloatArray): Float {
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        return sqrt(sum / samples.size).toFloat()
    }

    companion object {
        private const val MIN_RMS = 0.002f

        private val HALLUCINATION_PHRASES = listOf(
            "thank you for watching",
            "thanks for watching",
            "please subscribe",
            "subscribe to my channel",
            "like and subscribe",
            "see you in the next video",
            "subtitles by",
            "transcribed by",
            "captions by",
            "amara.org",
            "www.",
            "music playing",
            "thank you so much for watching"
        )
        private val ONLY_NOISE_WORDS = setOf("music", "applause", "laughter", "silence", "noise")

        /**
         * Filters Whisper's typical output on silence, music or noise. This is
         * important for live dubbing because non-speech audio is frequent.
         */
        fun looksLikeHallucination(text: String, lang: String): Boolean {
            if (lang == "nn") return true
            val t = text.trim()
            if (t.count { it.isLetter() } < 2) return true
            if (t.count { it.isLetter() } * 3 < t.length) return true

            val lower = t.lowercase()
            if (HALLUCINATION_PHRASES.any { lower.contains(it) }) return true
            if (ONLY_NOISE_WORDS.contains(lower.filter { it.isLetter() })) return true

            val parts = lower.split(Regex("[-\\s]+")).filter { it.isNotEmpty() }
            if (parts.size >= 4) {
                // "H-h-h-h-h", "a-a-a-a"
                val firsts = parts.map { it.first() }
                if (firsts.distinct().size == 1) return true
            }
            // "you you you you you", "la la la la la"
            if (parts.size >= 5 && parts.toSet().size <= 2) return true
            return false
        }
    }
}
