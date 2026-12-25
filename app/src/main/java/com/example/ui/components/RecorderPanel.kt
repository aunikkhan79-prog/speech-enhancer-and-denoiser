package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.audio.RecorderState
import com.example.audio.RecorderStatus
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.SignalRecord
import com.example.ui.theme.SignalRecordActive

@Composable
fun RecorderPanel(
    recorderState: RecorderState,
    onRequestPermission: () -> Unit,
    onSampleRateChange: (Int) -> Unit,
    onStart: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStopAndLoad: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!recorderState.hasPermission) {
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
                            imageVector = Icons.Rounded.Mic,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.permission_audio_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = stringResource(R.string.permission_audio_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Button(
                    onClick = onRequestPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("grant_mic_permission_button")
                ) {
                    Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.grant_permission))
                }
            } else {
                // Header row with Sample Rate selector & live timer
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = recorderState.sampleRate == 16_000,
                            onClick = { onSampleRateChange(16_000) },
                            enabled = recorderState.status == RecorderStatus.IDLE,
                            label = {
                                Text(
                                    "16 kHz",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp
                                )
                            },
                            modifier = Modifier.testTag("sr_16k_chip")
                        )
                        FilterChip(
                            selected = recorderState.sampleRate == 24_000,
                            onClick = { onSampleRateChange(24_000) },
                            enabled = recorderState.status == RecorderStatus.IDLE,
                            label = {
                                Text(
                                    "24 kHz",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp
                                )
                            },
                            modifier = Modifier.testTag("sr_24k_chip")
                        )
                        FilterChip(
                            selected = recorderState.sampleRate == 48_000,
                            onClick = { onSampleRateChange(48_000) },
                            enabled = recorderState.status == RecorderStatus.IDLE,
                            label = {
                                Text(
                                    "48 kHz",
                                    fontFamily = JetBrainsMono,
                                    fontSize = 11.sp
                                )
                            },
                            modifier = Modifier.testTag("sr_48k_chip")
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (recorderState.status == RecorderStatus.RECORDING) {
                            Icon(
                                imageVector = Icons.Rounded.FiberManualRecord,
                                contentDescription = "রেকর্ড হচ্ছে",
                                tint = SignalRecordActive,
                                modifier = Modifier.size(12.dp)
                            )
                        } else if (recorderState.status == RecorderStatus.PAUSED) {
                            Icon(
                                imageVector = Icons.Rounded.FiberManualRecord,
                                contentDescription = "বিরতিতে",
                                tint = SignalRecord,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        Text(
                            text = formatDurationMs(recorderState.elapsedMs, showTenths = true),
                            fontFamily = JetBrainsMono,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                // Real-time scrolling waveform
                LiveRecordingWaveform(
                    peaks = recorderState.livePeaks,
                    isRecording = recorderState.status == RecorderStatus.RECORDING,
                    isPaused = recorderState.status == RecorderStatus.PAUSED
                )

                // Control buttons (all >= 48.dp height)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (recorderState.status) {
                        RecorderStatus.IDLE -> {
                            Button(
                                onClick = onStart,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = SignalRecordActive,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(50.dp)
                                    .testTag("start_record_button")
                            ) {
                                Icon(Icons.Rounded.Mic, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.start_record))
                            }
                        }
                        RecorderStatus.RECORDING -> {
                            FilledTonalButton(
                                onClick = onPause,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .testTag("pause_record_button")
                            ) {
                                Icon(Icons.Rounded.Pause, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.pause_record))
                            }
                            Button(
                                onClick = onStopAndLoad,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .testTag("stop_record_button")
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.stop_record))
                            }
                        }
                        RecorderStatus.PAUSED -> {
                            FilledTonalButton(
                                onClick = onResume,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .testTag("resume_record_button")
                            ) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.resume_record))
                            }
                            Button(
                                onClick = onStopAndLoad,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .testTag("stop_record_button")
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.stop_record))
                            }
                        }
                    }
                }
            }
        }
    }
}
