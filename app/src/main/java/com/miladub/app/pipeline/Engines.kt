package com.miladub.app.pipeline

import android.content.Context
import com.miladub.app.asr.WhisperAsr
import com.miladub.app.models.ModelCatalog
import com.miladub.app.models.ModelManager
import com.miladub.app.mt.MarianTranslator
import com.miladub.app.tts.PersianTts
import java.io.Closeable
import java.io.File

/**
 * Holds all loaded AI models for one dubbing session. Loading is CPU and
 * memory heavy, so a session loads once and releases everything when it stops.
 */
class Engines private constructor(
    private val modelsDir: File,
    private val asrThreads: Int,
    val asr: WhisperAsr,
    val translator: MarianTranslator,
    val tts: PersianTts,
    val vadModel: File
) : Closeable {

    private var translateAsr: WhisperAsr? = null

    /** Whisper configured with task=translate. Loaded only when a non-English, non-Persian language appears. */
    @Synchronized
    fun translateAsr(): WhisperAsr {
        translateAsr?.let { return it }
        return WhisperAsr.create(modelsDir, "translate", asrThreads).also { translateAsr = it }
    }

    override fun close() {
        runCatching { translateAsr?.close() }
        runCatching { asr.close() }
        runCatching { translator.close() }
        runCatching { tts.close() }
    }

    companion object {
        fun recommendedThreads(): Int = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)

        fun load(context: Context): Engines {
            val dir = ModelManager.modelsDir(context)
            if (!ModelCatalog.isReady(dir)) {
                throw IllegalStateException("AI models are not installed yet. Download them first.")
            }
            val asrThreads = recommendedThreads()
            val asr = WhisperAsr.create(dir, "transcribe", asrThreads)
            val translator = try {
                MarianTranslator.load(dir, 2)
            } catch (e: Exception) {
                asr.close()
                throw e
            }
            val tts = try {
                PersianTts.load(dir, 2)
            } catch (e: Exception) {
                asr.close()
                translator.close()
                throw e
            }
            return Engines(
                modelsDir = dir,
                asrThreads = asrThreads,
                asr = asr,
                translator = translator,
                tts = tts,
                vadModel = File(dir, ModelCatalog.VAD_PATH)
            )
        }
    }
}
