package com.miladub.app.audio

import kotlin.math.floor

/**
 * Linear-interpolation resampler that keeps its position between calls, so a
 * stream can be converted in chunks without clicks at chunk boundaries.
 */
class StreamingResampler(private val inRate: Int, private val outRate: Int) {
    init {
        require(inRate > 0 && outRate > 0) { "Invalid sample rate" }
    }

    private val step: Double = inRate.toDouble() / outRate.toDouble()
    private var totalIn: Long = 0
    private var carry: Float = 0f
    private var nextOutGlobal: Double = 0.0

    fun process(input: FloatArray, length: Int = input.size): FloatArray {
        require(length in 0..input.size)
        if (length == 0) return FloatArray(0)
        if (inRate == outRate) return input.copyOf(length)

        val n = length
        val base = totalIn - 1 // global input index of c[0], where c[0] is the carry sample
        var out = FloatArray((length / step).toInt() + 8)
        var count = 0
        while (true) {
            val local = nextOutGlobal - base.toDouble()
            if (local > n) break
            val i = floor(local).toInt()
            val frac = (local - i).toFloat()
            val a = if (i <= 0) carry else input[i - 1]
            val b = if (i >= n) input[n - 1] else input[i]
            if (count == out.size) out = out.copyOf(out.size * 2 + 8)
            out[count++] = a + (b - a) * frac
            nextOutGlobal += step
        }
        totalIn += n
        carry = input[n - 1]
        return if (count == out.size) out else out.copyOf(count)
    }
}
