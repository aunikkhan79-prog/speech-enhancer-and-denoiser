package com.example.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NoiseAware
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.ViewStream
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.audio.AppThemeMode
import com.example.audio.AudioInputInfo
import com.example.audio.InputTab
import com.example.audio.ModelSlot
import com.example.ui.components.ComparisonPanel
import com.example.ui.components.ModelManagerSheet
import com.example.ui.components.RecorderPanel
import com.example.ui.components.SingleAudioWaveform
import com.example.ui.components.formatDurationMs
import com.example.ui.components.formatFileSize
import com.example.ui.components.formatSampleRateKhz
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.SignalEnhancedDark
import com.example.ui.theme.SignalRecord
import com.example.viewmodel.LavaSRUiState
import com.example.viewmodel.LavaSRViewModel
import java.util.Locale

@Composable
fun LavaSRScreen(viewModel: LavaSRViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var pendingImportSlot by remember { mutableStateOf<ModelSlot?>(null) }
    var pendingSidecarSlot by remember { mutableStateOf<ModelSlot?>(null) }

    // Check existing RECORD_AUDIO permission on launch
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        viewModel.onMicPermissionChanged(granted)
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onMicPermissionChanged(granted)
    }

    // SAF picker supporting WAV, MP3, M4A, OGG, AAC
    val audioPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.loadAudioFromUri(uri)
        }
    }

    // SAF multi-document picker for .onnx + optional .onnx.data sidecar together
    val modelPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        val slot = pendingImportSlot
        pendingImportSlot = null
        if (slot != null && uris.isNotEmpty()) {
            viewModel.importModel(slot, uris)
        }
    }

    // SAF single picker to attach missing .onnx.data sidecar
    val sidecarPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val slot = pendingSidecarSlot
        pendingSidecarSlot = null
        if (slot != null && uri != null) {
            viewModel.attachModelSidecar(slot, uri)
        }
    }

    val headerGradient = Brush.verticalGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
            MaterialTheme.colorScheme.background
        )
    )

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = MaterialTheme.colorScheme.background
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(headerGradient)
                .padding(innerPadding)
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize()
            ) {
                val isWide = maxWidth >= 820.dp

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp)
                        .padding(top = 12.dp, bottom = 24.dp)
                        .navigationBarsPadding(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    val contentMaxWidth = if (isWide) 1140.dp else 620.dp

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = contentMaxWidth),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        StudioTopBar(
                            state = state,
                            onOpenModels = { viewModel.setModelSheetVisible(true) },
                            onCycleTheme = viewModel::cycleTheme
                        )

                        // Status / Error Banner
                        AnimatedVisibility(
                            visible = state.bannerMessage != null,
                            enter = fadeIn() + expandVertically(),
                            exit = fadeOut() + shrinkVertically()
                        ) {
                            state.bannerMessage?.let { msg ->
                                StatusBanner(
                                    message = msg,
                                    isError = state.isErrorBanner,
                                    onDismiss = viewModel::dismissBanner
                                )
                            }
                        }

                        if (isWide) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(18.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    LeftInputAndConfigColumn(
                                        state = state,
                                        viewModel = viewModel,
                                        onPickAudio = {
                                            audioPickerLauncher.launch(
                                                arrayOf("audio/*", "application/ogg")
                                            )
                                        },
                                        onRequestMic = {
                                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                        }
                                    )
                                }
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    RightOutputColumn(
                                        state = state,
                                        viewModel = viewModel,
                                        onShare = {
                                            viewModel.createShareIntent()?.let { intent ->
                                                context.startActivity(
                                                    Intent.createChooser(intent, "উন্নত ৪৮ kHz WAV শেয়ার করুন")
                                                )
                                            }
                                        }
                                    )
                                }
                            }
                        } else {
                            LeftInputAndConfigColumn(
                                state = state,
                                viewModel = viewModel,
                                onPickAudio = {
                                    audioPickerLauncher.launch(
                                        arrayOf("audio/*", "application/ogg")
                                    )
                                },
                                onRequestMic = {
                                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            )
                            RightOutputColumn(
                                state = state,
                                viewModel = viewModel,
                                onShare = {
                                    viewModel.createShareIntent()?.let { intent ->
                                        context.startActivity(
                                            Intent.createChooser(intent, "উন্নত ৪৮ kHz WAV শেয়ার করুন")
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (state.showModelSheet) {
        ModelManagerSheet(
            modelState = state.modelState,
            onDismiss = { viewModel.setModelSheetVisible(false) },
            onImportSlot = { slot ->
                pendingImportSlot = slot
                modelPickerLauncher.launch(arrayOf("*/*"))
            },
            onAttachSidecar = { slot ->
                pendingSidecarSlot = slot
                sidecarPickerLauncher.launch(arrayOf("*/*"))
            },
            onRemoveSlot = viewModel::removeModel,
            onChangeBackend = viewModel::updateBackend
        )
    }
}

@Composable
private fun StudioTopBar(
    state: LavaSRUiState,
    onOpenModels: () -> Unit,
    onCycleTheme: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.weight(1f)
        ) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.GraphicEq,
                    contentDescription = "LavaSR লোগো",
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(9.dp)
                )
            }
            Column {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
                Text(
                    text = stringResource(R.string.app_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            // Model status chip (minimum 48dp touch height)
            Surface(
                onClick = onOpenModels,
                shape = RoundedCornerShape(12.dp),
                color = if (state.modelState.isReady) {
                    SignalEnhancedDark.copy(alpha = 0.16f)
                } else {
                    SignalRecord.copy(alpha = 0.18f)
                },
                border = BorderStroke(
                    1.dp,
                    if (state.modelState.isReady) SignalEnhancedDark.copy(alpha = 0.5f)
                    else SignalRecord.copy(alpha = 0.55f)
                ),
                modifier = Modifier
                    .height(48.dp)
                    .testTag("model_status_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Memory,
                        contentDescription = null,
                        tint = if (state.modelState.isReady) SignalEnhancedDark else SignalRecord,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = if (state.modelState.isReady) {
                            stringResource(R.string.model_ready)
                        } else {
                            stringResource(R.string.model_not_loaded)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.modelState.isReady) SignalEnhancedDark else SignalRecord
                    )
                }
            }

            // Theme switcher
            IconButton(
                onClick = onCycleTheme,
                modifier = Modifier.testTag("theme_toggle_button")
            ) {
                Icon(
                    imageVector = when (state.themeMode) {
                        AppThemeMode.DARK -> Icons.Rounded.DarkMode
                        AppThemeMode.LIGHT -> Icons.Rounded.LightMode
                        AppThemeMode.SYSTEM -> Icons.Rounded.BrightnessAuto
                    },
                    contentDescription = "থিম পরিবর্তন (${state.themeMode.labelBn})"
                )
            }
        }
    }
}

@Composable
private fun LeftInputAndConfigColumn(
    state: LavaSRUiState,
    viewModel: LavaSRViewModel,
    onPickAudio: () -> Unit,
    onRequestMic: () -> Unit
) {
    // Segmented Input Mode Tabs
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            InputModeTabButton(
                label = stringResource(R.string.tab_pick_file),
                icon = Icons.Rounded.AudioFile,
                selected = state.activeTab == InputTab.FILE_PICKER,
                onClick = { viewModel.selectTab(InputTab.FILE_PICKER) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("tab_file_picker")
            )
            InputModeTabButton(
                label = stringResource(R.string.tab_live_record),
                icon = Icons.Rounded.Mic,
                selected = state.activeTab == InputTab.LIVE_RECORD,
                onClick = { viewModel.selectTab(InputTab.LIVE_RECORD) },
                modifier = Modifier
                    .weight(1f)
                    .testTag("tab_live_record")
            )
        }
    }

    // Active Input Panel
    if (state.activeTab == InputTab.FILE_PICKER) {
        FilePickerCard(
            inputAudio = state.inputAudio,
            isDecoding = state.isDecodingInput,
            onPickAudio = onPickAudio
        )
    } else {
        RecorderPanel(
            recorderState = state.recorderState,
            onRequestPermission = onRequestMic,
            onSampleRateChange = viewModel::setRecorderSampleRate,
            onStart = viewModel::startRecording,
            onPause = viewModel::pauseRecording,
            onResume = viewModel::resumeRecording,
            onStopAndLoad = viewModel::stopAndLoadRecording
        )
    }

    // Show loaded audio summary if recording just finished while on record tab
    if (state.activeTab == InputTab.LIVE_RECORD && state.inputAudio != null) {
        LoadedAudioSummaryStrip(state.inputAudio)
    }

    // Processing Controls (Denoise + Batch/Chunk Mode for 4 GB RAM)
    ProcessingOptionsCard(
        denoiseEnabled = state.config.denoiseEnabled,
        hasDenoiserModel = state.modelState.hasDenoiser,
        chunkModeEnabled = state.config.chunkModeEnabled,
        chunkSeconds = state.config.chunkSeconds,
        onToggleDenoise = viewModel::updateDenoise,
        onToggleChunkMode = viewModel::updateChunkMode,
        onSelectChunkSeconds = viewModel::updateChunkSeconds
    )

    // Primary Enhance / Cancel CTA
    if (state.progress.isProcessing) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = state.progress.stageLabelBn.ifBlank { "প্রসেসিং চলছে..." },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "${(state.progress.progressFraction * 100).toInt()}%",
                        fontFamily = JetBrainsMono,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                LinearProgressIndicator(
                    progress = { state.progress.progressFraction.coerceIn(0.02f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CircleShape)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "অতিবাহিত: ${String.format(Locale.US, "%.1fs", state.progress.elapsedMs / 1000f)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = viewModel::cancelEnhancement,
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("cancel_processing_button")
                    ) {
                        Icon(Icons.Rounded.StopCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.cancel_button))
                    }
                }
            }
        }
    } else {
        Button(
            onClick = viewModel::startEnhancement,
            enabled = !state.isDecodingInput,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .testTag("enhance_button"),
            shape = RoundedCornerShape(16.dp)
        ) {
            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (state.modelState.isReady) {
                    stringResource(R.string.enhance_button)
                } else {
                    "ONNX মডেল ইমপোর্ট ও শুরু করুন"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun RightOutputColumn(
    state: LavaSRUiState,
    viewModel: LavaSRViewModel,
    onShare: () -> Unit
) {
    val input = state.inputAudio
    val output = state.outputAudio

    if (input != null && output != null) {
        ComparisonPanel(
            inputAudio = input,
            outputAudio = output,
            playback = state.playbackState,
            isExporting = state.isExporting,
            onToggleAb = viewModel::toggleAbTrack,
            onPlayPause = viewModel::togglePlayPause,
            onSeek = viewModel::seekTo,
            onSkip = viewModel::skipBy,
            onToggleLoop = viewModel::toggleLoop,
            onExportMusic = { viewModel.exportEnhancedWav(saveToDownloads = false) },
            onShare = onShare
        )
    } else {
        // Clean studio empty state guiding the user without fake results
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                    modifier = Modifier.size(56.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(14.dp)
                    )
                }
                Text(
                    text = "A/B তুলনা ও ৪৮ kHz আউটপুট",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = if (!state.modelState.isReady) {
                        "প্রথমে উপরের 'মডেল নেই' বাটনে ট্যাপ করে LavaSR v2 ONNX মডেল ইমপোর্ট করুন, তারপর অডিও বেছে প্রসেস করুন।"
                    } else {
                        "অডিও নির্বাচন করে এনহ্যান্স করলে এখানে Original বনাম LavaSR v2 ৪৮ kHz WAV সিঙ্ক প্লেয়ার, ওয়েভফর্ম এবং RTFx স্পিড দেখা যাবে।"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!state.modelState.isReady) {
                    OutlinedButton(
                        onClick = { viewModel.setModelSheetVisible(true) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("empty_state_import_model_button")
                    ) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("ONNX মডেল ইমপোর্ট করুন")
                    }
                }
            }
        }
    }
}

@Composable
private fun InputModeTabButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) MaterialTheme.colorScheme.surface else androidx.compose.ui.graphics.Color.Transparent,
        tonalElevation = if (selected) 2.dp else 0.dp,
        modifier = modifier.height(48.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun FilePickerCard(
    inputAudio: AudioInputInfo?,
    isDecoding: Boolean,
    onPickAudio: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (isDecoding) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(vertical = 12.dp)
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.5.dp)
                    Text(
                        text = "অডিও ডিকোড ও ওয়েভফর্ম তৈরি হচ্ছে...",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else if (inputAudio != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = inputAudio.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${inputAudio.sourceFormat} • ${formatSampleRateKhz(inputAudio.originalSampleRate)} • ${formatDurationMs(inputAudio.durationMs)} • ${formatFileSize(inputAudio.sizeBytes)}",
                            fontFamily = JetBrainsMono,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                SingleAudioWaveform(
                    peaks = inputAudio.waveformPeaks,
                    barColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.85f)
                )
                OutlinedButton(
                    onClick = onPickAudio,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("change_audio_button")
                ) {
                    Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.change_audio_button))
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Rounded.AudioFile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.pick_audio_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = stringResource(R.string.pick_audio_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Button(
                    onClick = onPickAudio,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("pick_audio_button")
                ) {
                    Icon(Icons.Rounded.AudioFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.pick_audio_button))
                }
            }
        }
    }
}

@Composable
private fun LoadedAudioSummaryStrip(info: AudioInputInfo) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "প্রসেসিংয়ের জন্য প্রস্তুত: ${info.displayName}",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${formatSampleRateKhz(info.originalSampleRate)} • ${formatDurationMs(info.durationMs)}",
                    fontFamily = JetBrainsMono,
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun ProcessingOptionsCard(
    denoiseEnabled: Boolean,
    hasDenoiserModel: Boolean,
    chunkModeEnabled: Boolean,
    chunkSeconds: Int,
    onToggleDenoise: (Boolean) -> Unit,
    onToggleChunkMode: (Boolean) -> Unit,
    onSelectChunkSeconds: (Int) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Denoise Toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onToggleDenoise(!denoiseEnabled) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.NoiseAware,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.denoise_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = if (hasDenoiserModel) {
                            stringResource(R.string.denoise_desc)
                        } else {
                            "সক্রিয় করতে ঐচ্ছিক Denoiser ONNX মডেল ইমপোর্ট করুন"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = denoiseEnabled,
                    onCheckedChange = onToggleDenoise,
                    modifier = Modifier.testTag("denoise_switch")
                )
            }

            // Batch / Chunk Mode Toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onToggleChunkMode(!chunkModeEnabled) }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ViewStream,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.secondary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.chunk_mode_title),
                        style = MaterialTheme.typography.titleSmall
                    )
                    Text(
                        text = stringResource(R.string.chunk_mode_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = chunkModeEnabled,
                    onCheckedChange = onToggleChunkMode,
                    modifier = Modifier.testTag("chunk_mode_switch")
                )
            }

            AnimatedVisibility(visible = chunkModeEnabled) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "চাঙ্ক:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    listOf(4, 6, 8).forEach { sec ->
                        FilterChip(
                            selected = chunkSeconds == sec,
                            onClick = { onSelectChunkSeconds(sec) },
                            label = {
                                Text(
                                    "${sec}s",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 12.sp
                                )
                            }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "250ms ওভারল্যাপ",
                        fontFamily = JetBrainsMono,
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBanner(
    message: String,
    isError: Boolean,
    onDismiss: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.14f)
        else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
        border = BorderStroke(
            1.dp,
            if (isError) MaterialTheme.colorScheme.error.copy(alpha = 0.5f)
            else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDismiss) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "বার্তা বন্ধ করুন",
                    tint = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
