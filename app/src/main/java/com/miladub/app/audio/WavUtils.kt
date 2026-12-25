package com.miladub.app.audio

import java.io.IOException
import java.io.InputStream
import kotlin.math.min

/** Small WAV (PCM 16-bit) reader used for the bundled benchmark clip. */
object WavUtils {
    fun readPcm16Mono(input: InputStream, targetRate: Int = 16000): FloatArray {
        val bytes = input.readBytes()
        if (bytes.size < 44 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WAVE"
        ) {
            throw IOException("Not a WAV file")
        }
        var pos = 12
        var channels = 1
        var rate = 16000
        var bits = 16
        var format = 1
        var dataStart = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = le32(bytes, pos + 4)
            pos += 8
            if (id == "fmt ") {
                format = le16(bytes, pos)
                channels = le16(bytes, pos + 2)
                rate = le32(bytes, pos + 4)
                bits = le16(bytes, pos + 14)
            } else if (id == "data") {
                dataStart = pos
                dataLen = min(size, bytes.size - pos)
                break
            }
            if (size < 0) break
            pos += size + (size and 1)
        }
        if (dataStart < 0 || format != 1 || bits != 16 || channels < 1 || rate <= 0) {
            throw IOException("Unsupported WAV format")
        }
        val frameBytes = 2 * channels
        val frames = dataLen / frameBytes
        val mono = FloatArray(frames)
        var p = dataStart
        for (i in 0 until frames) {
            var sum = 0f
            for (c in 0 until channels) {
                val lo = bytes[p].toInt() and 0xff
                val hi = bytes[p + 1].toInt()
                sum += ((hi shl 8) or lo).toShort().toFloat() / 32768f
                p += 2
            }
            mono[i] = sum / channels
        }
        return if (rate == targetRate) mono else {
            val rs = StreamingResampler(rate, targetRate)
            rs.process(mono)
        }
    }

    private fun le16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8)

    private fun le32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xff) or
            ((b[off + 1].toInt() and 0xff) shl 8) or
            ((b[off + 2].toInt() and 0xff) shl 16) or
            ((b[off + 3].toInt() and 0xff) shl 24)
}
