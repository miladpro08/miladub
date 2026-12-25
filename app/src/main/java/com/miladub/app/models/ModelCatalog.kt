package com.miladub.app.models

import java.io.File

/**
 * Everything known about the on-device models: where they come from, where they
 * are stored and how large they must be. Sizes are checked after download so a
 * broken file is reported instead of failing later inside native code.
 */
object ModelCatalog {
    // Whisper tiny multilingual (sherpa-onnx export, int8)
    const val WHISPER_DIR = "whisper"
    const val WHISPER_ENCODER = "whisper/tiny-encoder.int8.onnx"
    const val WHISPER_DECODER = "whisper/tiny-decoder.int8.onnx"
    const val WHISPER_TOKENS = "whisper/tiny-tokens.txt"
    const val WHISPER_TAR_BYTES = 116_204_861L
    const val WHISPER_ENCODER_BYTES = 12_937_772L
    const val WHISPER_DECODER_BYTES = 89_855_401L
    const val WHISPER_TOKENS_BYTES = 816_730L

    // Silero VAD
    const val VAD_PATH = "vad/silero_vad.onnx"
    const val VAD_BYTES = 643_854L

    // Persian Piper voice (gyro medium, int8) with espeak-ng data
    const val TTS_DIR = "tts/vits-piper-fa_IR-gyro-medium-int8"
    const val TTS_MODEL = "$TTS_DIR/fa_IR-gyro-medium.onnx"
    const val TTS_TOKENS = "$TTS_DIR/tokens.txt"
    const val TTS_ESPEAK_DIR = "$TTS_DIR/espeak-ng-data"
    const val TTS_TAR_BYTES = 20_964_438L
    const val TTS_MODEL_BYTES = 18_304_614L

    // English -> Persian Marian translation model (int8 ONNX)
    const val MT_DIR = "mt/marian-en-fa"
    const val MT_ENCODER = "$MT_DIR/encoder_model_quantized.onnx"
    const val MT_DECODER = "$MT_DIR/decoder_model_quantized.onnx"
    const val MT_DECODER_WITH_PAST = "$MT_DIR/decoder_with_past_model_quantized.onnx"
    const val MT_TOKENIZER_SOURCE = "$MT_DIR/tokenizer_source.json"
    const val MT_TOKENIZER_TARGET = "$MT_DIR/tokenizer_target.json"
    const val MT_ENCODER_BYTES = 35_626_929L
    const val MT_DECODER_BYTES = 42_330_508L
    const val MT_DECODER_WITH_PAST_BYTES = 39_118_564L
    const val MT_TOKENIZER_SOURCE_BYTES = 4_293_790L
    const val MT_TOKENIZER_TARGET_BYTES = 4_293_790L

    const val URL_WHISPER =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2"
    const val URL_VAD =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
    const val URL_TTS =
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-fa_IR-gyro-medium-int8.tar.bz2"
    const val URL_MT_BASE =
        "https://huggingface.co/omid1989ahmadi/marian-en-fa/resolve/main/onnx-int8"

    const val TTS_ARCHIVE_PREFIX = "vits-piper-fa_IR-gyro-medium-int8/"

    data class DirectFile(val url: String, val relPath: String, val bytes: Long)

    val MT_FILES = listOf(
        DirectFile("$URL_MT_BASE/encoder_model_quantized.onnx", MT_ENCODER, MT_ENCODER_BYTES),
        DirectFile("$URL_MT_BASE/decoder_model_quantized.onnx", MT_DECODER, MT_DECODER_BYTES),
        DirectFile(
            "$URL_MT_BASE/decoder_with_past_model_quantized.onnx",
            MT_DECODER_WITH_PAST,
            MT_DECODER_WITH_PAST_BYTES
        ),
        DirectFile("$URL_MT_BASE/tokenizer_source.json", MT_TOKENIZER_SOURCE, MT_TOKENIZER_SOURCE_BYTES),
        DirectFile("$URL_MT_BASE/tokenizer_target.json", MT_TOKENIZER_TARGET, MT_TOKENIZER_TARGET_BYTES)
    )

    /** Total bytes the app downloads (smaller than the installed size because archives are compressed). */
    val DOWNLOAD_BYTES: Long =
        WHISPER_TAR_BYTES + TTS_TAR_BYTES + VAD_BYTES + MT_FILES.sumOf { it.bytes }

    fun file(root: File, relPath: String): File = File(root, relPath)

    fun whisperReady(root: File): Boolean =
        hasExactSize(file(root, WHISPER_ENCODER), WHISPER_ENCODER_BYTES) &&
            hasExactSize(file(root, WHISPER_DECODER), WHISPER_DECODER_BYTES) &&
            hasExactSize(file(root, WHISPER_TOKENS), WHISPER_TOKENS_BYTES)

    fun vadReady(root: File): Boolean = hasExactSize(file(root, VAD_PATH), VAD_BYTES)

    fun ttsReady(root: File): Boolean =
        hasExactSize(file(root, TTS_MODEL), TTS_MODEL_BYTES) &&
            file(root, TTS_TOKENS).length() > 500 &&
            File(file(root, TTS_ESPEAK_DIR), "fa_dict").exists()

    fun mtReady(root: File): Boolean = MT_FILES.all { hasExactSize(file(root, it.relPath), it.bytes) }

    fun isReady(root: File): Boolean =
        whisperReady(root) && vadReady(root) && ttsReady(root) && mtReady(root)

    private fun hasExactSize(f: File, bytes: Long): Boolean = f.isFile && f.length() == bytes
}
