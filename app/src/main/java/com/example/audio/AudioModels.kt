package com.example.audio

import java.io.File

enum class InputTab {
    FILE_PICKER,
    LIVE_RECORD
}

enum class ExecutionBackend(val labelBn: String) {
    CPU("CPU (স্থিতিশীল)"),
    NNAPI("NNAPI (অ্যাক্সিলারেটেড)")
}

enum class ModelSlot(val filePrefix: String, val titleBn: String, val subtitleBn: String) {
    ENHANCER(
        filePrefix = "enhancer",
        titleBn = "মূল Enhancer ONNX (আবশ্যক)",
        subtitleBn = "একক LavaSR v2 .onnx অথবা enhancer_backbone.onnx"
    ),
    SPEC_HEAD(
        filePrefix = "spec_head",
        titleBn = "Spec Head ONNX (ঐচ্ছিক)",
        subtitleBn = "Split মোডের জন্য enhancer_spec_head.onnx"
    ),
    DENOISER(
        filePrefix = "denoiser",
        titleBn = "Denoiser ONNX (ঐচ্ছিক)",
        subtitleBn = "UL-UNAS / denoiser_core_legacy_fixed63.onnx"
    )
}

enum class AppThemeMode(val labelBn: String) {
    SYSTEM("সিস্টেম"),
    DARK("ডার্ক"),
    LIGHT("লাইট")
}

data class TensorDescriptor(
    val name: String,
    val shape: LongArray,
    val elementType: String
) {
    fun formattedShape(): String = shape.joinToString(prefix = "[", postfix = "]") {
        if (it < 0) "dyn" else it.toString()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TensorDescriptor) return false
        return name == other.name && shape.contentEquals(other.shape) && elementType == other.elementType
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + shape.contentHashCode()
        result = 31 * result + elementType.hashCode()
        return result
    }
}

data class ModelSlotInfo(
    val slot: ModelSlot,
    val fileName: String,
    val sizeBytes: Long,
    val hasExternalData: Boolean,
    val externalDataName: String? = null,
    val inputs: List<TensorDescriptor> = emptyList(),
    val outputs: List<TensorDescriptor> = emptyList(),
    val detectedModeLabel: String = ""
)

data class ModelRegistryState(
    val enhancer: ModelSlotInfo? = null,
    val specHead: ModelSlotInfo? = null,
    val denoiser: ModelSlotInfo? = null,
    val backend: ExecutionBackend = ExecutionBackend.CPU,
    val activeBackendLabel: String = "CPU",
    val cpuThreads: Int = 2,
    val isImporting: Boolean = false,
    val statusMessage: String? = null
) {
    val isReady: Boolean get() = enhancer != null
    val hasDenoiser: Boolean get() = denoiser != null
}

data class AudioInputInfo(
    val displayName: String,
    val sourceFormat: String,
    val originalSampleRate: Int,
    val originalChannels: Int,
    val durationMs: Long,
    val sizeBytes: Long,
    val decodedWavFile: File,
    val waveformPeaks: FloatArray
) {
    val durationSeconds: Float get() = durationMs / 1000f

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AudioInputInfo) return false
        return displayName == other.displayName &&
            sourceFormat == other.sourceFormat &&
            originalSampleRate == other.originalSampleRate &&
            originalChannels == other.originalChannels &&
            durationMs == other.durationMs &&
            sizeBytes == other.sizeBytes &&
            decodedWavFile == other.decodedWavFile &&
            waveformPeaks.contentEquals(other.waveformPeaks)
    }

    override fun hashCode(): Int {
        var result = displayName.hashCode()
        result = 31 * result + sourceFormat.hashCode()
        result = 31 * result + originalSampleRate
        result = 31 * result + originalChannels
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + decodedWavFile.hashCode()
        result = 31 * result + waveformPeaks.contentHashCode()
        return result
    }
}

data class ProcessingConfig(
    val denoiseEnabled: Boolean = true,
    val chunkModeEnabled: Boolean = true,
    val chunkSeconds: Int = 6,
    val overlapMs: Int = 250,
    val spectralBlendRatio: Float = 0.85f
)

data class ProcessingProgress(
    val isProcessing: Boolean = false,
    val stageLabelBn: String = "",
    val progressFraction: Float = 0f,
    val currentChunk: Int = 0,
    val totalChunks: Int = 0,
    val elapsedMs: Long = 0L
)

data class ProcessingMetrics(
    val inputDurationMs: Long,
    val outputDurationMs: Long,
    val elapsedMs: Long,
    val inputSampleRate: Int,
    val outputSampleRate: Int = 48_000,
    val chunkCount: Int,
    val denoised: Boolean,
    val backendUsed: String,
    val pipelineMode: String
) {
    val rtfx: Float
        get() {
            if (elapsedMs <= 0L) return 0f
            return (inputDurationMs.toFloat() / elapsedMs.toFloat())
        }
}

data class EnhancedOutputInfo(
    val outputWavFile: File,
    val fileName: String,
    val sizeBytes: Long,
    val sampleRate: Int = 48_000,
    val durationMs: Long,
    val waveformPeaks: FloatArray,
    val metrics: ProcessingMetrics,
    val exportedUriString: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EnhancedOutputInfo) return false
        return outputWavFile == other.outputWavFile &&
            fileName == other.fileName &&
            sizeBytes == other.sizeBytes &&
            sampleRate == other.sampleRate &&
            durationMs == other.durationMs &&
            waveformPeaks.contentEquals(other.waveformPeaks) &&
            metrics == other.metrics &&
            exportedUriString == other.exportedUriString
    }

    override fun hashCode(): Int {
        var result = outputWavFile.hashCode()
        result = 31 * result + fileName.hashCode()
        result = 31 * result + sizeBytes.hashCode()
        result = 31 * result + sampleRate
        result = 31 * result + durationMs.hashCode()
        result = 31 * result + waveformPeaks.contentHashCode()
        result = 31 * result + metrics.hashCode()
        result = 31 * result + (exportedUriString?.hashCode() ?: 0)
        return result
    }
}

enum class RecorderStatus {
    IDLE,
    RECORDING,
    PAUSED
}

data class RecorderState(
    val status: RecorderStatus = RecorderStatus.IDLE,
    val sampleRate: Int = 16_000,
    val elapsedMs: Long = 0L,
    val livePeaks: FloatArray = FloatArray(72),
    val currentLevel: Float = 0f,
    val hasPermission: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RecorderState) return false
        return status == other.status &&
            sampleRate == other.sampleRate &&
            elapsedMs == other.elapsedMs &&
            livePeaks.contentEquals(other.livePeaks) &&
            currentLevel == other.currentLevel &&
            hasPermission == other.hasPermission
    }

    override fun hashCode(): Int {
        var result = status.hashCode()
        result = 31 * result + sampleRate
        result = 31 * result + elapsedMs.hashCode()
        result = 31 * result + livePeaks.contentHashCode()
        result = 31 * result + currentLevel.hashCode()
        result = 31 * result + hasPermission.hashCode()
        return result
    }
}

data class PlaybackState(
    val isReady: Boolean = false,
    val isPlaying: Boolean = false,
    val showEnhanced: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isLooping: Boolean = false
)
