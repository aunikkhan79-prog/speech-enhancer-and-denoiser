package com.example.viewmodel

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AppThemeMode
import com.example.audio.AudioDecoder
import com.example.audio.AudioInputInfo
import com.example.audio.EnhancedOutputInfo
import com.example.audio.ExecutionBackend
import com.example.audio.InputTab
import com.example.audio.LavaSRDiagnosticException
import com.example.audio.LavaSRProcessor
import com.example.audio.LiveAudioRecorder
import com.example.audio.ModelRegistryState
import com.example.audio.PlaybackState
import com.example.audio.ProcessingConfig
import com.example.audio.ProcessingProgress
import com.example.audio.RecorderState
import com.example.audio.RecorderStatus
import com.example.audio.SyncedAbPlayer
import com.example.audio.WavUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

data class LavaSRUiState(
    val themeMode: AppThemeMode = AppThemeMode.DARK,
    val activeTab: InputTab = InputTab.FILE_PICKER,
    val modelState: ModelRegistryState = ModelRegistryState(),
    val showModelSheet: Boolean = false,
    val inputAudio: AudioInputInfo? = null,
    val isDecodingInput: Boolean = false,
    val config: ProcessingConfig = ProcessingConfig(),
    val progress: ProcessingProgress = ProcessingProgress(),
    val outputAudio: EnhancedOutputInfo? = null,
    val recorderState: RecorderState = RecorderState(),
    val playbackState: PlaybackState = PlaybackState(),
    val isExporting: Boolean = false,
    val bannerMessage: String? = null,
    val bannerDebugDetails: String? = null,
    val isErrorBanner: Boolean = false
)

class LavaSRViewModel(application: Application) : AndroidViewModel(application) {

    private val prefs = application.getSharedPreferences("lavasr_prefs", Context.MODE_PRIVATE)
    private val decoder = AudioDecoder(application)
    private val processor = LavaSRProcessor(application)
    private val recorder = LiveAudioRecorder(application)
    private val abPlayer = SyncedAbPlayer()

    private var processingJob: Job? = null

    private val _uiState = MutableStateFlow(
        LavaSRUiState(
            themeMode = runCatching {
                AppThemeMode.valueOf(prefs.getString("theme_mode", AppThemeMode.DARK.name)!!)
            }.getOrDefault(AppThemeMode.DARK),
            config = ProcessingConfig(
                denoiseEnabled = prefs.getBoolean("denoise_enabled", false),
                chunkModeEnabled = prefs.getBoolean("chunk_mode", true),
                chunkSeconds = prefs.getInt("chunk_seconds", 6)
            )
        )
    )
    val uiState: StateFlow<LavaSRUiState> = _uiState.asStateFlow()

    init {
        val savedBackend = runCatching {
            ExecutionBackend.valueOf(prefs.getString("backend", ExecutionBackend.CPU.name)!!)
        }.getOrDefault(ExecutionBackend.CPU)
        val savedThreads = prefs.getInt("cpu_threads", 2).coerceIn(1, 4)

        viewModelScope.launch {
            val loaded = processor.loadCachedModel(savedBackend, savedThreads)
            _uiState.update { it.copy(modelState = loaded) }
        }
    }

    fun cycleTheme() {
        val next = when (_uiState.value.themeMode) {
            AppThemeMode.DARK -> AppThemeMode.LIGHT
            AppThemeMode.LIGHT -> AppThemeMode.SYSTEM
            AppThemeMode.SYSTEM -> AppThemeMode.DARK
        }
        prefs.edit().putString("theme_mode", next.name).apply()
        _uiState.update { it.copy(themeMode = next) }
    }

    fun selectTab(tab: InputTab) {
        if (_uiState.value.recorderState.status != RecorderStatus.IDLE && tab != InputTab.LIVE_RECORD) {
            stopAndLoadRecording()
        }
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun setModelSheetVisible(visible: Boolean) {
        _uiState.update { it.copy(showModelSheet = visible) }
    }

    fun dismissBanner() {
        _uiState.update {
            it.copy(bannerMessage = null, bannerDebugDetails = null, isErrorBanner = false)
        }
    }

    private fun showInfo(msg: String) {
        _uiState.update {
            it.copy(bannerMessage = msg, bannerDebugDetails = null, isErrorBanner = false)
        }
    }

    private fun showError(msg: String, debugDetails: String? = null) {
        _uiState.update {
            it.copy(bannerMessage = msg, bannerDebugDetails = debugDetails, isErrorBanner = true)
        }
    }

    fun updateDenoise(enabled: Boolean) {
        prefs.edit().putBoolean("denoise_enabled", enabled).apply()
        _uiState.update { it.copy(config = it.config.copy(denoiseEnabled = enabled)) }
    }

    fun updateChunkMode(enabled: Boolean) {
        prefs.edit().putBoolean("chunk_mode", enabled).apply()
        _uiState.update { it.copy(config = it.config.copy(chunkModeEnabled = enabled)) }
    }

    fun updateChunkSeconds(seconds: Int) {
        val clamped = seconds.coerceIn(4, 10)
        prefs.edit().putInt("chunk_seconds", clamped).apply()
        _uiState.update { it.copy(config = it.config.copy(chunkSeconds = clamped)) }
    }

    fun importModel(uri: Uri) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    modelState = it.modelState.copy(
                        isImporting = true,
                        statusMessage = null,
                        lastErrorDebug = null
                    )
                )
            }
            val result = processor.importModelUri(uri)
            result.onSuccess { newState ->
                _uiState.update { it.copy(modelState = newState.copy(isImporting = false)) }
                showInfo(newState.statusMessage ?: "enhancer.onnx সফলভাবে লোড হয়েছে")
            }.onFailure { err ->
                val diag = if (err is LavaSRDiagnosticException) err.debugDetails else err.localizedMessage
                val userMsg = if (err is LavaSRDiagnosticException) err.userMessageBn else {
                    err.localizedMessage ?: "ONNX মডেল ইমপোর্ট ব্যর্থ হয়েছে"
                }
                _uiState.update {
                    it.copy(
                        modelState = it.modelState.copy(
                            isImporting = false,
                            statusMessage = userMsg,
                            lastErrorDebug = diag
                        )
                    )
                }
                showError(userMsg, diag)
            }
        }
    }

    fun removeModel() {
        viewModelScope.launch {
            val updated = processor.removeModel()
            _uiState.update { it.copy(modelState = updated) }
        }
    }

    fun updateBackend(backend: ExecutionBackend, threads: Int) {
        prefs.edit()
            .putString("backend", backend.name)
            .putInt("cpu_threads", threads.coerceIn(1, 4))
            .apply()
        viewModelScope.launch {
            val updated = processor.updateBackendSettings(backend, threads)
            _uiState.update { it.copy(modelState = updated) }
        }
    }

    fun loadAudioFromUri(uri: Uri) {
        abPlayer.release()
        _uiState.update {
            it.copy(
                isDecodingInput = true,
                outputAudio = null,
                playbackState = PlaybackState(),
                bannerMessage = null
            )
        }
        viewModelScope.launch {
            decoder.decodeFromUri(uri)
                .onSuccess { info ->
                    _uiState.update {
                        it.copy(
                            isDecodingInput = false,
                            inputAudio = info
                        )
                    }
                    showInfo("${info.displayName} লোড হয়েছে (${info.originalSampleRate / 1000} kHz)")
                }
                .onFailure { err ->
                    _uiState.update { it.copy(isDecodingInput = false) }
                    showError(err.localizedMessage ?: "অডিও ডিকোড করা যায়নি")
                }
        }
    }

    fun onMicPermissionChanged(granted: Boolean) {
        _uiState.update { it.copy(recorderState = it.recorderState.copy(hasPermission = granted)) }
    }

    fun setRecorderSampleRate(sampleRate: Int) {
        if (_uiState.value.recorderState.status != RecorderStatus.IDLE) return
        val sr = when (sampleRate) {
            48_000 -> 48_000
            24_000 -> 24_000
            else -> 16_000
        }
        _uiState.update { it.copy(recorderState = it.recorderState.copy(sampleRate = sr)) }
    }

    fun startRecording() {
        abPlayer.pause()
        val sr = _uiState.value.recorderState.sampleRate
        val started = recorder.startRecording(
            scope = viewModelScope,
            sampleRate = sr,
            onTick = { elapsedMs, peaks, level ->
                _uiState.update { state ->
                    state.copy(
                        recorderState = state.recorderState.copy(
                            elapsedMs = elapsedMs,
                            livePeaks = peaks,
                            currentLevel = level
                        )
                    )
                }
            },
            onError = { msg ->
                _uiState.update {
                    it.copy(recorderState = it.recorderState.copy(status = RecorderStatus.IDLE))
                }
                showError(msg)
            }
        )
        if (started) {
            _uiState.update {
                it.copy(
                    recorderState = it.recorderState.copy(
                        status = RecorderStatus.RECORDING,
                        elapsedMs = 0L,
                        livePeaks = FloatArray(72)
                    ),
                    bannerMessage = null
                )
            }
        }
    }

    fun pauseRecording() {
        recorder.pauseRecording()
        _uiState.update {
            it.copy(recorderState = it.recorderState.copy(status = RecorderStatus.PAUSED))
        }
    }

    fun resumeRecording() {
        recorder.resumeRecording()
        _uiState.update {
            it.copy(recorderState = it.recorderState.copy(status = RecorderStatus.RECORDING))
        }
    }

    fun stopAndLoadRecording() {
        val wavFile: File? = recorder.stopRecording()
        _uiState.update {
            it.copy(
                recorderState = it.recorderState.copy(
                    status = RecorderStatus.IDLE,
                    currentLevel = 0f
                )
            )
        }
        if (wavFile != null) {
            abPlayer.release()
            _uiState.update {
                it.copy(isDecodingInput = true, outputAudio = null, playbackState = PlaybackState())
            }
            viewModelScope.launch {
                val sr = _uiState.value.recorderState.sampleRate
                decoder.loadFromWavFile(
                    wavFile = wavFile,
                    displayName = "Mic_${sr / 1000}kHz_Record.wav"
                ).onSuccess { info ->
                    _uiState.update { it.copy(isDecodingInput = false, inputAudio = info) }
                    showInfo("রেকর্ডিং সম্পন্ন (${info.originalSampleRate / 1000} kHz)")
                }.onFailure { err ->
                    _uiState.update { it.copy(isDecodingInput = false) }
                    showError(err.localizedMessage ?: "রেকর্ডিং পড়া যায়নি")
                }
            }
        }
    }

    fun startEnhancement() {
        val input = _uiState.value.inputAudio
        if (input == null) {
            showError("আগে একটি অডিও ফাইল নির্বাচন করুন অথবা লাইভ রেকর্ড করুন।")
            return
        }
        if (!_uiState.value.modelState.isReady) {
            _uiState.update { it.copy(showModelSheet = true) }
            showError("LavaSR v2 .onnx মডেল লোড করা নেই। দয়া করে মডেল ইমপোর্ট করুন।")
            return
        }

        abPlayer.release()
        _uiState.update {
            it.copy(
                outputAudio = null,
                playbackState = PlaybackState(),
                progress = ProcessingProgress(
                    isProcessing = true,
                    stageLabelBn = "প্রস্তুত হচ্ছে...",
                    progressFraction = 0.02f
                ),
                bannerMessage = null
            )
        }

        processingJob?.cancel()
        processingJob = viewModelScope.launch {
            val result = processor.processAudio(
                inputInfo = input,
                config = _uiState.value.config,
                onProgress = { prog ->
                    _uiState.update { it.copy(progress = prog) }
                }
            )
            result.onSuccess { enhanced ->
                _uiState.update {
                    it.copy(
                        outputAudio = enhanced,
                        progress = ProcessingProgress(isProcessing = false, progressFraction = 1f)
                    )
                }
                prepareAbPlayer(input.decodedWavFile, enhanced.outputWavFile)
                showInfo(
                    "উন্নত ৪৮ kHz WAV তৈরি সম্পন্ন (${String.format("%.2f", enhanced.metrics.rtfx)}× RTFx)"
                )
            }.onFailure { err ->
                if (err is CancellationException) {
                    _uiState.update { it.copy(progress = ProcessingProgress(isProcessing = false)) }
                    showInfo("প্রসেসিং বাতিল করা হয়েছে")
                } else {
                    val userMsg = if (err is LavaSRDiagnosticException) err.userMessageBn else {
                        err.localizedMessage ?: "ONNX প্রসেসিং ব্যর্থ হয়েছে"
                    }
                    val diag = if (err is LavaSRDiagnosticException) err.debugDetails else {
                        "${err::class.java.simpleName}: ${err.localizedMessage ?: err.message ?: "Unknown"}"
                    }
                    _uiState.update {
                        it.copy(
                            progress = ProcessingProgress(isProcessing = false),
                            modelState = it.modelState.copy(lastErrorDebug = diag)
                        )
                    }
                    showError(userMsg, diag)
                }
            }
        }
    }

    fun cancelEnhancement() {
        processingJob?.cancel()
        processingJob = null
        _uiState.update { it.copy(progress = ProcessingProgress(isProcessing = false)) }
    }

    private fun prepareAbPlayer(originalWav: File, enhancedWav: File) {
        abPlayer.prepare(
            originalWav = originalWav,
            enhancedWav = enhancedWav,
            onPrepared = { dur ->
                _uiState.update {
                    it.copy(
                        playbackState = PlaybackState(
                            isReady = true,
                            isPlaying = false,
                            showEnhanced = true,
                            positionMs = 0L,
                            durationMs = dur,
                            isLooping = it.playbackState.isLooping
                        )
                    )
                }
            },
            onError = { msg -> showError(msg) }
        )
    }

    fun togglePlayPause() {
        val current = _uiState.value.playbackState
        if (!current.isReady) return
        if (current.isPlaying) {
            abPlayer.pause()
            _uiState.update { it.copy(playbackState = it.playbackState.copy(isPlaying = false)) }
        } else {
            _uiState.update { it.copy(playbackState = it.playbackState.copy(isPlaying = true)) }
            abPlayer.play(viewModelScope) { pos, playing ->
                _uiState.update {
                    it.copy(
                        playbackState = it.playbackState.copy(
                            positionMs = pos,
                            isPlaying = playing
                        )
                    )
                }
            }
        }
    }

    fun toggleAbTrack(enhanced: Boolean) {
        abPlayer.toggleTrack(enhanced)
        _uiState.update { it.copy(playbackState = it.playbackState.copy(showEnhanced = enhanced)) }
    }

    fun seekTo(positionMs: Long) {
        abPlayer.seekTo(positionMs)
        _uiState.update {
            it.copy(
                playbackState = it.playbackState.copy(
                    positionMs = positionMs.coerceIn(0L, it.playbackState.durationMs)
                )
            )
        }
    }

    fun skipBy(deltaMs: Long) {
        val cur = _uiState.value.playbackState
        seekTo(cur.positionMs + deltaMs)
    }

    fun toggleLoop() {
        val next = !_uiState.value.playbackState.isLooping
        abPlayer.setLooping(next)
        _uiState.update { it.copy(playbackState = it.playbackState.copy(isLooping = next)) }
    }

    fun exportEnhancedWav(saveToDownloads: Boolean = false) {
        val out = _uiState.value.outputAudio ?: return
        _uiState.update { it.copy(isExporting = true) }
        viewModelScope.launch {
            WavUtils.exportToMediaStore(
                context = getApplication(),
                sourceWav = out.outputWavFile,
                displayName = out.fileName,
                saveToDownloads = saveToDownloads
            ).onSuccess { uri ->
                _uiState.update {
                    it.copy(
                        isExporting = false,
                        outputAudio = it.outputAudio?.copy(exportedUriString = uri.toString())
                    )
                }
                val dest = if (saveToDownloads) "Downloads/LavaSR" else "Music/LavaSR"
                showInfo("$dest ফোল্ডারে ৪৮ kHz WAV সেভ হয়েছে")
            }.onFailure { err ->
                _uiState.update { it.copy(isExporting = false) }
                showError(err.localizedMessage ?: "এক্সপোর্ট ব্যর্থ হয়েছে")
            }
        }
    }

    fun createShareIntent(): android.content.Intent? {
        val out = _uiState.value.outputAudio ?: return null
        return WavUtils.createShareIntent(getApplication(), out.outputWavFile, out.fileName)
    }

    override fun onCleared() {
        super.onCleared()
        processingJob?.cancel()
        recorder.release()
        abPlayer.release()
        processor.closeSession()
    }
}
