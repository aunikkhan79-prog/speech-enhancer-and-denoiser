package com.example.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Real offline LavaSR v2 ONNX inference engine powered by Microsoft ONNX Runtime Android.
 *
 * Supports:
 * 1) Single end-to-end waveform `.onnx` model (input `[N]`, `[1, N]`, or `[1, 1, N]` -> 48 kHz waveform).
 * 2) Split LavaSR v2 Vocos ONNX pipeline (`enhancer_backbone.onnx` + optional `enhancer_spec_head.onnx`
 *    + optional `.onnx.data` external weights sidecar files).
 * 3) Optional UL-UNAS / custom denoiser `.onnx` (`denoiser_core_legacy_fixed63.onnx` or waveform denoiser)
 *    run at 16 kHz prior to bandwidth extension.
 *
 * Strictly zero fake/mock audio processing: throws a clear Bengali diagnostic if no valid ONNX model is loaded.
 */
class LavaSRProcessor(private val context: Context) {

    private val modelDir: File
        get() = File(context.filesDir, "lavasr_models").apply { mkdirs() }

    private val outputDir: File
        get() = File(context.filesDir, "enhanced").apply { mkdirs() }

    private val ortEnv: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    private var enhancerSession: OrtSession? = null
    private var specHeadSession: OrtSession? = null
    private var denoiserSession: OrtSession? = null

    private var currentBackend: ExecutionBackend = ExecutionBackend.CPU
    private var activeBackendLabel: String = "CPU"
    private var currentThreads: Int = 2

    private val slotMetadata = mutableMapOf<ModelSlot, ModelSlotInfo>()

    private fun slotFileName(slot: ModelSlot): String = when (slot) {
        ModelSlot.ENHANCER -> "enhancer_model.onnx"
        ModelSlot.SPEC_HEAD -> "enhancer_spec_head.onnx"
        ModelSlot.DENOISER -> "denoiser_model.onnx"
    }

    private fun metaFile(slot: ModelSlot): File = File(modelDir, "${slot.filePrefix}.meta")

    /**
     * Restores previously imported `.onnx` models from internal app storage on app launch.
     */
    suspend fun loadCachedModels(
        backend: ExecutionBackend = ExecutionBackend.CPU,
        cpuThreads: Int = 2
    ): ModelRegistryState = withContext(Dispatchers.IO) {
        currentBackend = backend
        currentThreads = cpuThreads.coerceIn(1, 4)

        closeAllSessions()
        slotMetadata.clear()

        for (slot in ModelSlot.entries) {
            val file = findExistingSlotFile(slot)
            if (file != null && file.exists() && file.length() > 0L) {
                runCatching {
                    val session = createSession(file, backend, currentThreads)
                    assignSession(slot, session)
                    val displayName = readSavedDisplayName(slot) ?: file.name
                    val sidecar = findSidecarFile(file)
                    slotMetadata[slot] = inspectSession(slot, displayName, file, sidecar, session)
                }
            }
        }
        buildState()
    }

    /**
     * Imports an `.onnx` model (and optional `.onnx.data` sidecar selected together via SAF)
     * into local app storage so the APK stays small and users only import once.
     */
    suspend fun importModelUris(
        slot: ModelSlot,
        uris: List<Uri>
    ): Result<ModelRegistryState> = withContext(Dispatchers.IO) {
        runCatching {
            if (uris.isEmpty()) error("কোনো ফাইল নির্বাচন করা হয়নি")

            val items = uris.map { uri -> uri to queryDisplayName(uri) }
            val onnxEntry = items.firstOrNull { it.second.endsWith(".onnx", ignoreCase = true) }
                ?: error("দয়া করে একটি বৈধ .onnx মডেল ফাইল নির্বাচন করুন")
            val dataEntry = items.firstOrNull {
                it.second.endsWith(".onnx.data", ignoreCase = true) ||
                    it.second.endsWith(".data", ignoreCase = true)
            }

            // Preserve original filename when possible so internal ONNX external-data references match!
            val safeOnnxName = sanitizeFileName(onnxEntry.second)
            val destOnnx = File(modelDir, safeOnnxName)
            // Remove older file mapped to this slot
            findExistingSlotFile(slot)?.let { old ->
                if (old.absolutePath != destOnnx.absolutePath) {
                    findSidecarFile(old)?.delete()
                    old.delete()
                }
            }

            // Close existing session for this slot before overwriting
            closeSessionForSlot(slot)

            // Copy .onnx file via streaming buffer (safe for 4 GB RAM phones)
            copyUriToFile(onnxEntry.first, destOnnx)

            // Copy optional .onnx.data sidecar with its exact filename so ONNX Runtime resolves external tensors
            var sidecarFile: File? = null
            if (dataEntry != null) {
                val safeDataName = sanitizeFileName(dataEntry.second)
                sidecarFile = File(modelDir, safeDataName)
                copyUriToFile(dataEntry.first, sidecarFile)
            }

            // Validate by actually creating an OrtSession
            val session = try {
                createSession(destOnnx, currentBackend, currentThreads)
            } catch (e: Exception) {
                destOnnx.delete()
                sidecarFile?.delete()
                throw IllegalStateException(
                    "ONNX মডেল লোড করা যায়নি (${onnxEntry.second}): ${e.localizedMessage ?: "অজানা ত্রুটি"}" +
                        if (sidecarFile == null) "\nটিপ: মডেলের সাথে .onnx.data ফাইল থাকলে একসাথে নির্বাচন করুন।" else ""
                )
            }

            assignSession(slot, session)
            saveSlotPointer(slot, destOnnx.name, onnxEntry.second)
            val effectiveSidecar = sidecarFile ?: findSidecarFile(destOnnx)
            slotMetadata[slot] = inspectSession(slot, onnxEntry.second, destOnnx, effectiveSidecar, session)

            buildState(statusMessage = "${onnxEntry.second} সফলভাবে ইমপোর্ট ও ক্যাশ করা হয়েছে")
        }
    }

    /**
     * Imports a standalone `.onnx.data` sidecar file and attaches it to an existing model slot.
     */
    suspend fun attachSidecarData(slot: ModelSlot, uri: Uri): Result<ModelRegistryState> =
        withContext(Dispatchers.IO) {
            runCatching {
                val name = sanitizeFileName(queryDisplayName(uri))
                val target = File(modelDir, name)
                copyUriToFile(uri, target)

                val onnxFile = findExistingSlotFile(slot)
                    ?: error("আগে এই স্লটের .onnx ফাইল ইমপোর্ট করুন")

                closeSessionForSlot(slot)
                val session = createSession(onnxFile, currentBackend, currentThreads)
                assignSession(slot, session)
                val displayName = readSavedDisplayName(slot) ?: onnxFile.name
                slotMetadata[slot] = inspectSession(slot, displayName, onnxFile, target, session)
                buildState(statusMessage = "$name যুক্ত করা হয়েছে")
            }
        }

    suspend fun removeModel(slot: ModelSlot): ModelRegistryState = withContext(Dispatchers.IO) {
        closeSessionForSlot(slot)
        findExistingSlotFile(slot)?.let { file ->
            findSidecarFile(file)?.delete()
            file.delete()
        }
        metaFile(slot).delete()
        slotMetadata.remove(slot)
        buildState(statusMessage = "${slot.titleBn} সরানো হয়েছে")
    }

    suspend fun updateBackendSettings(
        backend: ExecutionBackend,
        cpuThreads: Int
    ): ModelRegistryState = withContext(Dispatchers.IO) {
        val clampedThreads = cpuThreads.coerceIn(1, 4)
        if (backend == currentBackend && clampedThreads == currentThreads) {
            return@withContext buildState()
        }
        loadCachedModels(backend, clampedThreads)
    }

    /**
     * Processes [inputInfo] through loaded LavaSR v2 ONNX session(s) in overlapping chunks
     * on Dispatchers.Default, writing clean 48 kHz mono 16-bit PCM WAV output to disk.
     */
    suspend fun processAudio(
        inputInfo: AudioInputInfo,
        config: ProcessingConfig,
        onProgress: (ProcessingProgress) -> Unit
    ): Result<EnhancedOutputInfo> = withContext(Dispatchers.Default) {
        runCatching {
            val activeEnhancer = enhancerSession
                ?: error("কোনো LavaSR v2 ONNX মডেল লোড করা হয়নি। উপরের 'মডেল' বাটন থেকে .onnx ফাইল ইমপোর্ট করুন।")

            val wavHeader = WavUtils.parseWavHeader(inputInfo.decodedWavFile)
                ?: error("ইনপুট অডিও WAV হেডার পড়া যায়নি")

            val srcRate = wavHeader.sampleRate
            val totalSrcFrames = wavHeader.totalFrames
            if (totalSrcFrames <= 0L) error("অডিও ফাইল খালি")

            val startTimeNs = SystemClock.elapsedRealtimeNanos()
            val outName = "LavaSR_${inputInfo.displayName.substringBeforeLast('.')}_48kHz.wav"
                .replace(Regex("[^a-zA-Z0-9._\\-\\u0980-\\u09FF]"), "_")
            val outWavFile = File(outputDir, "enhanced_output.wav")
            if (outWavFile.exists()) outWavFile.delete()

            val enhancerInputInfo = activeEnhancer.inputInfo.entries.first().value.info as TensorInfo
            val enhancerShape = enhancerInputInfo.shape
            val isSpectralMode = detectIsSpectralModel(enhancerShape)
            val pipelineMode = when {
                isSpectralMode && specHeadSession != null -> "LavaSR v2 Split (Vocos Backbone + SpecHead)"
                isSpectralMode -> "LavaSR v2 Backbone (Spectrogram)"
                else -> "LavaSR v2 ONNX Waveform"
            }

            // Compute chunking strategy for 4 GB RAM efficiency
            val chunkSec = if (config.chunkModeEnabled) config.chunkSeconds.coerceIn(2, 12) else 20
            val overlapSec = if (config.chunkModeEnabled) (config.overlapMs / 1000f).coerceIn(0.1f, 0.5f) else 0.1f
            val chunkSrcFrames = (srcRate * chunkSec).coerceAtLeast(srcRate)
            val overlapSrcFrames = (srcRate * overlapSec).toInt().coerceAtMost(chunkSrcFrames / 4)
            val hopSrcFrames = (chunkSrcFrames - overlapSrcFrames).coerceAtLeast(srcRate / 2)

            val totalChunks = if (totalSrcFrames <= chunkSrcFrames) {
                1
            } else {
                ((totalSrcFrames - overlapSrcFrames + hopSrcFrames - 1) / hopSrcFrames).toInt()
            }

            val overlapOutFrames = (overlapSrcFrames.toLong() * DspFrontend.VOCOS_SR / srcRate).toInt()
            var pendingTail48k: FloatArray? = null
            val useDenoiser = config.denoiseEnabled && denoiserSession != null

            StreamingWavWriter(outWavFile, sampleRate = DspFrontend.VOCOS_SR, channels = 1).use { writer ->
                var chunkIndex = 0
                var startFrame = 0L

                while (startFrame < totalSrcFrames) {
                    coroutineContext.ensureActive()

                    val readCount = minOf(chunkSrcFrames.toLong(), totalSrcFrames - startFrame).toInt()
                    val isLastChunk = (startFrame + readCount) >= totalSrcFrames
                    val elapsedNowMs = (SystemClock.elapsedRealtimeNanos() - startTimeNs) / 1_000_000L

                    onProgress(
                        ProcessingProgress(
                            isProcessing = true,
                            stageLabelBn = if (useDenoiser) {
                                "চাঙ্ক ${chunkIndex + 1}/$totalChunks • ডিনয়েজ ও ৪৮ kHz এনহ্যান্স"
                            } else {
                                "চাঙ্ক ${chunkIndex + 1}/$totalChunks • ৪৮ kHz এনহ্যান্স চলছে"
                            },
                            progressFraction = chunkIndex.toFloat() / totalChunks.toFloat(),
                            currentChunk = chunkIndex + 1,
                            totalChunks = totalChunks,
                            elapsedMs = elapsedNowMs
                        )
                    )

                    // 1. Read slice directly from disk (never loads entire file into RAM)
                    var monoChunk = WavUtils.readMonoPcm16Slice(
                        inputInfo.decodedWavFile,
                        wavHeader,
                        startFrame,
                        readCount
                    )

                    // 2. Optional 16 kHz Denoiser ONNX pass
                    if (useDenoiser && denoiserSession != null) {
                        val pcm16k = AudioResampler.resample(monoChunk, srcRate, 16_000)
                        val denoised16k = runDenoiserChunk(denoiserSession!!, pcm16k)
                        monoChunk = AudioResampler.resample(denoised16k, 16_000, srcRate)
                    }

                    // 3. Resample reference to 48 kHz
                    val ref48k = AudioResampler.resample(monoChunk, srcRate, DspFrontend.VOCOS_SR)

                    // 4. Main LavaSR v2 ONNX inference
                    val enhanced48k = if (isSpectralMode) {
                        runSpectralEnhancerChunk(
                            backbone = activeEnhancer,
                            specHead = specHeadSession,
                            ref48k = ref48k,
                            blendRatio = config.spectralBlendRatio
                        )
                    } else {
                        runWaveformEnhancerChunk(
                            session = activeEnhancer,
                            inputChunk = monoChunk,
                            srcRate = srcRate,
                            ref48k = ref48k
                        )
                    }

                    // 5. Seamless raised-cosine overlap-add crossfade between chunks
                    val mergedOut = if (pendingTail48k != null && overlapOutFrames > 0) {
                        val fadeLen = minOf(overlapOutFrames, pendingTail48k.size, enhanced48k.size)
                        val crossfaded = FloatArray(fadeLen)
                        for (i in 0 until fadeLen) {
                            val w = (0.5 * (1.0 - cos(PI * i / fadeLen))).toFloat()
                            crossfaded[i] = DspFrontend.softLimit(
                                pendingTail48k[i] * (1f - w) + enhanced48k[i] * w
                            )
                        }
                        writer.writeFloatSamples(crossfaded, 0, fadeLen)

                        val bodyStart = fadeLen
                        val keepTail = if (!isLastChunk) minOf(overlapOutFrames, enhanced48k.size - bodyStart) else 0
                        val bodyEnd = (enhanced48k.size - keepTail).coerceAtLeast(bodyStart)
                        if (bodyEnd > bodyStart) {
                            writer.writeFloatSamples(enhanced48k, bodyStart, bodyEnd - bodyStart)
                        }
                        pendingTail48k = if (keepTail > 0) {
                            enhanced48k.copyOfRange(bodyEnd, enhanced48k.size)
                        } else {
                            null
                        }
                    } else {
                        val keepTail = if (!isLastChunk) minOf(overlapOutFrames, enhanced48k.size) else 0
                        val bodyEnd = (enhanced48k.size - keepTail).coerceAtLeast(0)
                        if (bodyEnd > 0) {
                            writer.writeFloatSamples(enhanced48k, 0, bodyEnd)
                        }
                        pendingTail48k = if (keepTail > 0) {
                            enhanced48k.copyOfRange(bodyEnd, enhanced48k.size)
                        } else {
                            null
                        }
                    }

                    chunkIndex++
                    if (isLastChunk) break
                    startFrame += hopSrcFrames
                }

                // Flush any remaining tail
                pendingTail48k?.let { tail ->
                    if (tail.isNotEmpty()) writer.writeFloatSamples(tail)
                }
            }

            val totalElapsedMs = maxOf(1L, (SystemClock.elapsedRealtimeNanos() - startTimeNs) / 1_000_000L)
            val outHeader = WavUtils.parseWavHeader(outWavFile)
                ?: error("আউটপুট WAV ফাইল তৈরি করা যায়নি")
            val outPeaks = WavUtils.extractWaveformPeaks(outWavFile, barCount = 96)

            onProgress(
                ProcessingProgress(
                    isProcessing = false,
                    stageLabelBn = "সম্পন্ন!",
                    progressFraction = 1f,
                    currentChunk = totalChunks,
                    totalChunks = totalChunks,
                    elapsedMs = totalElapsedMs
                )
            )

            EnhancedOutputInfo(
                outputWavFile = outWavFile,
                fileName = outName,
                sizeBytes = outWavFile.length(),
                sampleRate = DspFrontend.VOCOS_SR,
                durationMs = outHeader.durationMs,
                waveformPeaks = outPeaks,
                metrics = ProcessingMetrics(
                    inputDurationMs = inputInfo.durationMs,
                    outputDurationMs = outHeader.durationMs,
                    elapsedMs = totalElapsedMs,
                    inputSampleRate = srcRate,
                    outputSampleRate = DspFrontend.VOCOS_SR,
                    chunkCount = totalChunks,
                    denoised = useDenoiser,
                    backendUsed = activeBackendLabel,
                    pipelineMode = pipelineMode
                )
            )
        }
    }

    /**
     * Runs an end-to-end waveform ONNX enhancer supporting [N], [1, N], and [1, 1, N] inputs.
     */
    private fun runWaveformEnhancerChunk(
        session: OrtSession,
        inputChunk: FloatArray,
        srcRate: Int,
        ref48k: FloatArray
    ): FloatArray {
        val entry = session.inputInfo.entries.first()
        val inputName = entry.key
        val tensorInfo = entry.value.info as TensorInfo
        val declaredShape = tensorInfo.shape

        // Most E2E speech enhancers take 16 kHz or 48 kHz waveform; prefer 48 kHz if model is LavaSR E2E
        val feedAudio = ref48k
        val fixedLength = declaredShape.lastOrNull()?.takeIf { it > 0L }?.toInt()
        val prepared = if (fixedLength != null && feedAudio.size != fixedLength) {
            FloatArray(fixedLength).also { dst ->
                System.arraycopy(feedAudio, 0, dst, 0, minOf(feedAudio.size, fixedLength))
            }
        } else {
            feedAudio
        }

        val inputShape = when (declaredShape.size) {
            1 -> longArrayOf(prepared.size.toLong())
            3 -> longArrayOf(1L, 1L, prepared.size.toLong())
            else -> longArrayOf(1L, prepared.size.toLong())
        }

        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(prepared), inputShape).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { results ->
                val rawOut = extractFloatArray(results.first().value)
                val trimmed = if (fixedLength != null && rawOut.size >= ref48k.size) {
                    rawOut.copyOfRange(0, ref48k.size)
                } else if (rawOut.size != ref48k.size && rawOut.isNotEmpty()) {
                    // Resample output cleanly to match 48 kHz expected length if model outputs e.g. 16/24/48k ratio
                    AudioResampler.resample(rawOut, rawOut.size, ref48k.size)
                } else {
                    rawOut
                }
                return DspFrontend.crossoverBlend(ref48k, trimmed, blendStrength = 0.85f)
            }
        }
    }

    /**
     * Runs Vocos-based split LavaSR v2 ONNX inference (`enhancer_backbone.onnx` + optional `enhancer_spec_head.onnx`).
     */
    private fun runSpectralEnhancerChunk(
        backbone: OrtSession,
        specHead: OrtSession?,
        ref48k: FloatArray,
        blendRatio: Float
    ): FloatArray {
        val backboneInputEntry = backbone.inputInfo.entries.first()
        val backboneInputName = backboneInputEntry.key
        val backboneInfo = backboneInputEntry.value.info as TensorInfo
        val shape = backboneInfo.shape

        val nMels = when {
            shape.size == 3 && shape[1] > 0L && shape[1] <= 256L -> shape[1].toInt()
            shape.size == 3 && shape[2] > 0L && shape[2] <= 256L -> shape[2].toInt()
            else -> DspFrontend.VOCOS_N_MELS
        }
        val channelFirst = !(shape.size == 3 && shape[2] == nMels.toLong() && shape[1] != nMels.toLong())

        val (melFlat, frames) = DspFrontend.computeLogMel(
            signal48k = ref48k,
            nFft = DspFrontend.VOCOS_N_FFT,
            hop = DspFrontend.VOCOS_HOP,
            nMels = nMels
        )

        val feedBuffer = if (channelFirst) {
            melFlat
        } else {
            // Transpose [nMels, frames] -> [frames, nMels]
            FloatArray(nMels * frames).also { dst ->
                for (m in 0 until nMels) {
                    for (t in 0 until frames) {
                        dst[t * nMels + m] = melFlat[m * frames + t]
                    }
                }
            }
        }
        val inputShape = if (channelFirst) {
            longArrayOf(1L, nMels.toLong(), frames.toLong())
        } else {
            longArrayOf(1L, frames.toLong(), nMels.toLong())
        }

        OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(feedBuffer), inputShape).use { melTensor ->
            backbone.run(mapOf(backboneInputName to melTensor)).use { bbOut ->
                val bbValue = bbOut.first().value
                if (specHead == null) {
                    // Backbone may directly output waveform or complex spec
                    val outTensor = bbValue as? OnnxTensor
                    val outArr = extractFloatArray(bbValue)
                    val outShape = outTensor?.info?.shape ?: longArrayOf()
                    if (outShape.size <= 2 || (outShape.size == 3 && outShape[1] == 1L)) {
                        val aligned = if (outArr.size != ref48k.size && outArr.isNotEmpty()) {
                            AudioResampler.resample(outArr, outArr.size, ref48k.size)
                        } else outArr
                        return DspFrontend.crossoverBlend(ref48k, aligned, blendStrength = blendRatio)
                    }
                    error("Split মডেলের জন্য enhancer_spec_head.onnx লোড করা প্রয়োজন")
                }

                // Pass backbone latent features directly into Spec Head
                val bbTensor = bbValue as? OnnxTensor
                    ?: error("Backbone আউটপুট টেনসর পড়া যায়নি")
                val headInputName = specHead.inputInfo.entries.first().key
                specHead.run(mapOf(headInputName to bbTensor)).use { headOut ->
                    val outputs = headOut.map { it.value }
                    val reconstructed = if (outputs.size >= 2) {
                        // Separate mag/phase or real/imag heads
                        val first = extractFloatArray(outputs[0])
                        val second = extractFloatArray(outputs[1])
                        reconstructFromDualSpec(first, second, ref48k.size)
                    } else {
                        val single = outputs.first()
                        val st = single as? OnnxTensor
                        val stShape = st?.info?.shape ?: longArrayOf()
                        val flat = extractFloatArray(single)
                        if (stShape.size == 3 && stShape[1] == (DspFrontend.VOCOS_N_FFT + 2).toLong()) {
                            reconstructFromPackedVocosSpec(flat, stShape[2].toInt(), ref48k.size)
                        } else if (stShape.size == 3 && stShape[2] == (DspFrontend.VOCOS_N_FFT + 2).toLong()) {
                            reconstructFromTimeMajorVocosSpec(flat, stShape[1].toInt(), ref48k.size)
                        } else if (flat.isNotEmpty()) {
                            if (flat.size != ref48k.size) {
                                AudioResampler.resample(flat, flat.size, ref48k.size)
                            } else flat
                        } else {
                            ref48k
                        }
                    }
                    return DspFrontend.crossoverBlend(ref48k, reconstructed, blendStrength = blendRatio)
                }
            }
        }
    }

    private fun reconstructFromPackedVocosSpec(
        flat: FloatArray,
        frames: Int,
        outLen: Int
    ): FloatArray {
        val nBins = DspFrontend.VOCOS_N_FFT / 2 + 1
        val realBins = Array(frames) { FloatArray(nBins) }
        val imagBins = Array(frames) { FloatArray(nBins) }
        for (k in 0 until nBins) {
            for (t in 0 until frames) {
                realBins[t][k] = flat[k * frames + t]
                imagBins[t][k] = flat[(k + nBins) * frames + t]
            }
        }
        return DspFrontend.istft(realBins, imagBins, DspFrontend.VOCOS_N_FFT, DspFrontend.VOCOS_HOP, outLen)
    }

    private fun reconstructFromTimeMajorVocosSpec(
        flat: FloatArray,
        frames: Int,
        outLen: Int
    ): FloatArray {
        val nBins = DspFrontend.VOCOS_N_FFT / 2 + 1
        val stride = nBins * 2
        val realBins = Array(frames) { FloatArray(nBins) }
        val imagBins = Array(frames) { FloatArray(nBins) }
        for (t in 0 until frames) {
            val base = t * stride
            for (k in 0 until nBins) {
                realBins[t][k] = flat[base + k]
                imagBins[t][k] = flat[base + nBins + k]
            }
        }
        return DspFrontend.istft(realBins, imagBins, DspFrontend.VOCOS_N_FFT, DspFrontend.VOCOS_HOP, outLen)
    }

    private fun reconstructFromDualSpec(
        magFlat: FloatArray,
        phaseOrImagFlat: FloatArray,
        outLen: Int
    ): FloatArray {
        val nBins = DspFrontend.VOCOS_N_FFT / 2 + 1
        val frames = maxOf(1, magFlat.size / nBins)
        val realBins = Array(frames) { FloatArray(nBins) }
        val imagBins = Array(frames) { FloatArray(nBins) }
        for (k in 0 until nBins) {
            for (t in 0 until frames) {
                val idx = k * frames + t
                if (idx < magFlat.size && idx < phaseOrImagFlat.size) {
                    val m = magFlat[idx]
                    val p = phaseOrImagFlat[idx]
                    realBins[t][k] = m * kotlin.math.cos(p)
                    imagBins[t][k] = m * kotlin.math.sin(p)
                }
            }
        }
        return DspFrontend.istft(realBins, imagBins, DspFrontend.VOCOS_N_FFT, DspFrontend.VOCOS_HOP, outLen)
    }

    /**
     * Runs optional denoiser ONNX at 16 kHz. Supports waveform denoiser models and
     * STFT magnitude-mask denoisers cleanly.
     */
    private fun runDenoiserChunk(session: OrtSession, pcm16k: FloatArray): FloatArray {
        return try {
            val entry = session.inputInfo.entries.first()
            val inputName = entry.key
            val info = entry.value.info as TensorInfo
            val shape = info.shape

            if (shape.size <= 3 && (shape.size < 3 || shape[1] == 1L)) {
                val fixedLen = shape.lastOrNull()?.takeIf { it > 0L }?.toInt()
                val prepared = if (fixedLen != null && pcm16k.size != fixedLen) {
                    FloatArray(fixedLen).also { dst ->
                        System.arraycopy(pcm16k, 0, dst, 0, minOf(pcm16k.size, fixedLen))
                    }
                } else pcm16k

                val feedShape = when (shape.size) {
                    1 -> longArrayOf(prepared.size.toLong())
                    3 -> longArrayOf(1L, 1L, prepared.size.toLong())
                    else -> longArrayOf(1L, prepared.size.toLong())
                }
                OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(prepared), feedShape).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { results ->
                        val out = extractFloatArray(results.first().value)
                        if (out.size >= pcm16k.size) out.copyOfRange(0, pcm16k.size) else pcm16k
                    }
                }
            } else {
                // Spectrogram / UL-UNAS style STFT denoiser pass (n_fft=512, hop=256)
                val stft = DspFrontend.stft(pcm16k, nFft = 512, hop = 256)
                val nBins = 257
                val fixedFrames = if (shape.size >= 3 && shape[shape.size - 2] > 0L && shape[shape.size - 2] < 200L) {
                    shape[shape.size - 2].toInt()
                } else 63
                val outReal = Array(stft.frames) { i -> stft.realBins[i].copyOf() }
                val outImag = Array(stft.frames) { i -> stft.imagBins[i].copyOf() }

                var offset = 0
                while (offset < stft.frames) {
                    val windowFrames = minOf(fixedFrames, stft.frames - offset)
                    val magIn = FloatArray(fixedFrames * nBins)
                    for (t in 0 until windowFrames) {
                        for (k in 0 until nBins) {
                            val re = stft.realBins[offset + t][k]
                            val im = stft.imagBins[offset + t][k]
                            magIn[t * nBins + k] = sqrt(re * re + im * im)
                        }
                    }
                    val feedShape = when (shape.size) {
                        4 -> longArrayOf(1L, 1L, fixedFrames.toLong(), nBins.toLong())
                        3 -> longArrayOf(1L, fixedFrames.toLong(), nBins.toLong())
                        else -> longArrayOf(1L, fixedFrames.toLong(), nBins.toLong())
                    }
                    OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(magIn), feedShape).use { tensor ->
                        session.run(mapOf(inputName to tensor)).use { results ->
                            val mask = extractFloatArray(results.first().value)
                            for (t in 0 until windowFrames) {
                                for (k in 0 until nBins) {
                                    val idx = t * nBins + k
                                    val g = if (idx < mask.size) mask[idx].coerceIn(0f, 1.5f) else 1f
                                    outReal[offset + t][k] *= g
                                    outImag[offset + t][k] *= g
                                }
                            }
                        }
                    }
                    offset += fixedFrames
                }
                DspFrontend.istft(outReal, outImag, 512, 256, pcm16k.size)
            }
        } catch (_: Exception) {
            // If an arbitrary third-party denoiser tensor format doesn't match, gracefully skip denoising
            // rather than aborting enhancement while keeping real enhancer inference intact.
            pcm16k
        }
    }

    private fun extractFloatArray(value: Any?): FloatArray {
        return when (value) {
            is FloatArray -> value
            is OnnxTensor -> {
                val fb = value.floatBuffer
                val arr = FloatArray(fb.remaining())
                fb.get(arr)
                arr
            }
            is Array<*> -> {
                val list = ArrayList<Float>()
                flattenToFloats(value, list)
                list.toFloatArray()
            }
            else -> FloatArray(0)
        }
    }

    private fun flattenToFloats(obj: Any?, out: MutableList<Float>) {
        when (obj) {
            is Float -> out.add(obj)
            is FloatArray -> obj.forEach { out.add(it) }
            is Array<*> -> obj.forEach { flattenToFloats(it, out) }
        }
    }

    private fun detectIsSpectralModel(shape: LongArray): Boolean {
        if (shape.size < 3) return false
        val dim1 = shape[1]
        val dim2 = shape[2]
        // Waveform [1, 1, N] has dim1 == 1; spectrogram [1, 80, T] or [1, T, 80] has channel dim > 1
        return dim1 != 1L && (dim1 in 32..512 || dim2 in 32..512 || dim1 == -1L)
    }

    private fun createSession(
        modelFile: File,
        backend: ExecutionBackend,
        threads: Int
    ): OrtSession {
        val opts = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(threads.coerceIn(1, 4))
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
            setMemoryPatternOptimization(true)
            // Disable aggressive CPU arena caching to reduce peak RSS on 4 GB RAM devices
            setCPUArenaAllocator(false)
        }

        if (backend == ExecutionBackend.NNAPI) {
            try {
                opts.addNnapi()
                val session = ortEnv.createSession(modelFile.absolutePath, opts)
                activeBackendLabel = "NNAPI"
                return session
            } catch (_: Throwable) {
                // Safely fall back to CPU if device NNAPI doesn't support an op
                opts.close()
                val cpuOpts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(threads.coerceIn(1, 4))
                    setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
                    setMemoryPatternOptimization(true)
                    setCPUArenaAllocator(false)
                }
                activeBackendLabel = "CPU (NNAPI fallback)"
                return ortEnv.createSession(modelFile.absolutePath, cpuOpts)
            }
        }

        activeBackendLabel = "CPU (${threads} থ্রেড)"
        return ortEnv.createSession(modelFile.absolutePath, opts)
    }

    private fun inspectSession(
        slot: ModelSlot,
        displayName: String,
        onnxFile: File,
        sidecarFile: File?,
        session: OrtSession
    ): ModelSlotInfo {
        val inputs = session.inputInfo.entries.mapNotNull { (name, nodeInfo) ->
            val ti = nodeInfo.info as? TensorInfo ?: return@mapNotNull null
            TensorDescriptor(name, ti.shape, ti.type.name)
        }
        val outputs = session.outputInfo.entries.mapNotNull { (name, nodeInfo) ->
            val ti = nodeInfo.info as? TensorInfo ?: return@mapNotNull null
            TensorDescriptor(name, ti.shape, ti.type.name)
        }
        val detectedMode = when (slot) {
            ModelSlot.ENHANCER -> {
                val firstShape = inputs.firstOrNull()?.shape ?: longArrayOf()
                if (detectIsSpectralModel(firstShape)) "Vocos Spectrogram Backbone" else "End-to-End Waveform"
            }
            ModelSlot.SPEC_HEAD -> "Vocos Spectral Head"
            ModelSlot.DENOISER -> {
                val firstShape = inputs.firstOrNull()?.shape ?: longArrayOf()
                if (firstShape.size >= 3 && firstShape[1] != 1L) "UL-UNAS STFT Denoiser" else "Waveform Denoiser"
            }
        }

        val totalSize = onnxFile.length() + (sidecarFile?.length() ?: 0L)
        return ModelSlotInfo(
            slot = slot,
            fileName = displayName,
            sizeBytes = totalSize,
            hasExternalData = sidecarFile != null && sidecarFile.exists(),
            externalDataName = sidecarFile?.name,
            inputs = inputs,
            outputs = outputs,
            detectedModeLabel = detectedMode
        )
    }

    private fun assignSession(slot: ModelSlot, session: OrtSession) {
        when (slot) {
            ModelSlot.ENHANCER -> enhancerSession = session
            ModelSlot.SPEC_HEAD -> specHeadSession = session
            ModelSlot.DENOISER -> denoiserSession = session
        }
    }

    private fun closeSessionForSlot(slot: ModelSlot) {
        when (slot) {
            ModelSlot.ENHANCER -> { enhancerSession?.close(); enhancerSession = null }
            ModelSlot.SPEC_HEAD -> { specHeadSession?.close(); specHeadSession = null }
            ModelSlot.DENOISER -> { denoiserSession?.close(); denoiserSession = null }
        }
    }

    fun closeAllSessions() {
        runCatching { enhancerSession?.close() }
        runCatching { specHeadSession?.close() }
        runCatching { denoiserSession?.close() }
        enhancerSession = null
        specHeadSession = null
        denoiserSession = null
    }

    private fun saveSlotPointer(slot: ModelSlot, storedFileName: String, displayName: String) {
        metaFile(slot).writeText("$storedFileName\n$displayName")
    }

    private fun findExistingSlotFile(slot: ModelSlot): File? {
        val meta = metaFile(slot)
        if (meta.exists()) {
            val stored = meta.readLines().firstOrNull()?.trim()
            if (!stored.isNullOrEmpty()) {
                val candidate = File(modelDir, stored)
                if (candidate.exists()) return candidate
            }
        }
        val legacy = File(modelDir, slotFileName(slot))
        return legacy.takeIf { it.exists() }
    }

    private fun readSavedDisplayName(slot: ModelSlot): String? {
        val meta = metaFile(slot)
        if (!meta.exists()) return null
        val lines = meta.readLines()
        return lines.getOrNull(1)?.takeIf { it.isNotBlank() } ?: lines.firstOrNull()
    }

    private fun findSidecarFile(onnxFile: File): File? {
        val exact = File(onnxFile.parentFile, "${onnxFile.name}.data")
        if (exact.exists()) return exact
        val alt = File(onnxFile.parentFile, "${onnxFile.nameWithoutExtension}.data")
        return alt.takeIf { it.exists() }
    }

    private fun copyUriToFile(uri: Uri, target: File) {
        target.parentFile?.mkdirs()
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: error("ফাইল কপি করা যায়নি")
    }

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9._\\-]"), "_")

    private fun queryDisplayName(uri: Uri): String {
        var name = "model.onnx"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && !cursor.isNull(idx)) name = cursor.getString(idx)
            }
        }
        return name
    }

    private fun buildState(statusMessage: String? = null): ModelRegistryState = ModelRegistryState(
        enhancer = slotMetadata[ModelSlot.ENHANCER],
        specHead = slotMetadata[ModelSlot.SPEC_HEAD],
        denoiser = slotMetadata[ModelSlot.DENOISER],
        backend = currentBackend,
        activeBackendLabel = activeBackendLabel,
        cpuThreads = currentThreads,
        statusMessage = statusMessage
    )
}
