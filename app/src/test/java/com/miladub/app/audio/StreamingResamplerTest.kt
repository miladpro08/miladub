package com.miladub.app.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class StreamingResamplerTest {

    private fun sine(rate: Int, freq: Double, count: Int, offset: Int = 0): FloatArray =
        FloatArray(count) { i -> sin(2.0 * PI * freq * (i + offset) / rate).toFloat() }

    @Test
    fun downsample48kTo16kKeepsSignalAndLength() {
        val resampler = StreamingResampler(48000, 16000)
        val input = sine(48000, 440.0, 4800)
        var out = FloatArray(0)
        var offset = 0
        while (offset < input.size) {
            val n = minOf(1000, input.size - offset)
            out += resampler.process(input.copyOfRange(offset, offset + n))
            offset += n
        }
        assertEquals(1600.0, out.size.toDouble(), 2.0)
        for (i in out.indices) {
            val expected = sin(2.0 * PI * 440.0 * i / 16000.0).toFloat()
            assertTrue("sample $i differs: ${out[i]} vs $expected", abs(out[i] - expected) < 0.01f)
        }
    }

    @Test
    fun upsample8kTo16kKeepsLengthAndSignal() {
        val resampler = StreamingResampler(8000, 16000)
        val input = sine(8000, 440.0, 800)
        val out = resampler.process(input)
        assertEquals(1600.0, out.size.toDouble(), 2.0)
        for (i in out.indices step 50) {
            val expected = sin(2.0 * PI * 440.0 * (i / 2) / 8000.0).toFloat()
            val expectedInterp = sin(2.0 * PI * 440.0 * i / 16000.0).toFloat()
            // Linear interpolation is close at this frequency; exact at even samples.
            assertTrue("sample $i differs", abs(out[i] - expectedInterp) < 0.05f || abs(out[i] - expected) < 0.05f)
        }
    }

    @Test
    fun chunkedOutputEqualsSingleBufferOutput() {
        val input = sine(44100, 300.0, 4410)
        val whole = StreamingResampler(44100, 16000).process(input)
        val chunked = StreamingResampler(44100, 16000)
        val parts = ArrayList<Float>()
        var offset = 0
        while (offset < input.size) {
            val n = minOf(777, input.size - offset)
            parts += chunked.process(input.copyOfRange(offset, offset + n)).toList()
            offset += n
        }
        assertEquals(whole.size, parts.size)
        for (i in whole.indices) {
            assertEquals("sample $i", whole[i], parts[i], 1e-6f)
        }
    }

    @Test
    fun sameRateIsPassThrough() {
        val input = floatArrayOf(0.1f, -0.2f, 0.3f)
        val out = StreamingResampler(16000, 16000).process(input)
        assertEquals(3, out.size)
        assertEquals(0.1f, out[0], 0f)
        assertEquals(-0.2f, out[1], 0f)
    }
}
