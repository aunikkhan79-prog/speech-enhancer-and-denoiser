package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.audio.AudioInputInfo
import com.example.audio.EnhancedOutputInfo
import com.example.audio.PlaybackState
import com.example.ui.theme.JetBrainsMono
import com.example.ui.theme.SignalEnhanced
import com.example.ui.theme.SignalEnhancedDark
import com.example.ui.theme.SignalOriginal
import java.util.Locale

@Composable
fun ComparisonPanel(
    inputAudio: AudioInputInfo,
    outputAudio: EnhancedOutputInfo,
    playback: PlaybackState,
    isExporting: Boolean,
    onToggleAb: (Boolean) -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Long) -> Unit,
    onSkip: (Long) -> Unit,
    onToggleLoop: () -> Unit,
    onExportMusic: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier
) {
    val progressFrac = if (playback.durationMs > 0L) {
        (playback.positionMs.toFloat() / playback.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, SignalEnhanced.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = SignalEnhancedDark,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "তুলনামূলক A/B প্লেয়ার",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = SignalEnhanced.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = "48 kHz WAV",
                        fontFamily = JetBrainsMono,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SignalEnhancedDark,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Instant A/B Segmented Switcher
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLowest,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AbSwitchPill(
                        label = "A • ${stringResource(R.string.original_label)}",
                        subLabel = formatSampleRateKhz(inputAudio.originalSampleRate),
                        selected = !playback.showEnhanced,
                        activeColor = MaterialTheme.colorScheme.secondary,
                        onClick = { onToggleAb(false) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ab_original_button")
                    )
                    AbSwitchPill(
                        label = "B • ${stringResource(R.string.enhanced_label)}",
                        subLabel = "LavaSR v2",
                        selected = playback.showEnhanced,
                        activeColor = SignalEnhanced,
                        onClick = { onToggleAb(true) },
                        modifier = Modifier
                            .weight(1f)
                            .testTag("ab_enhanced_button")
                    )
                }
            }

            // Before / After dual mirrored waveform
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "উপরে: মূল অডিও (${formatSampleRateKhz(inputAudio.originalSampleRate)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = SignalOriginal
                    )
                    Text(
                        text = "নিচে: উন্নত (48 kHz)",
                        style = MaterialTheme.typography.bodySmall,
                        color = SignalEnhancedDark
                    )
                }
                ComparisonWaveformView(
                    originalPeaks = inputAudio.waveformPeaks,
                    enhancedPeaks = outputAudio.waveformPeaks,
                    progressFraction = progressFrac,
                    showEnhanced = playback.showEnhanced,
                    onSeekFraction = { frac ->
                        onSeek((frac * playback.durationMs).toLong())
                    }
                )
            }

            // Scrub Slider & Timestamps
            Column {
                Slider(
                    value = progressFrac,
                    onValueChange = { frac -> onSeek((frac * playback.durationMs).toLong()) },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = formatDurationMs(playback.positionMs, showTenths = true),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = formatDurationMs(playback.durationMs, showTenths = true),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Transport controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onToggleLoop,
                    colors = IconButtonDefaults.iconButtonColors(
                        contentColor = if (playback.isLooping) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    ),
                    modifier = Modifier.testTag("loop_button")
                ) {
                    Icon(Icons.Rounded.Repeat, contentDescription = "লুপ চালু/বন্ধ")
                }

                IconButton(
                    onClick = { onSkip(-5_000L) },
                    modifier = Modifier.testTag("skip_back_button")
                ) {
                    Icon(Icons.Rounded.Replay5, contentDescription = "৫ সেকেন্ড পিছনে")
                }

                FilledIconButton(
                    onClick = onPlayPause,
                    shape = CircleShape,
                    modifier = Modifier
                        .size(56.dp)
                        .testTag("play_pause_button")
                ) {
                    Icon(
                        imageVector = if (playback.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (playback.isPlaying) "বিরতি" else "প্লে",
                        modifier = Modifier.size(30.dp)
                    )
                }

                IconButton(
                    onClick = { onSkip(5_000L) },
                    modifier = Modifier.testTag("skip_forward_button")
                ) {
                    Icon(Icons.Rounded.Forward5, contentDescription = "৫ সেকেন্ড সামনে")
                }

                Spacer(modifier = Modifier.width(48.dp))
            }

            // Processing Metrics Strip
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    MetricItem("অডিও দৈর্ঘ্য", formatDurationMs(outputAudio.metrics.outputDurationMs))
                    MetricItem("প্রসেসিং সময়", String.format(Locale.US, "%.1fs", outputAudio.metrics.elapsedMs / 1000f))
                    MetricItem("RTFx গতি", String.format(Locale.US, "%.2f×", outputAudio.metrics.rtfx))
                    MetricItem("ফাইল সাইজ", formatFileSize(outputAudio.sizeBytes))
                }
            }

            // Export / Share Action Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onExportMusic,
                    enabled = !isExporting,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("export_wav_button")
                ) {
                    if (isExporting) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Rounded.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.export_button))
                }

                FilledTonalButton(
                    onClick = onShare,
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("share_wav_button")
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.share_button))
                }
            }
        }
    }
}

@Composable
private fun AbSwitchPill(
    label: String,
    subLabel: String,
    selected: Boolean,
    activeColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) activeColor else androidx.compose.ui.graphics.Color.Transparent,
        label = "ab_bg"
    )
    val textColor = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = bgColor,
            shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = textColor,
                    maxLines = 1
                )
                Text(
                    text = subLabel,
                    fontFamily = JetBrainsMono,
                    fontSize = 10.sp,
                    color = textColor.copy(alpha = 0.85f),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun MetricItem(title: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 11.sp
        )
        Text(
            text = value,
            fontFamily = JetBrainsMono,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
