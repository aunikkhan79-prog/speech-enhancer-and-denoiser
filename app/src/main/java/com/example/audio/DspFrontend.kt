package com.example.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure Kotlin DSP frontend for LavaSR v2 ONNX split models (Vocos-based):
 * - Cooley-Tukey Radix-2 FFT / iFFT
 * - Hann-windowed STFT / overlap-add iSTFT
 * - 80-bin Log-Mel spectrogram extraction (n_fft=2048, hop=512, sr=48000)
 * - Linkwitz-Riley-inspired crossover spectral merge
 */
object DspFrontend {

    const val VOCOS_SR = 48_000
    const val VOCOS_N_FFT = 2048
    const val VOCOS_HOP = 512
    const val VOCOS_N_MELS = 80

    private val hann2048: FloatArray by lazy { createHannWindow(VOCOS_N_FFT) }
    private val hann512: FloatArray by lazy { createHannWindow(512) }
    private val melFilterbank48k: Array<FloatArray> by lazy {
        buildMelFilterbank(
            sampleRate = VOCOS_SR,
            nFft = VOCOS_N_FFT,
            nMels = VOCOS_N_MELS,
            fMin = 0.0,
            fMax = VOCOS_SR / 2.0
        )
    }

    private fun createHannWindow(size: Int): FloatArray {
        return FloatArray(size) { i ->
            (0.5 * (1.0 - cos(2.0 * PI * i / size))).toFloat()
        }
    }

    private fun hzToMel(hz: Double): Double = 2595.0 * log10(1.0 + hz / 700.0)
    private fun melToHz(mel: Double): Double = 700.0 * (10.0.pow(mel / 2595.0) - 1.0)

    private fun buildMelFilterbank(
        sampleRate: Int,
        nFft: Int,
        nMels: Int,
        fMin: Double,
        fMax: Double
    ): Array<FloatArray> {
        val nBins = nFft / 2 + 1
        val melMin = hzToMel(fMin)
        val melMax = hzToMel(fMax)
        val melPoints = DoubleArray(nMels + 2) { i ->
            melMin + (melMax - melMin) * i / (nMels + 1)
        }
        val bins = IntArray(nMels + 2) { i ->
            val hz = melToHz(melPoints[i])
            ((nFft + 1) * hz / sampleRate).toInt().coerceIn(0, nBins - 1)
        }

        return Array(nMels) { m ->
            val row = FloatArray(nBins)
            val left = bins[m]
            val center = bins[m + 1]
            val right = bins[m + 2]
            if (center > left) {
                for (k in left until center) {
                    row[k] = ((k - left).toDouble() / (center - left)).toFloat()
                }
            }
            if (right > center) {
                for (k in center..right) {
                    row[k] = ((right - k).toDouble() / (right - center)).toFloat()
                }
            }
            row
        }
    }

    /**
     * In-place Radix-2 Cooley-Tukey FFT.
     * [real] and [imag] must have equal power-of-two length.
     */
    fun fft(real: FloatArray, imag: FloatArray, inverse: Boolean = false) {
        val n = real.size
        require(n > 0 && (n and (n - 1)) == 0) { "FFT length must be power of two, got $n" }

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
        }

        var len = 2
        val angleSign = if (inverse) 2.0 else -2.0
        while (len <= n) {
            val half = len shr 1
            val ang = angleSign * PI / len
            val wStepR = cos(ang).toFloat()
            val wStepI = sin(ang).toFloat()

            var start = 0
            while (start < n) {
                var wr = 1f
                var wi = 0f
                for (k in 0 until half) {
                    val idx1 = start + k
                    val idx2 = idx1 + half
                    val tr = wr * real[idx2] - wi * imag[idx2]
                    val ti = wr * imag[idx2] + wi * real[idx2]
                    real[idx2] = real[idx1] - tr
                    imag[idx2] = imag[idx1] - ti
                    real[idx1] += tr
                    imag[idx1] += ti
                    val nextWr = wr * wStepR - wi * wStepI
                    wi = wr * wStepI + wi * wStepR
                    wr = nextWr
                }
                start += len
            }
            len = len shl 1
        }

        if (inverse) {
            val invN = 1f / n
            for (i in 0 until n) {
                real[i] *= invN
                imag[i] *= invN
            }
        }
    }

    /**
     * Extracts log-mel spectrogram shaped [nMels, frames] as flat FloatArray in [nMels * frames]
     * (channel-first layout expected by Vocos / LavaSR ONNX backbones).
     */
    fun computeLogMel(
        signal48k: FloatArray,
        nFft: Int = VOCOS_N_FFT,
        hop: Int = VOCOS_HOP,
        nMels: Int = VOCOS_N_MELS
    ): Pair<FloatArray, Int> {
        val window = if (nFft == VOCOS_N_FFT) hann2048 else createHannWindow(nFft)
        val filterbank = if (nFft == VOCOS_N_FFT && nMels == VOCOS_N_MELS) {
            melFilterbank48k
        } else {
            buildMelFilterbank(VOCOS_SR, nFft, nMels, 0.0, VOCOS_SR / 2.0)
        }

        val halfPad = nFft / 2
        val padded = FloatArray(signal48k.size + 2 * halfPad)
        System.arraycopy(signal48k, 0, padded, halfPad, signal48k.size)

        val frames = maxOf(1, (padded.size - nFft) / hop + 1)
        val nBins = nFft / 2 + 1
        val outMel = FloatArray(nMels * frames)

        val real = FloatArray(nFft)
        val imag = FloatArray(nFft)
        val mag = FloatArray(nBins)

        for (t in 0 until frames) {
            val offset = t * hop
            for (i in 0 until nFft) {
                real[i] = padded[offset + i] * window[i]
                imag[i] = 0f
            }
            fft(real, imag, inverse = false)
            for (k in 0 until nBins) {
                mag[k] = sqrt(real[k] * real[k] + imag[k] * imag[k])
            }
            for (m in 0 until nMels) {
                val fbRow = filterbank[m]
                var energy = 0f
                for (k in 0 until nBins) {
                    val w = fbRow[k]
                    if (w > 0f) energy += mag[k] * w
                }
                outMel[m * frames + t] = ln(maxOf(energy, 1e-5f))
            }
        }
        return outMel to frames
    }

    data class StftResult(
        val realBins: Array<FloatArray>,
        val imagBins: Array<FloatArray>,
        val frames: Int,
        val nFft: Int,
        val hop: Int,
        val originalLength: Int
    )

    fun stft(signal: FloatArray, nFft: Int = 512, hop: Int = 256): StftResult {
        val window = if (nFft == 512) hann512 else if (nFft == VOCOS_N_FFT) hann2048 else createHannWindow(nFft)
        val halfPad = nFft / 2
        val padded = FloatArray(signal.size + 2 * halfPad)
        System.arraycopy(signal, 0, padded, halfPad, signal.size)

        val frames = maxOf(1, (padded.size - nFft) / hop + 1)
        val nBins = nFft / 2 + 1
        val realBins = Array(frames) { FloatArray(nBins) }
        val imagBins = Array(frames) { FloatArray(nBins) }
        val re = FloatArray(nFft)
        val im = FloatArray(nFft)

        for (t in 0 until frames) {
            val offset = t * hop
            for (i in 0 until nFft) {
                re[i] = padded[offset + i] * window[i]
                im[i] = 0f
            }
            fft(re, im, inverse = false)
            System.arraycopy(re, 0, realBins[t], 0, nBins)
            System.arraycopy(im, 0, imagBins[t], 0, nBins)
        }
        return StftResult(realBins, imagBins, frames, nFft, hop, signal.size)
    }

    fun istft(
        realBins: Array<FloatArray>,
        imagBins: Array<FloatArray>,
        nFft: Int,
        hop: Int,
        outputLength: Int
    ): FloatArray {
        val frames = realBins.size
        val window = if (nFft == 512) hann512 else if (nFft == VOCOS_N_FFT) hann2048 else createHannWindow(nFft)
        val halfPad = nFft / 2
        val paddedLen = (frames - 1) * hop + nFft
        val acc = FloatArray(paddedLen)
        val winSum = FloatArray(paddedLen)

        val re = FloatArray(nFft)
        val im = FloatArray(nFft)
        val nBins = nFft / 2 + 1

        for (t in 0 until frames) {
            val rSrc = realBins[t]
            val iSrc = imagBins[t]
            for (k in 0 until nBins) {
                re[k] = rSrc[k]
                im[k] = iSrc[k]
            }
            // Hermitian symmetry for real-valued output
            for (k in 1 until nFft / 2) {
                re[nFft - k] = rSrc[k]
                im[nFft - k] = -iSrc[k]
            }
            fft(re, im, inverse = true)
            val offset = t * hop
            for (i in 0 until nFft) {
                val w = window[i]
                acc[offset + i] += re[i] * w
                winSum[offset + i] += w * w
            }
        }

        val out = FloatArray(outputLength)
        for (i in 0 until outputLength) {
            val idx = i + halfPad
            if (idx in acc.indices && winSum[idx] > 1e-6f) {
                out[i] = (acc[idx] / winSum[idx]).coerceIn(-1f, 1f)
            }
        }
        return out
    }

    /**
     * Linkwitz-Riley-inspired crossover blend between original low-band speech
     * and enhanced high-frequency harmonic extension from LavaSR v2.
     */
    fun crossoverBlend(
        original48k: FloatArray,
        enhanced48k: FloatArray,
        crossoverHz: Float = 3800f,
        blendStrength: Float = 0.85f
    ): FloatArray {
        val len = minOf(original48k.size, enhanced48k.size)
        if (len == 0) return enhanced48k

        // 2-pole cascaded Butterworth-like low-pass (approx LR4 slope)
        val rc = 1.0 / (2.0 * PI * crossoverHz)
        val dt = 1.0 / VOCOS_SR
        val alpha = (dt / (rc + dt)).toFloat()

        var lp1Orig = 0f
        var lp2Orig = 0f
        var lp1Enh = 0f
        var lp2Enh = 0f
        val out = FloatArray(enhanced48k.size)
        val mix = blendStrength.coerceIn(0f, 1f)

        for (i in 0 until len) {
            val orig = original48k[i]
            val enh = enhanced48k[i]

            lp1Orig += alpha * (orig - lp1Orig)
            lp2Orig += alpha * (lp1Orig - lp2Orig)

            lp1Enh += alpha * (enh - lp1Enh)
            lp2Enh += alpha * (lp1Enh - lp2Enh)
            val enhHigh = enh - lp2Enh

            val merged = (lp2Orig * (1f - mix * 0.45f) + lp2Enh * (mix * 0.45f)) + enhHigh
            out[i] = softLimit(enh * mix + merged * (1f - mix))
        }
        for (i in len until enhanced48k.size) {
            out[i] = softLimit(enhanced48k[i])
        }
        return out
    }

    fun softLimit(sample: Float): Float {
        return when {
            sample > 0.98f -> 0.98f + (sample - 0.98f) * 0.1f
            sample < -0.98f -> -0.98f + (sample + 0.98f) * 0.1f
            else -> sample
        }.coerceIn(-1f, 1f)
    }
}
