package com.example.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure Kotlin band-limited windowed-sinc resampler (Blackman window).
 * Handles arbitrary rates in 8 kHz..48 kHz cleanly with low memory overhead.
 */
object AudioResampler {

    private const val HALF_TAPS = 12

    fun resample(input: FloatArray, srcRate: Int, dstRate: Int): FloatArray {
        if (input.isEmpty() || srcRate <= 0 || dstRate <= 0 || srcRate == dstRate) {
            return input.copyOf()
        }
        val ratio = dstRate.toDouble() / srcRate.toDouble()
        val outLen = maxOf(1, ceil(input.size * ratio).toInt())
        val output = FloatArray(outLen)

        // When downsampling, lower cutoff prevents aliasing.
        val cutoff = min(1.0, ratio) * 0.96
        val invRatio = srcRate.toDouble() / dstRate.toDouble()
        val kernelRadius = if (ratio < 1.0) (HALF_TAPS / ratio).toInt().coerceAtMost(48) else HALF_TAPS

        for (i in 0 until outLen) {
            val srcPos = i * invRatio
            val center = floor(srcPos).toInt()
            var sum = 0.0
            var weightSum = 0.0

            val start = (center - kernelRadius).coerceAtLeast(0)
            val end = (center + kernelRadius).coerceAtMost(input.size - 1)
            val invRadius = 1.0 / (kernelRadius + 1).toDouble()

            for (j in start..end) {
                val dx = j - srcPos
                val normalized = dx * invRadius
                if (abs(normalized) >= 1.0) continue

                val window = 0.42 + 0.5 * cos(PI * normalized) + 0.08 * cos(2.0 * PI * normalized)
                val x = dx * cutoff
                val sincVal = if (abs(x) < 1e-6) {
                    cutoff
                } else {
                    cutoff * sin(PI * x) / (PI * x)
                }
                val w = sincVal * window
                sum += input[j] * w
                weightSum += w
            }

            output[i] = if (weightSum > 1e-9) {
                (sum / weightSum).toFloat().coerceIn(-1.0f, 1.0f)
            } else {
                0f
            }
        }
        return output
    }
}
