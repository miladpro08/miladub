package com.miladub.app.models

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Downloads, extracts and validates all models. After [install] succeeds the app
 * needs no network at all.
 */
object ModelManager {
    private const val TAG = "ModelManager"
    private const val MIN_FREE_EXTRA = 300L * 1024 * 1024

    data class Part(val id: String, val title: String, val bytes: Long, val ready: Boolean)
    data class Status(val parts: List<Part>, val totalBytes: Long, val missingBytes: Long, val ready: Boolean)

    fun modelsDir(context: Context): File = File(context.filesDir, "models")

    fun status(context: Context): Status {
        val root = modelsDir(context)
        val parts = listOf(
            Part("whisper", "Whisper tiny speech recognition", ModelCatalog.WHISPER_TAR_BYTES, ModelCatalog.whisperReady(root)),
            Part("vad", "Voice activity detection", ModelCatalog.VAD_BYTES, ModelCatalog.vadReady(root)),
            Part("tts", "Persian voice", ModelCatalog.TTS_TAR_BYTES, ModelCatalog.ttsReady(root)),
            Part("mt", "English → Persian translation", ModelCatalog.MT_FILES.sumOf { it.bytes }, ModelCatalog.mtReady(root))
        )
        val total = parts.sumOf { it.bytes }
        val missing = parts.filter { !it.ready }.sumOf { it.bytes }
        return Status(parts, total, missing, parts.all { it.ready })
    }

    fun formatMb(bytes: Long): String = String.format(Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))

    /**
     * Installs every missing part. [onProgress] is called on the IO dispatcher.
     * Throws [IOException] with a user-readable message on network or disk errors.
     */
    suspend fun install(
        context: Context,
        onProgress: (doneBytes: Long, totalBytes: Long, label: String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val root = modelsDir(context)
        root.mkdirs()
        val st = status(context)
        if (st.ready) {
            onProgress(st.totalBytes, st.totalBytes, "All models are installed.")
            return@withContext
        }
        val free = root.usableSpace
        if (free < st.missingBytes + MIN_FREE_EXTRA) {
            throw IOException(
                "Not enough free storage. Need about " +
                    formatMb(st.missingBytes + MIN_FREE_EXTRA) + " free, but only " +
                    formatMb(free) + " is available."
            )
        }

        var completed = 0L
        val total = st.totalBytes
        fun progress(done: Long, label: String) = onProgress((completed + done).coerceAtMost(total), total, label)

        // 1. Whisper tiny (archive)
        if (!ModelCatalog.whisperReady(root)) {
            deleteIfExists(File(root, ModelCatalog.WHISPER_DIR))
            val tar = File(root, "whisper-tiny.tar.bz2")
            try {
                download(ModelCatalog.URL_WHISPER, tar, ModelCatalog.WHISPER_TAR_BYTES) { done ->
                    progress(done, "Whisper speech model — downloading ${percent(done, ModelCatalog.WHISPER_TAR_BYTES)}")
                }
                progress(ModelCatalog.WHISPER_TAR_BYTES, "Whisper speech model — extracting…")
                val tmp = File(root, ".tmp-whisper")
                val wanted = mapOf(
                    "sherpa-onnx-whisper-tiny/tiny-encoder.int8.onnx" to "tiny-encoder.int8.onnx",
                    "sherpa-onnx-whisper-tiny/tiny-decoder.int8.onnx" to "tiny-decoder.int8.onnx",
                    "sherpa-onnx-whisper-tiny/tiny-tokens.txt" to "tiny-tokens.txt"
                )
                extractTarBz2(tar, tmp) { name -> wanted[name] }
                if (File(tmp, "tiny-encoder.int8.onnx").length() != ModelCatalog.WHISPER_ENCODER_BYTES ||
                    File(tmp, "tiny-decoder.int8.onnx").length() != ModelCatalog.WHISPER_DECODER_BYTES ||
                    File(tmp, "tiny-tokens.txt").length() != ModelCatalog.WHISPER_TOKENS_BYTES
                ) throw IOException("The Whisper model archive was not valid. Please try the download again.")
                replaceDir(tmp, File(root, ModelCatalog.WHISPER_DIR))
                tar.delete()
            } catch (e: IOException) {
                Log.e(TAG, "Model installation failed; archive retained", e)
                throw e
            }
        }
        completed += ModelCatalog.WHISPER_TAR_BYTES
        onProgress(completed, total, "Whisper ready")

        // 2. Silero VAD
        if (!ModelCatalog.vadReady(root)) {
            val dest = ModelCatalog.file(root, ModelCatalog.VAD_PATH)
            deleteIfExists(dest)
            download(ModelCatalog.URL_VAD, dest, ModelCatalog.VAD_BYTES) { done ->
                progress(done, "Voice detector — downloading ${percent(done, ModelCatalog.VAD_BYTES)}")
            }
            if (!ModelCatalog.vadReady(root)) throw IOException("Voice detector download was incomplete. Please try again.")
        }
        completed += ModelCatalog.VAD_BYTES
        onProgress(completed, total, "Voice detector ready")

        // 3. Persian Piper voice (archive with espeak-ng-data)
        if (!ModelCatalog.ttsReady(root)) {
            val tar = File(root, "vits-piper-fa.tar.bz2")
            try {
                download(ModelCatalog.URL_TTS, tar, ModelCatalog.TTS_TAR_BYTES) { done ->
                    progress(done, "Persian voice — downloading ${percent(done, ModelCatalog.TTS_TAR_BYTES)}")
                }
                progress(ModelCatalog.TTS_TAR_BYTES, "Persian voice — extracting…")
                val tmp = File(root, ".tmp-tts")
                extractTarBz2(tar, tmp) { name ->
                    if (name.startsWith(ModelCatalog.TTS_ARCHIVE_PREFIX)) {
                        name.removePrefix(ModelCatalog.TTS_ARCHIVE_PREFIX).takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                }
                if (File(tmp, "fa_IR-gyro-medium.onnx").length() != ModelCatalog.TTS_MODEL_BYTES ||
                    File(tmp, "tokens.txt").length() <= 500 ||
                    !File(tmp, "espeak-ng-data/fa_dict").isFile
                ) throw IOException("The Persian voice archive was not valid. Please try the download again.")
                val ttsParent = File(root, "tts").apply { mkdirs() }
                val target = File(ttsParent, "vits-piper-fa_IR-gyro-medium-int8")
                deleteIfExists(target)
                if (!tmp.renameTo(target)) throw IOException("Could not move the Persian voice into place.")
                if (!ModelCatalog.ttsReady(root)) throw IOException("The Persian voice files are incomplete.")
                tar.delete()
            } catch (e: IOException) {
                Log.e(TAG, "Model installation failed; archive retained", e)
                throw e
            }
        }
        completed += ModelCatalog.TTS_TAR_BYTES
        onProgress(completed, total, "Persian voice ready")

        // 4. Translation model files
        var mtDone = 0L
        for (f in ModelCatalog.MT_FILES) {
            val dest = ModelCatalog.file(root, f.relPath)
            if (!(dest.isFile && dest.length() == f.bytes)) {
                deleteIfExists(dest)
                download(f.url, dest, f.bytes) { done ->
                    progress(mtDone + done, "Translator — downloading ${percent(done, f.bytes)}")
                }
                if (!(dest.isFile && dest.length() == f.bytes)) throw IOException("Translator download was incomplete. Please try again.")
            }
            mtDone += f.bytes
            progress(mtDone, "Translator ${percent(mtDone, ModelCatalog.MT_FILES.sumOf { it.bytes })}")
        }
        completed += mtDone
        onProgress(total, total, "All models are ready.")

        if (!ModelCatalog.isReady(root)) throw IOException("Some model files are missing after installation. Please try again.")
        Log.i(TAG, "All models installed in ${root.absolutePath}")
    }

    private fun percent(done: Long, total: Long): String {
        if (total <= 0) return ""
        val p = (done * 100 / total).coerceIn(0, 100)
        return "$p%"
    }

    private fun deleteIfExists(f: File) {
        if (f.exists() && !f.deleteRecursively()) Log.w(TAG, "Could not delete ${f.absolutePath}")
    }

    private fun replaceDir(tmp: File, target: File) {
        deleteIfExists(target)
        target.parentFile?.mkdirs()
        if (!tmp.renameTo(target)) throw IOException("Could not move model files into place.")
    }

    private fun openConnection(url: String, rangeStart: Long): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 30_000
        conn.readTimeout = 60_000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "miladub/1.0 (Android)")
        if (rangeStart > 0) conn.setRequestProperty("Range", "bytes=$rangeStart-")
        return conn
    }

    private fun download(url: String, dest: File, expectedBytes: Long, onPartBytes: (Long) -> Unit) {
        dest.parentFile?.mkdirs()
        if (dest.isFile && dest.length() == expectedBytes) {
            onPartBytes(expectedBytes)
            return
        }
        val part = File(dest.parentFile, dest.name + ".part")
        var have = if (part.isFile) part.length() else 0L
        if (have == expectedBytes && part.isFile) {
            if (dest.exists()) dest.delete()
            if (!part.renameTo(dest)) throw IOException("Could not save ${dest.name}.")
            onPartBytes(expectedBytes)
            return
        }
        if (have > expectedBytes) {
            part.delete()
            have = 0
        }

        var conn = openConnection(url, have)
        var code = conn.responseCode
        if (code == 416) {
            conn.disconnect()
            part.delete()
            have = 0
            conn = openConnection(url, 0)
            code = conn.responseCode
        }
        if (code == 200) have = 0 // server ignored the range request: start over
        if (code != 200 && code != 206) {
            conn.disconnect()
            throw IOException("Download failed (HTTP $code). Check your internet connection and try again.")
        }
        try {
            conn.inputStream.use { input ->
                FileOutputStream(part, have > 0).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = have
                    onPartBytes(total)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        onPartBytes(total)
                        if (total > expectedBytes + 4096) throw IOException("Download is larger than expected. Please try again.")
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        if (part.length() != expectedBytes) {
            throw IOException(
                "Download stopped early (${part.length()} of $expectedBytes bytes). " +
                    "Keep the screen open and try again."
            )
        }
        if (dest.exists()) dest.delete()
        if (!part.renameTo(dest)) throw IOException("Could not save ${dest.name}.")
    }

    /**
     * Extracts a .tar.bz2 archive into [tmpDir]. [mapEntry] returns the relative
     * output path for an archive entry, or null to skip it.
     */
    private fun extractTarBz2(tarFile: File, tmpDir: File, mapEntry: (String) -> String?) {
        deleteIfExists(tmpDir)
        if (!tmpDir.mkdirs()) throw IOException("Could not create a temporary folder for models.")
        val rootPath = tmpDir.canonicalPath + File.separator
        try {
            FileInputStream(tarFile).use { fis ->
                BZip2CompressorInputStream(BufferedInputStream(fis), true).use { bz ->
                    TarArchiveInputStream(bz).use { tar ->
                        while (true) {
                            val entry = tar.nextEntry ?: break
                            if (entry.isDirectory || entry.isSymbolicLink || entry.isLink) continue
                            val rel = mapEntry(entry.name) ?: continue
                            val outFile = File(tmpDir, rel)
                            if (!outFile.canonicalPath.startsWith(rootPath)) {
                                throw IOException("Unsafe path in model archive.")
                            }
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out -> tar.copyTo(out, 64 * 1024) }
                        }
                    }
                }
            }
        } catch (e: IOException) {
            deleteIfExists(tmpDir)
            throw IOException("Could not extract the model archive: ${e.message}")
        }
    }
}
