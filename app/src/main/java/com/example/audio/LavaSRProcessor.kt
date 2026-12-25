package com.example.audio

import ai.onnxruntime.OnnxJavaType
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
import java.nio.LongBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Exception carrying exact bilingual diagnostics + detected ONNX tensor metadata.
 */
class LavaSRDiagnosticException(
    val userMessageBn: String,
    val debugDetails: String,
    cause: Throwable? = null
) : RuntimeException("$userMessageBn\n$debugDetails", cause)

/**
 * Offline LavaSR v2 standalone `enhancer.onnx` engine (56.5 MB, Vocos backend,
 * e.g. from https://huggingface.co/stellars/velvet-voice-small-onnx).
 *
 * - Single `.onnx` file cached locally in internal app storage (no sidecar files required).
 * - Dynamically inspects `session.inputInfo`, `session.inputNames`, and `session.outputNames`.
 * - Resamples input chunks to 24 kHz (or detected sample rate) for `enhancer.onnx`.
 * - Reconstructs clean 48 kHz mono PCM via ISTFT + 12 kHz frequency-domain crossover merge
 *   (low-band from resampled 48 kHz signal + high-band from predicted magnitude & phase).
 * - Streams overlapping chunks on Dispatchers.Default to stay safe on 4 GB RAM phones.
 */
class LavaSRProcessor(private val context: Context) {

    private val modelDir: File
        get() = File(context.filesDir, "lavasr_models").apply { mkdirs() }

    private val outputDir: File
        get() = File(context.filesDir, "enhanced").apply { mkdirs() }

    private val cachedModelFile: File
        get() = File(modelDir, "enhancer.onnx")

    private val metaFile: File
        get() = File(modelDir, "enhancer.meta")

    private val ortEnv: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }

    private var enhancerSession: OrtSession? = null
    private var modelInfo: ModelInfo? = null

    private var currentBackend: ExecutionBackend = ExecutionBackend.CPU
    private var activeBackendLabel: String = "CPU"
    private var currentThreads: Int = 2

    /**
     * Loads previously cached standalone `enhancer.onnx` from internal storage.
     */
    suspend fun loadCachedModel(
        backend: ExecutionBackend = ExecutionBackend.CPU,
        cpuThreads: Int = 2
    ): ModelRegistryState = withContext(Dispatchers.IO) {
        currentBackend = backend
        currentThreads = cpuThreads.coerceIn(1, 4)

        closeSession()
        modelInfo = null

        val targetFile = cachedModelFile
        if (!targetFile.exists() || targetFile.length() <= 0L) {
            return@withContext buildState()
        }

        return@withContext try {
            val session = createSession(targetFile, backend, currentThreads)
            enhancerSession = session
            val displayName = readSavedDisplayName() ?: targetFile.name
            val inspected = inspectSession(displayName, targetFile, session)
            modelInfo = inspected
            buildState()
        } catch (e: Exception) {
            val diag = "${e::class.java.simpleName}: ${e.localizedMessage ?: e.message ?: "Unknown error"}"
            buildState(
                statusMessage = "ক্যাশড মডেল লোড ব্যর্থ হয়েছে",
                lastErrorDebug = diag
            )
        }
    }

    /**
     * Copies a single standalone `.onnx` file selected by the user into app storage
     * and validates it immediately by opening an `OrtSession` and inspecting tensor metadata.
     */
    suspend fun importModelUri(uri: Uri): Result<ModelRegistryState> = withContext(Dispatchers.IO) {
        runCatching {
            val displayName = queryDisplayName(uri)
            if (!displayName.endsWith(".onnx", ignoreCase = true)) {
                throw LavaSRDiagnosticException(
                    userMessageBn = "দয়া করে একটি বৈধ একক .onnx ফাইল (যেমন enhancer.onnx) নির্বাচন করুন।",
                    debugDetails = "Selected file: $displayName (expected *.onnx)"
                )
            }

            closeSession()
            modelInfo = null

            // Clean any obsolete split-model cache files left over from older versions
            modelDir.listFiles()?.forEach { old ->
                if (old.name != "enhancer.onnx" && old.name != "enhancer.meta") {
                    old.delete()
                }
            }

            val tmpFile = File(modelDir, "enhancer_tmp.onnx")
            copyUriToFile(uri, tmpFile)

            val session = try {
                createSession(tmpFile, currentBackend, currentThreads)
            } catch (e: Exception) {
                tmpFile.delete()
                val debug = buildString {
                    appendLine("File: $displayName")
                    appendLine("Size: ${tmpFile.length()} bytes")
                    append("Error: ${e::class.java.simpleName}: ${e.localizedMessage ?: e.message ?: "Unknown error"}")
                }
                throw LavaSRDiagnosticException(
                    userMessageBn = "ONNX মডেল লোড করা যায়নি ($displayName)। এটি বৈধ standalone enhancer.onnx কি না যাচাই করুন।",
                    debugDetails = debug,
                    cause = e
                )
            }

            if (cachedModelFile.exists()) cachedModelFile.delete()
            if (!tmpFile.renameTo(cachedModelFile)) {
                tmpFile.copyTo(cachedModelFile, overwrite = true)
                tmpFile.delete()
            }

            enhancerSession = session
            saveDisplayName(displayName)
            val inspected = inspectSession(displayName, cachedModelFile, session)
            modelInfo = inspected

            buildState(statusMessage = "$displayName সফলভাবে লোড ও ক্যাশ হয়েছে")
        }
    }

    suspend fun removeModel(): ModelRegistryState = withContext(Dispatchers.IO) {
        closeSession()
        modelInfo = null
        if (cachedModelFile.exists()) cachedModelFile.delete()
        if (metaFile.exists()) metaFile.delete()
        buildState(statusMessage = "enhancer.onnx মডেল সরানো হয়েছে")
    }

    suspend fun updateBackendSettings(
        backend: ExecutionBackend,
        cpuThreads: Int
    ): ModelRegistryState = withContext(Dispatchers.IO) {
        val clampedThreads = cpuThreads.coerceIn(1, 4)
        if (backend == currentBackend && clampedThreads == currentThreads) {
            return@withContext buildState()
        }
        loadCachedModel(backend, clampedThreads)
    }

    /**
     * Runs overlapping chunked inference through standalone `enhancer.onnx` on Dispatchers.Default,
     * reconstructing clean 48 kHz mono 16-bit PCM WAV output via ISTFT + 12 kHz frequency merge.
     */
    suspend fun processAudio(
        inputInfo: AudioInputInfo,
        config: ProcessingConfig,
        onProgress: (ProcessingProgress) -> Unit
    ): Result<EnhancedOutputInfo> = withContext(Dispatchers.Default) {
        runCatching {
            val session = enhancerSession ?: throw LavaSRDiagnosticException(
                userMessageBn = "কোনো enhancer.onnx মডেল লোড করা হয়নি। উপরের 'মডেল' বাটন থেকে .onnx ফাইল ইমপোর্ট করুন।",
                debugDetails = "OrtSession is null"
            )
            val info = modelInfo ?: inspectSession("enhancer.onnx", cachedModelFile, session)
                .also { modelInfo = it }

            val wavHeader = WavUtils.parseWavHeader(inputInfo.decodedWavFile)
                ?: throw LavaSRDiagnosticException(
                    userMessageBn = "ইনপুট অডিও WAV হেডার পড়া যায়নি।",
                    debugDetails = "Invalid WAV file: ${inputInfo.decodedWavFile.absolutePath}"
                )

            val srcRate = wavHeader.sampleRate
            val totalSrcFrames = wavHeader.totalFrames
            if (totalSrcFrames <= 0L) {
                throw LavaSRDiagnosticException(
                    userMessageBn = "অডিও ফাইল খালি।",
                    debugDetails = "totalSrcFrames = 0"
                )
            }

            val modelInputRate = info.detectedInputRateHz // Default 24_000 Hz for velvet-voice-small-onnx enhancer.onnx
            val startTimeNs = SystemClock.elapsedRealtimeNanos()
            val outName = "LavaSR_${inputInfo.displayName.substringBeforeLast('.')}_48kHz.wav"
                .replace(Regex("[^a-zA-Z0-9._\\-\\u0980-\\u09FF]"), "_")
            val outWavFile = File(outputDir, "enhanced_output.wav")
            if (outWavFile.exists()) outWavFile.delete()

            val chunkSec = if (config.chunkModeEnabled) config.chunkSeconds.coerceIn(2, 12) else 15
            val overlapSec = if (config.chunkModeEnabled) (config.overlapMs / 1000f).coerceIn(0.1f, 0.5f) else 0.12f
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
            var lastPipelineMode = "LavaSR v2 Standalone (enhancer.onnx • 12 kHz merge)"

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
                            stageLabelBn = if (config.denoiseEnabled) {
                                "চাঙ্ক ${chunkIndex + 1}/$totalChunks • ডিনয়েজ ও 12 kHz মার্জ"
                            } else {
                                "চাঙ্ক ${chunkIndex + 1}/$totalChunks • enhancer.onnx ৪৮ kHz"
                            },
                            progressFraction = chunkIndex.toFloat() / totalChunks.toFloat(),
                            currentChunk = chunkIndex + 1,
                            totalChunks = totalChunks,
                            elapsedMs = elapsedNowMs
                        )
                    )

                    // 1. Stream slice directly from disk
                    var monoChunk = WavUtils.readMonoPcm16Slice(
                        inputInfo.decodedWavFile,
                        wavHeader,
                        startFrame,
                        readCount
                    )

                    // 2. Resample to model expected sample rate (24 kHz for enhancer.onnx)
                    var modelInputPcm = AudioResampler.resample(monoChunk, srcRate, modelInputRate)

                    // 3. Optional lightweight spectral denoise before neural enhancement
                    if (config.denoiseEnabled) {
                        modelInputPcm = DspFrontend.lightSpectralDenoise(modelInputPcm, modelInputRate)
                    }

                    // 4. Run standalone enhancer.onnx + ISTFT + 12 kHz merge
                    val (enhanced48k, detectedRunMode) = try {
                        runStandaloneEnhancerChunk(
                            session = session,
                            modelInfo = info,
                            inputPcm = modelInputPcm,
                            modelInputRate = modelInputRate,
                            crossoverHz = config.crossoverHz
                        )
                    } catch (e: LavaSRDiagnosticException) {
                        throw e
                    } catch (e: Throwable) {
                        val debug = buildString {
                            appendLine("Exception: ${e::class.java.simpleName}: ${e.localizedMessage ?: e.message ?: "Unknown"}")
                            appendLine("Chunk: ${chunkIndex + 1}/$totalChunks | srcRate=$srcRate Hz | modelInputRate=$modelInputRate Hz | inputSamples=${modelInputPcm.size}")
                            append(info.debugSchemaSummary())
                        }
                        throw LavaSRDiagnosticException(
                            userMessageBn = "enhancer.onnx ইনফারেন্স ব্যর্থ হয়েছে (চাঙ্ক ${chunkIndex + 1}/$totalChunks)। নিচের টেনসর তথ্য দেখুন।",
                            debugDetails = debug,
                            cause = e
                        )
                    }
                    lastPipelineMode = detectedRunMode

                    // 5. Raised-cosine overlap-add crossfade between chunks
                    if (pendingTail48k != null && overlapOutFrames > 0) {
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
                        } else null
                    } else {
                        val keepTail = if (!isLastChunk) minOf(overlapOutFrames, enhanced48k.size) else 0
                        val bodyEnd = (enhanced48k.size - keepTail).coerceAtLeast(0)
                        if (bodyEnd > 0) {
                            writer.writeFloatSamples(enhanced48k, 0, bodyEnd)
                        }
                        pendingTail48k = if (keepTail > 0) {
                            enhanced48k.copyOfRange(bodyEnd, enhanced48k.size)
                        } else null
                    }

                    chunkIndex++
                    if (isLastChunk) break
                    startFrame += hopSrcFrames
                }

                pendingTail48k?.let { tail ->
                    if (tail.isNotEmpty()) writer.writeFloatSamples(tail)
                }
            }

            val totalElapsedMs = maxOf(1L, (SystemClock.elapsedRealtimeNanos() - startTimeNs) / 1_000_000L)
            val outHeader = WavUtils.parseWavHeader(outWavFile)
                ?: throw LavaSRDiagnosticException(
                    userMessageBn = "আউটপুট WAV ফাইল তৈরি করা যায়নি।",
                    debugDetails = "Output file missing or empty: ${outWavFile.absolutePath}"
                )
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
                    denoised = config.denoiseEnabled,
                    backendUsed = activeBackendLabel,
                    pipelineMode = lastPipelineMode
                )
            )
        }
    }

    /**
     * Dynamically feeds the waveform tensor expected by `enhancer.onnx`, runs inference,
     * inspects actual output names/shapes, and performs ISTFT + 12 kHz frequency merge.
     */
    private fun runStandaloneEnhancerChunk(
        session: OrtSession,
        modelInfo: ModelInfo,
        inputPcm: FloatArray,
        modelInputRate: Int,
        crossoverHz: Float
    ): Pair<FloatArray, String> {
        val inputNames = session.inputNames.toList()
        if (inputNames.isEmpty()) {
            throw LavaSRDiagnosticException(
                userMessageBn = "মডেলে কোনো ইনপুট টেনসর পাওয়া যায়নি।",
                debugDetails = modelInfo.debugSchemaSummary()
            )
        }

        // Identify the primary waveform input tensor dynamically
        val primaryInputName = inputNames.firstOrNull { name ->
            val lower = name.lowercase()
            lower.contains("wav") || lower.contains("audio") || lower.contains("signal") || lower.contains("input") || lower.contains("pcm")
        } ?: inputNames.first()

        val primaryTensorInfo = session.inputInfo[primaryInputName]?.info as? TensorInfo
            ?: throw LavaSRDiagnosticException(
                userMessageBn = "প্রাথমিক ইনপুট টেনসরের তথ্য পড়া যায়নি।",
                debugDetails = "input=$primaryInputName\n${modelInfo.debugSchemaSummary()}"
            )

        val declaredShape = primaryTensorInfo.shape
        val fixedLastDim = declaredShape.lastOrNull()?.takeIf { it > 0L }?.toInt()
        val preparedPcm = if (fixedLastDim != null && inputPcm.size != fixedLastDim) {
            FloatArray(fixedLastDim).also { dst ->
                System.arraycopy(inputPcm, 0, dst, 0, minOf(inputPcm.size, fixedLastDim))
            }
        } else {
            inputPcm
        }

        val feedShape = when (declaredShape.size) {
            1 -> longArrayOf(preparedPcm.size.toLong())
            3 -> {
                if (declaredShape[1] == 1L || declaredShape[1] < 0L) {
                    longArrayOf(1L, 1L, preparedPcm.size.toLong())
                } else {
                    longArrayOf(1L, preparedPcm.size.toLong(), 1L)
                }
            }
            else -> longArrayOf(1L, preparedPcm.size.toLong())
        }

        val tensorsToClose = mutableListOf<OnnxTensor>()
        val feedMap = linkedMapOf<String, OnnxTensor>()

        try {
            val wavTensor = OnnxTensor.createTensor(ortEnv, FloatBuffer.wrap(preparedPcm), feedShape)
            tensorsToClose.add(wavTensor)
            feedMap[primaryInputName] = wavTensor

            // Handle optional auxiliary inputs gracefully if a variant exposes sample_rate / length
            for (name in inputNames) {
                if (name == primaryInputName) continue
                val auxInfo = session.inputInfo[name]?.info as? TensorInfo ?: continue
                val lower = name.lowercase()
                val scalarVal = when {
                    lower.contains("sr") || lower.contains("rate") -> modelInputRate.toLong()
                    lower.contains("len") || lower.contains("size") -> preparedPcm.size.toLong()
                    else -> continue
                }
                val auxTensor = when (auxInfo.type) {
                    OnnxJavaType.INT64 -> OnnxTensor.createTensor(
                        ortEnv,
                        LongBuffer.wrap(longArrayOf(scalarVal)),
                        if (auxInfo.shape.isEmpty()) longArrayOf() else longArrayOf(1L)
                    )
                    OnnxJavaType.FLOAT -> OnnxTensor.createTensor(
                        ortEnv,
                        FloatBuffer.wrap(floatArrayOf(scalarVal.toFloat())),
                        if (auxInfo.shape.isEmpty()) longArrayOf() else longArrayOf(1L)
                    )
                    else -> continue
                }
                tensorsToClose.add(auxTensor)
                feedMap[name] = auxTensor
            }

            session.run(feedMap).use { results ->
                val observedOutputs = mutableListOf<CapturedOutput>()
                for ((outName, outValue) in results) {
                    val tensor = outValue as? OnnxTensor
                    val shape = tensor?.info?.shape ?: longArrayOf()
                    val data = extractFloatArray(outValue)
                    observedOutputs.add(CapturedOutput(outName, shape, data))
                }

                if (observedOutputs.isEmpty()) {
                    throw LavaSRDiagnosticException(
                        userMessageBn = "enhancer.onnx কোনো আউটপুট ফেরত দেয়নি।",
                        debugDetails = modelInfo.debugSchemaSummary()
                    )
                }

                // Expected reference length at 48 kHz
                val expected48kLen = ((inputPcm.size.toLong() * DspFrontend.VOCOS_SR) / modelInputRate)
                    .toInt()
                    .coerceAtLeast(1)

                val reconstructed = reconstructFromOutputs(
                    outputs = observedOutputs,
                    fallbackLowBandInput = inputPcm,
                    modelInputRate = modelInputRate,
                    expected48kLen = expected48kLen,
                    crossoverHz = crossoverHz,
                    modelInfo = modelInfo
                )

                val trimmed = if (fixedLastDim != null && reconstructed.first.size > expected48kLen) {
                    reconstructed.first.copyOfRange(0, expected48kLen)
                } else {
                    reconstructed.first
                }
                return trimmed to reconstructed.second
            }
        } finally {
            tensorsToClose.forEach { runCatching { it.close() } }
        }
    }

    private data class CapturedOutput(
        val name: String,
        val shape: LongArray,
        val data: FloatArray
    ) {
        fun describe(): String = "$name ${shape.joinToString("[", "]", transform = Long::toString)} (len=${data.size})"
    }

    private fun reconstructFromOutputs(
        outputs: List<CapturedOutput>,
        fallbackLowBandInput: FloatArray,
        modelInputRate: Int,
        expected48kLen: Int,
        crossoverHz: Float,
        modelInfo: ModelInfo
    ): Pair<FloatArray, String> {
        // Case 1: Single waveform output fallback
        if (outputs.size == 1) {
            val single = outputs.first()
            val outWav = if (single.data.size != expected48kLen && single.data.isNotEmpty()) {
                AudioResampler.resample(single.data, single.data.size, expected48kLen)
            } else single.data
            for (i in outWav.indices) outWav[i] = DspFrontend.softLimit(outWav[i])
            return outWav to "ONNX Single Waveform → 48 kHz"
        }

        // Identify resampled 48 kHz waveform vs spectrogram (mag & phase) outputs dynamically
        var resampledOut: CapturedOutput? = null
        val specCandidates = mutableListOf<CapturedOutput>()

        for (out in outputs) {
            val lower = out.name.lowercase()
            val isNamedWave = lower.contains("resamp") || lower.contains("wav") ||
                lower.contains("audio") || lower.contains("signal") || lower.contains("low")
            val isNamedSpec = lower.contains("mag") || lower.contains("phase") ||
                lower.contains("angle") || lower.contains("spec") || lower.contains("amp")

            val effectiveRank = out.shape.count { it > 1L }
            val hasSpecAxis = out.shape.any { isLikelyStftBins(it) }

            when {
                isNamedWave && !isNamedSpec -> {
                    if (resampledOut == null) resampledOut = out else specCandidates.add(out)
                }
                isNamedSpec -> specCandidates.add(out)
                effectiveRank <= 1 && !hasSpecAxis -> {
                    if (resampledOut == null) resampledOut = out else specCandidates.add(out)
                }
                else -> specCandidates.add(out)
            }
        }

        // If we got 3+ outputs and still haven't picked resampledOut, pick the one whose size is closest to 48 kHz chunk length
        if (resampledOut == null && specCandidates.size >= 3) {
            val closestWave = specCandidates.minByOrNull { abs(it.data.size - expected48kLen) }
            if (closestWave != null && closestWave.data.size in (expected48kLen / 4)..(expected48kLen * 2)) {
                resampledOut = closestWave
                specCandidates.remove(closestWave)
            }
        }

        val resampled48k = resampledOut?.data?.takeIf { it.isNotEmpty() } ?: run {
            AudioResampler.resample(fallbackLowBandInput, modelInputRate, DspFrontend.VOCOS_SR)
        }

        // Ensure we have a matching pair of (mag, phase) spectrogram tensors
        if (specCandidates.size < 2) {
            val debug = buildString {
                appendLine("Expected (resampled, magnitude, phase) outputs, got:")
                outputs.forEach { appendLine("  • ${it.describe()}") }
                append(modelInfo.debugSchemaSummary())
            }
            throw LavaSRDiagnosticException(
                userMessageBn = "মডেল থেকে magnitude এবং phase টেনসর শনাক্ত করা যায়নি।",
                debugDetails = debug
            )
        }

        // Match magnitude vs phase by tensor name first, then by value distribution (magnitude >= 0)
        val first = specCandidates[0]
        val second = specCandidates[1]
        val (magOut, phaseOut) = classifyMagAndPhase(first, second)

        val (mag2d, nFft, frames) = unpackSpectrogram(magOut, modelInfo, outputs)
        val (phase2d, pNFft, pFrames) = unpackSpectrogram(phaseOut, modelInfo, outputs)

        if (nFft != pNFft || frames <= 0 || pFrames <= 0) {
            val debug = buildString {
                appendLine("Magnitude/Phase shape mismatch:")
                appendLine("  • mag: ${magOut.describe()} -> nFft=$nFft, frames=$frames")
                appendLine("  • phase: ${phaseOut.describe()} -> nFft=$pNFft, frames=$pFrames")
                append(modelInfo.debugSchemaSummary())
            }
            throw LavaSRDiagnosticException(
                userMessageBn = "Magnitude এবং Phase স্পেকট্রোগ্রামের আকার মেলেনি।",
                debugDetails = debug
            )
        }

        // Infer hop length accurately from resampled 48 kHz waveform length & STFT frame count
        val hop = inferHopLength(resampled48k.size, frames, nFft)

        // Perform exact 12 kHz spectral merge (low-band from resampled 48 kHz, high-band from predicted mag/phase) + ISTFT
        val merged48k = DspFrontend.merge12kHzAndIstft(
            resampled48k = resampled48k,
            predMag = mag2d,
            predPhase = phase2d,
            nFft = nFft,
            hop = hop,
            crossoverHz = crossoverHz
        )

        val modeLabel = "LavaSR v2 (n_fft=$nFft, hop=$hop, ${(crossoverHz / 1000f).roundToInt()} kHz merge)"
        return merged48k to modeLabel
    }

    private fun classifyMagAndPhase(
        a: CapturedOutput,
        b: CapturedOutput
    ): Pair<CapturedOutput, CapturedOutput> {
        val aName = a.name.lowercase()
        val bName = b.name.lowercase()
        if (aName.contains("mag") || aName.contains("amp") || bName.contains("phase") || bName.contains("angle")) {
            return a to b
        }
        if (bName.contains("mag") || bName.contains("amp") || aName.contains("phase") || aName.contains("angle")) {
            return b to a
        }

        // Heuristic fallback: magnitude tensors are non-negative, phase tensors contain negative radians [-π, π]
        val sampleCount = minOf(256, a.data.size, b.data.size)
        var aNeg = 0
        var bNeg = 0
        for (i in 0 until sampleCount) {
            if (a.data[i] < -1e-4f) aNeg++
            if (b.data[i] < -1e-4f) bNeg++
        }
        return if (aNeg <= bNeg) a to b else b to a
    }

    private data class UnpackedSpec(
        val binsByFrame: Array<FloatArray>,
        val nFft: Int,
        val frames: Int
    )

    /**
     * Unpacks a 2D `[nBins, frames]` / `[frames, nBins]` or 3D `[1, nBins, frames]` / `[1, frames, nBins]`
     * spectrogram tensor into `[frames][nBins]` row-major layout cleanly.
     */
    private fun unpackSpectrogram(
        output: CapturedOutput,
        modelInfo: ModelInfo,
        allOutputs: List<CapturedOutput>
    ): UnpackedSpec {
        val nonBatchDims = output.shape.filter { it > 0L }.let { dims ->
            if (dims.size >= 3 && dims.first() == 1L) dims.drop(1) else dims
        }

        if (nonBatchDims.size != 2) {
            val debug = buildString {
                appendLine("Cannot unpack spectrogram tensor: ${output.describe()}")
                allOutputs.forEach { appendLine("  • ${it.describe()}") }
                append(modelInfo.debugSchemaSummary())
            }
            throw LavaSRDiagnosticException(
                userMessageBn = "স্পেকট্রোগ্রাম টেনসরের ডাইমেনশন সমর্থিত নয় (${output.name})।",
                debugDetails = debug
            )
        }

        val d0 = nonBatchDims[0].toInt()
        val d1 = nonBatchDims[1].toInt()
        val d0IsBins = isLikelyStftBins(d0.toLong())
        val d1IsBins = isLikelyStftBins(d1.toLong())

        val freqFirst = when {
            d0IsBins && !d1IsBins -> true
            d1IsBins && !d0IsBins -> false
            else -> d0 <= d1 // Default Vocos layout: [1, nBins, frames]
        }

        val nBins = if (freqFirst) d0 else d1
        val frames = if (freqFirst) d1 else d0
        val nFft = (nBins - 1) * 2

        if (nFft < 128 || (nFft and (nFft - 1)) != 0 || output.data.size < nBins * frames) {
            val debug = buildString {
                appendLine("Unsupported STFT bin count: nBins=$nBins (inferred nFft=$nFft), frames=$frames, dataLen=${output.data.size}")
                appendLine("Output: ${output.describe()}")
                append(modelInfo.debugSchemaSummary())
            }
            throw LavaSRDiagnosticException(
                userMessageBn = "অনাকাঙ্ক্ষিত STFT ফ্রিকোয়েন্সি বিন সংখ্যা ($nBins) পাওয়া গেছে।",
                debugDetails = debug
            )
        }

        val result = Array(frames) { FloatArray(nBins) }
        if (freqFirst) {
            for (k in 0 until nBins) {
                val rowBase = k * frames
                for (t in 0 until frames) {
                    result[t][k] = output.data[rowBase + t]
                }
            }
        } else {
            for (t in 0 until frames) {
                val rowBase = t * nBins
                System.arraycopy(output.data, rowBase, result[t], 0, nBins)
            }
        }
        return UnpackedSpec(result, nFft, frames)
    }

    private fun isLikelyStftBins(dim: Long): Boolean {
        return dim == 257L || dim == 513L || dim == 1025L || dim == 2049L
    }

    private fun inferHopLength(resampledLen: Int, frames: Int, nFft: Int): Int {
        if (frames <= 1) return (nFft / 4).coerceAtLeast(64)
        val rawHop = resampledLen.toDouble() / (frames - 1).toDouble()
        val candidates = listOf(nFft / 8, nFft / 4, nFft / 2, 128, 256, 320, 480, 512, 640, 1024)
            .filter { it in 64..nFft }
            .distinct()
        return candidates.minByOrNull { abs(it - rawHop) } ?: (nFft / 4).coerceAtLeast(64)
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
            setCPUArenaAllocator(false)
        }

        if (backend == ExecutionBackend.NNAPI) {
            try {
                opts.addNnapi()
                val session = ortEnv.createSession(modelFile.absolutePath, opts)
                activeBackendLabel = "NNAPI"
                return session
            } catch (_: Throwable) {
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
        displayName: String,
        onnxFile: File,
        session: OrtSession
    ): ModelInfo {
        val inputs = session.inputNames.map { name ->
            val node = session.inputInfo[name]
            val ti = node?.info as? TensorInfo
            TensorDescriptor(
                name = name,
                shape = ti?.shape ?: longArrayOf(),
                elementType = ti?.type?.name ?: "UNKNOWN"
            )
        }
        val outputs = session.outputNames.map { name ->
            val node = session.outputInfo[name]
            val ti = node?.info as? TensorInfo
            TensorDescriptor(
                name = name,
                shape = ti?.shape ?: longArrayOf(),
                elementType = ti?.type?.name ?: "UNKNOWN"
            )
        }

        // Infer expected sample rate from input tensor name hints if present; default 24 kHz for velvet-voice-small-onnx enhancer.onnx
        val primaryInName = inputs.firstOrNull()?.name?.lowercase().orEmpty()
        val inferredRate = when {
            primaryInName.contains("16k") -> 16_000
            primaryInName.contains("48k") -> 48_000
            primaryInName.contains("24k") -> 24_000
            else -> 24_000
        }

        val modeLabel = when {
            outputs.size >= 3 -> "LavaSR v2 Vocos (resampled + mag + phase → 12 kHz merge)"
            outputs.size == 2 -> "LavaSR v2 Spectrogram (mag + phase → 12 kHz merge)"
            else -> "Standalone Waveform Enhancer"
        }

        return ModelInfo(
            fileName = displayName,
            sizeBytes = onnxFile.length(),
            inputs = inputs,
            outputs = outputs,
            detectedInputRateHz = inferredRate,
            detectedModeLabel = modeLabel
        )
    }

    fun closeSession() {
        runCatching { enhancerSession?.close() }
        enhancerSession = null
    }

    private fun saveDisplayName(displayName: String) {
        metaFile.writeText(displayName)
    }

    private fun readSavedDisplayName(): String? {
        if (!metaFile.exists()) return null
        return metaFile.readText().trim().takeIf { it.isNotEmpty() }
    }

    private fun copyUriToFile(uri: Uri, target: File) {
        target.parentFile?.mkdirs()
        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, bufferSize = 64 * 1024)
            }
        } ?: error("ফাইল কপি করা যায়নি")
    }

    private fun queryDisplayName(uri: Uri): String {
        var name = "enhancer.onnx"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && !cursor.isNull(idx)) name = cursor.getString(idx)
            }
        }
        return name
    }

    private fun buildState(
        statusMessage: String? = null,
        lastErrorDebug: String? = null
    ): ModelRegistryState = ModelRegistryState(
        model = modelInfo,
        backend = currentBackend,
        activeBackendLabel = activeBackendLabel,
        cpuThreads = currentThreads,
        statusMessage = statusMessage,
        lastErrorDebug = lastErrorDebug
    )
}
