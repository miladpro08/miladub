package com.miladub.app.tts

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.miladub.app.models.ModelCatalog
import java.io.Closeable
import java.io.File

/**
 * Offline Persian voice: Piper "gyro" medium (int8), run by sherpa-onnx with
 * espeak-ng data for Persian phonemes. Sample rate is 22050 Hz.
 */
class PersianTts private constructor(
    private val tts: OfflineTts,
    val sampleRate: Int
) : Closeable {

    fun synthesize(text: String, speed: Float = 1.0f): FloatArray {
        val clean = sanitize(text)
        if (clean.isBlank()) return FloatArray(0)

        val chunks = splitForTts(clean)
        if (chunks.isEmpty()) return FloatArray(0)

        var out = FloatArray(0)
        for ((index, chunk) in chunks.withIndex()) {
            val audio = tts.generateWithConfig(
                chunk,
                GenerationConfig(sid = 0, speed = speed, silenceScale = 0.2f)
            )
            if (audio.samples.isEmpty()) continue
            if (out.isNotEmpty()) out = append(out, FloatArray((sampleRate * 0.05f).toInt()))
            out = append(out, audio.samples)
            if (index == chunks.lastIndex) break
        }
        return out
    }

    private fun append(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(a.size + b.size)
        System.arraycopy(a, 0, out, 0, a.size)
        System.arraycopy(b, 0, out, a.size, b.size)
        return out
    }

    override fun close() {
        tts.release()
    }

    companion object {
        private const val MAX_CHUNK_CHARS = 180

        fun load(modelsDir: File, threads: Int): PersianTts {
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(
                        model = File(modelsDir, ModelCatalog.TTS_MODEL).absolutePath,
                        tokens = File(modelsDir, ModelCatalog.TTS_TOKENS).absolutePath,
                        dataDir = File(modelsDir, ModelCatalog.TTS_ESPEAK_DIR).absolutePath
                    ),
                    numThreads = threads,
                    debug = false,
                    provider = "cpu"
                ),
                maxNumSentences = 1,
                silenceScale = 0.2f
            )
            val tts = OfflineTts(assetManager = null, config = config)
            return PersianTts(tts, tts.sampleRate())
        }
    }
}

/** Removes control characters and refuses text that has no Persian/Arabic letters. */
internal fun sanitize(text: String): String {
    val sb = StringBuilder(text.length)
    for (ch in text) {
        when {
            ch == '\n' || ch == '\t' || ch == '\r' -> sb.append(' ')
            ch.code < 0x20 || ch.code == 0x7f -> {}
            else -> sb.append(ch)
        }
    }
    val cleaned = sb.toString().replace(Regex(" +"), " ").trim()
    if (cleaned.isEmpty()) return ""
    if (cleaned.none { isPersianLetter(it) }) return ""
    // Lowercase Latin letters are fine, but drop stray symbols that espeak may read aloud.
    return cleaned
}

private fun isPersianLetter(ch: Char): Boolean =
    ch in '\u0600'..'\u06FF' || ch in '\u0750'..'\u077F' || ch in '\uFB50'..'\uFDFF' || ch in '\uFE70'..'\uFEFF'

/** Splits long text at sentence boundaries so each synthesis call stays short and responsive. */
internal fun splitForTts(text: String): List<String> {
    val raw = text.split(Regex("(?<=[.!?؟۔;؛:])\\s+|\n+"))
        .map { it.trim() }
        .filter { it.isNotEmpty() }
    val out = ArrayList<String>()
    for (sentence in raw) {
        var remaining = sentence
        while (remaining.length > MAX_CHUNK) {
            var cut = remaining.lastIndexOf(' ', MAX_CHUNK)
            if (cut < MAX_CHUNK / 2) {
                cut = remaining.lastIndexOf(',', MAX_CHUNK).takeIf { it > MAX_CHUNK / 2 } ?: MAX_CHUNK
            }
            out.add(remaining.substring(0, cut).trim())
            remaining = remaining.substring(cut).trim()
        }
        if (remaining.isNotEmpty()) out.add(remaining)
    }
    return out
}

private const val MAX_CHUNK = 180
