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
     * Exact 12 kHz frequency-domain merge for standalone LavaSR v2 (`enhancer.onnx`):
     * - Computes STFT of the resampled 48 kHz signal (low-band source: 0 Hz .. ~12 kHz)
     * - Converts predicted `(mag, phase)` spectrogram into complex high-band spectrum (above ~12 kHz)
     * - Applies a smooth raised-cosine crossover transition around [crossoverHz] (default 12,000 Hz)
     * - Inverts merged complex spectrum via overlap-add ISTFT to clean 48 kHz mono float PCM.
     */
    fun merge12kHzAndIstft(
        resampled48k: FloatArray,
        predMag: Array<FloatArray>,
        predPhase: Array<FloatArray>,
        nFft: Int,
        hop: Int,
        crossoverHz: Float = 12_000f,
        transitionWidthHz: Float = 1_600f,
        highBandGain: Float = 1.0f
    ): FloatArray {
        val origStft = stft(resampled48k, nFft = nFft, hop = hop)
        val nBins = nFft / 2 + 1
        val outFrames = origStft.frames
        val predFrames = minOf(predMag.size, predPhase.size)

        val mergedRe = Array(outFrames) { FloatArray(nBins) }
        val mergedIm = Array(outFrames) { FloatArray(nBins) }

        val lowEdgeHz = (crossoverHz - transitionWidthHz / 2f).coerceAtLeast(1_000f)
        val highEdgeHz = (crossoverHz + transitionWidthHz / 2f).coerceAtMost(VOCOS_SR / 2f)
        val binHz = VOCOS_SR.toFloat() / nFft.toFloat()

        // Precompute smooth raised-cosine crossover weights per frequency bin
        val highWeights = FloatArray(nBins) { k ->
            val freq = k * binHz
            when {
                freq <= lowEdgeHz -> 0f
                freq >= highEdgeHz -> 1f
                else -> {
                    val t = (freq - lowEdgeHz) / (highEdgeHz - lowEdgeHz)
                    (0.5 * (1.0 - cos(PI * t))).toFloat()
                }
            }
        }

        val gain = highBandGain.coerceIn(0f, 1.5f)

        for (t in 0 until outFrames) {
            val oRe = origStft.realBins[t]
            val oIm = origStft.imagBins[t]
            val hasPred = t < predFrames

            if (!hasPred) {
                System.arraycopy(oRe, 0, mergedRe[t], 0, nBins)
                System.arraycopy(oIm, 0, mergedIm[t], 0, nBins)
                continue
            }

            val mRow = predMag[t]
            val pRow = predPhase[t]
            val availBins = minOf(nBins, mRow.size, pRow.size)

            for (k in 0 until availBins) {
                val wHigh = highWeights[k]
                if (wHigh <= 0f) {
                    // Pure low-band from resampled 48 kHz signal
                    mergedRe[t][k] = oRe[k]
                    mergedIm[t][k] = oIm[k]
                } else {
                    val mag = mRow[k].coerceIn(0f, 100f) * gain
                    val ph = pRow[k]
                    val pRe = mag * cos(ph)
                    val pIm = mag * sin(ph)
                    if (wHigh >= 1f) {
                        mergedRe[t][k] = pRe
                        mergedIm[t][k] = pIm
                    } else {
                        val wLow = 1f - wHigh
                        mergedRe[t][k] = oRe[k] * wLow + pRe * wHigh
                        mergedIm[t][k] = oIm[k] * wLow + pIm * wHigh
                    }
                }
            }
            for (k in availBins until nBins) {
                mergedRe[t][k] = oRe[k]
                mergedIm[t][k] = oIm[k]
            }
        }

        val reconstructed = istft(
            realBins = mergedRe,
            imagBins = mergedIm,
            nFft = nFft,
            hop = hop,
            outputLength = resampled48k.size
        )

        for (i in reconstructed.indices) {
            reconstructed[i] = softLimit(reconstructed[i])
        }
        return reconstructed
    }

    /**
     * Gentle spectral-gate noise reduction applied in low-power frames when the user enables
     * the Denoise toggle on the single standalone enhancer.onnx model (no separate denoiser file needed).
     */
    fun lightSpectralDenoise(signal: FloatArray, sampleRate: Int): FloatArray {
        if (signal.size < 1024) return signal
        val nFft = if (sampleRate >= 40_000) 1024 else 512
        val hop = nFft / 2
        val stftRes = stft(signal, nFft = nFft, hop = hop)
        val nBins = nFft / 2 + 1
        val frames = stftRes.frames

        // Estimate per-bin noise floor from the 15th percentile energy across frames
        val noiseFloor = FloatArray(nBins)
        val binMags = FloatArray(frames)
        val pIdx = (frames * 0.15f).toInt().coerceIn(0, frames - 1)
        for (k in 0 until nBins) {
            for (t in 0 until frames) {
                val re = stftRes.realBins[t][k]
                val im = stftRes.imagBins[t][k]
                binMags[t] = sqrt(re * re + im * im)
            }
            binMags.sort()
            noiseFloor[k] = binMags[pIdx]
        }

        // Smooth Wiener-like attenuation keeping speech harmonics natural
        val overSub = 1.35f
        val minGain = 0.18f
        for (t in 0 until frames) {
            for (k in 0 until nBins) {
                val re = stftRes.realBins[t][k]
                val im = stftRes.imagBins[t][k]
                val mag = sqrt(re * re + im * im)
                val gain = if (mag > 1e-6f) {
                    ((mag - overSub * noiseFloor[k]) / mag).coerceIn(minGain, 1f)
                } else minGain
                stftRes.realBins[t][k] = re * gain
                stftRes.imagBins[t][k] = im * gain
            }
        }
        return istft(stftRes.realBins, stftRes.imagBins, nFft, hop, signal.size)
    }

    /**
     * Linkwitz-Riley-inspired crossover blend between original low-band speech
     * and enhanced high-frequency harmonic extension.
     */
    fun crossoverBlend(
        original48k: FloatArray,
        enhanced48k: FloatArray,
        crossoverHz: Float = 12_000f,
        blendStrength: Float = 0.85f
    ): FloatArray {
        val len = minOf(original48k.size, enhanced48k.size)
        if (len == 0) return enhanced48k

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

            val merged = (lp2Orig * (1f - mix * 0.25f) + lp2Enh * (mix * 0.25f)) + enhHigh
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
