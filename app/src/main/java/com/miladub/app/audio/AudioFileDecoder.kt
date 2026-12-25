package com.miladub.app.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.IOException
import java.nio.ByteOrder

/**
 * Decodes the audio track of a user-selected video or audio file into 16 kHz
 * mono floats using the phone's own MediaCodec decoders. No microphone and no
 * network are involved.
 */
object AudioFileDecoder {
    data class Info(val mime: String, val durationUs: Long)

    fun decode(
        context: Context,
        uri: Uri,
        onChunk: (FloatArray) -> Unit,
        onProgress: (Float) -> Unit
    ): Info {
        val extractor = MediaExtractor()
        try {
            try {
                extractor.setDataSource(context, uri, null)
            } catch (e: Exception) {
                throw IOException("Could not open this file: ${e.message ?: "unreadable file"}")
            }
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) {
                throw IOException("This file has no audio track that miladub can read.")
            }
            val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/unknown"
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            extractor.selectTrack(trackIndex)

            val codec = try {
                MediaCodec.createDecoderByType(mime)
            } catch (e: Exception) {
                throw IOException("This phone cannot decode the audio format ($mime).")
            }
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var sampleRate = 16000
                var channels = 1
                var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
                var resampler: StreamingResampler? = null
                var idlePolls = 0

                while (!outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)
                            if (buf == null) {
                                inputDone = true
                            } else {
                                val size = extractor.readSampleData(buf, 0)
                                if (size < 0) {
                                    codec.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputDone = true
                                } else {
                                    codec.queueInputBuffer(inIdx, 0, size, extractor.sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            val outFormat = codec.outputFormat
                            if (outFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                                sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                            }
                            if (outFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                                channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                            }
                            pcmEncoding = if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                                outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                            } else {
                                AudioFormat.ENCODING_PCM_16BIT
                            }
                            resampler = if (sampleRate == 16000) null else StreamingResampler(sampleRate, 16000)
                            idlePolls = 0
                        }

                        outIdx >= 0 -> {
                            idlePolls = 0
                            if (info.size > 0) {
                                val outBuf = codec.getOutputBuffer(outIdx)
                                if (outBuf != null) {
                                    outBuf.order(ByteOrder.LITTLE_ENDIAN)
                                    outBuf.position(info.offset)
                                    outBuf.limit(info.offset + info.size)
                                    val mono = toMonoFloat(outBuf, channels, pcmEncoding)
                                    val out = resampler?.process(mono) ?: mono
                                    if (out.isNotEmpty()) onChunk(out)
                                    if (durationUs > 0 && info.presentationTimeUs > 0) {
                                        onProgress((info.presentationTimeUs.toFloat() / durationUs).coerceIn(0f, 1f))
                                    }
                                }
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                        }

                        outIdx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                            if (inputDone) {
                                idlePolls++
                                if (idlePolls > 300) {
                                    throw IOException("The phone's audio decoder stopped before the end of the file.")
                                }
                            }
                        }
                    }
                }
                return Info(mime, durationUs)
            } finally {
                runCatching { codec.stop() }
                runCatching { codec.release() }
            }
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun toMonoFloat(buffer: java.nio.ByteBuffer, channels: Int, encoding: Int): FloatArray {
        val ch = channels.coerceAtLeast(1)
        if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val fb = buffer.asFloatBuffer()
            val frames = fb.remaining() / ch
            return FloatArray(frames) { i ->
                var sum = 0f
                for (c in 0 until ch) sum += fb.get(i * ch + c)
                sum / ch
            }
        }
        val sb = buffer.asShortBuffer()
        val frames = sb.remaining() / ch
        return FloatArray(frames) { i ->
            var sum = 0f
            for (c in 0 until ch) sum += sb.get(i * ch + c) / 32768f
            sum / ch
        }
    }
}
