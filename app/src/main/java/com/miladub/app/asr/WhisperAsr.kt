package com.miladub.app.asr

import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.miladub.app.models.ModelCatalog
import java.io.Closeable
import java.io.File

/**
 * Whisper tiny (multilingual, int8) through sherpa-onnx.
 * With task="transcribe" and language="" it detects the spoken language.
 * With task="translate" it translates any supported language into English.
 */
class WhisperAsr private constructor(private val recognizer: OfflineRecognizer) : Closeable {

    data class Result(val text: String, val lang: String)

    fun run(samples: FloatArray, sampleRate: Int = 16000): Result {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, sampleRate)
            recognizer.decode(stream)
            val r = recognizer.getResult(stream)
            Result(r.text.trim(), r.lang.trim())
        } finally {
            stream.release()
        }
    }

    override fun close() {
        recognizer.release()
    }

    companion object {
        fun create(modelsDir: File, task: String, threads: Int): WhisperAsr {
            val whisper = OfflineWhisperModelConfig(
                encoder = File(modelsDir, ModelCatalog.WHISPER_ENCODER).absolutePath,
                decoder = File(modelsDir, ModelCatalog.WHISPER_DECODER).absolutePath,
                language = "", // empty = auto-detect the spoken language
                task = task,
                tailPaddings = 300,
                enableTokenTimestamps = false,
                enableSegmentTimestamps = false
            )
            val modelConfig = OfflineModelConfig(
                whisper = whisper,
                tokens = File(modelsDir, ModelCatalog.WHISPER_TOKENS).absolutePath,
                numThreads = threads,
                provider = "cpu",
                debug = false
            )
            val config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = modelConfig,
                decodingMethod = "greedy_search"
            )
            return WhisperAsr(OfflineRecognizer(assetManager = null, config = config))
        }
    }
}
