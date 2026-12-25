package com.miladub.app.mt

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.miladub.app.models.ModelCatalog
import java.io.Closeable
import java.io.File
import java.nio.LongBuffer

/**
 * English -> Persian translation with the int8 ONNX Marian model.
 * Greedy decoding with a KV cache. Runs fully on the phone CPU.
 */
class MarianTranslator private constructor(
    private val env: OrtEnvironment,
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val decoderWithPast: OrtSession,
    private val sourceTokenizer: MarianTokenizer,
    private val targetTokenizer: MarianTokenizer
) : Closeable {

    private val decPastInputNames: List<String> =
        decoderWithPast.inputNames.filter { it.startsWith("past_key_values") }
    private val firstStepPastOutputs: List<String> =
        decoder.outputNames.filter { it.startsWith("present") }
    private val laterStepPastOutputs: List<String> =
        decoderWithPast.outputNames.filter { it.startsWith("present") }

    @Synchronized
    fun translate(english: String): String {
        val text = english.trim()
        if (text.isEmpty()) return ""

        var src = sourceTokenizer.encode(text)
        if (src.size > MAX_SOURCE_TOKENS) src = src.copyOf(MAX_SOURCE_TOKENS)
        if (src.isEmpty()) return ""

        val srcIds = LongArray(src.size + 1)
        for (i in src.indices) srcIds[i] = src[i].toLong()
        srcIds[src.size] = EOS_ID.toLong()
        val maskIds = LongArray(srcIds.size) { 1L }

        val mask = OnnxTensor.createTensor(env, LongBuffer.wrap(maskIds), longArrayOf(1, srcIds.size.toLong()))
        val inputIds = OnnxTensor.createTensor(env, LongBuffer.wrap(srcIds), longArrayOf(1, srcIds.size.toLong()))

        var encoderResult: OrtSession.Result? = null
        var firstDecoderResult: OrtSession.Result? = null
        var latestDecoderResult: OrtSession.Result? = null
        var firstInput: OnnxTensor? = null
        val generated = ArrayList<Int>(64)
        try {
            encoderResult = encoder.run(mapOf("input_ids" to inputIds, "attention_mask" to mask))
            val hidden = encoderResult.get(0) as OnnxTensor

            // Marian starts the decoder with decoder_start_token_id = 0 (<pad>).
            firstInput = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(START_ID.toLong())), longArrayOf(1, 1))
            firstDecoderResult = decoder.run(
                mapOf(
                    "input_ids" to firstInput,
                    "encoder_hidden_states" to hidden,
                    "encoder_attention_mask" to mask
                )
            )

            // KV cache keyed by "present.X..." names. Encoder entries stay from the first step.
            val past = HashMap<String, OnnxTensor>()
            for (name in firstStepPastOutputs) {
                val value = firstDecoderResult.get(name).orElse(null) as? OnnxTensor ?: continue
                past[name] = value
            }
            var nextId = argmax(firstDecoderResult)

            while (nextId != EOS_ID && generated.size < MAX_OUTPUT_TOKENS) {
                generated.add(nextId)
                if (generated.size >= MAX_OUTPUT_TOKENS) break

                val cur = OnnxTensor.createTensor(
                    env,
                    LongBuffer.wrap(longArrayOf(nextId.toLong())),
                    longArrayOf(1, 1)
                )
                val feed = HashMap<String, OnnxTensor>()
                feed["input_ids"] = cur
                feed["encoder_attention_mask"] = mask
                for (inputName in decPastInputNames) {
                    val presentName = "present" + inputName.removePrefix("past_key_values")
                    val value = past[presentName]
                        ?: throw IllegalStateException("Translation model cache is missing $presentName")
                    feed[inputName] = value
                }

                val result = decoderWithPast.run(feed)
                cur.close()

                // New decoder cache entries come from this step. Encoder entries stay untouched.
                val newPast = HashMap<String, OnnxTensor>()
                for (name in laterStepPastOutputs) {
                    val value = result.get(name).orElse(null) as? OnnxTensor
                    if (value != null) newPast[name] = value
                }
                nextId = argmax(result)

                // The previous step's tensors were copied into this run, so it can be closed.
                latestDecoderResult?.close()
                latestDecoderResult = result
                past.putAll(newPast)
            }
            return targetTokenizer.decode(generated.toIntArray())
        } finally {
            latestDecoderResult?.close()
            firstDecoderResult?.close()
            encoderResult?.close()
            firstInput?.close()
            mask.close()
            inputIds.close()
        }
    }

    private fun argmax(result: OrtSession.Result): Int {
        val tensor = result.get("logits").orElse(null) as? OnnxTensor
            ?: throw IllegalStateException("Translation model returned no logits")
        @Suppress("UNCHECKED_CAST")
        val values = tensor.value as Array<Array<FloatArray>>
        val row = values[0][0]
        var best = 0
        var bestValue = Float.NEGATIVE_INFINITY
        for (i in row.indices) {
            val v = row[i]
            if (v > bestValue) {
                bestValue = v
                best = i
            }
        }
        return best
    }

    override fun close() {
        runCatching { encoder.close() }
        runCatching { decoder.close() }
        runCatching { decoderWithPast.close() }
    }

    companion object {
        private const val EOS_ID = 2
        private const val START_ID = 0
        private const val MAX_SOURCE_TOKENS = 120
        private const val MAX_OUTPUT_TOKENS = 110

        fun load(modelsDir: File, threads: Int): MarianTranslator {
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions()
            options.setIntraOpNumThreads(threads)
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            var encoder: OrtSession? = null
            var decoder: OrtSession? = null
            var decoderWithPast: OrtSession? = null
            try {
                encoder = env.createSession(File(modelsDir, ModelCatalog.MT_ENCODER).absolutePath, options)
                decoder = env.createSession(File(modelsDir, ModelCatalog.MT_DECODER).absolutePath, options)
                decoderWithPast =
                    env.createSession(File(modelsDir, ModelCatalog.MT_DECODER_WITH_PAST).absolutePath, options)
                val sourceTokenizer = MarianTokenizer.load(File(modelsDir, ModelCatalog.MT_TOKENIZER_SOURCE))
                val targetTokenizer = MarianTokenizer.load(File(modelsDir, ModelCatalog.MT_TOKENIZER_TARGET))
                return MarianTranslator(
                    env, encoder, decoder, decoderWithPast, sourceTokenizer, targetTokenizer
                )
            } catch (e: Exception) {
                runCatching { encoder?.close() }
                runCatching { decoder?.close() }
                runCatching { decoderWithPast?.close() }
                throw e
            } finally {
                runCatching { options.close() }
            }
        }
    }
}
