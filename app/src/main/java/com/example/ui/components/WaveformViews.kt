package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.example.ui.theme.SignalEnhanced
import com.example.ui.theme.SignalEnhancedDark
import com.example.ui.theme.SignalOriginal
import com.example.ui.theme.SignalRecord
import com.example.ui.theme.SignalRecordActive

@Composable
fun LiveRecordingWaveform(
    peaks: FloatArray,
    isRecording: Boolean,
    isPaused: Boolean,
    modifier: Modifier = Modifier
) {
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLowest
    val outlineColor = MaterialTheme.colorScheme.outlineVariant
    val activeTop = if (isPaused) SignalRecord else SignalRecordActive
    val activeBottom = if (isPaused) SignalRecord.copy(alpha = 0.55f) else MaterialTheme.colorScheme.primary
    val idleColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(104.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(surfaceColor)
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val centerY = h / 2f

            // Subtle horizontal studio reference lines
            drawLine(outlineColor, Offset(0f, centerY), Offset(w, centerY), strokeWidth = 1.dp.toPx())
            drawLine(outlineColor.copy(alpha = 0.35f), Offset(0f, h * 0.25f), Offset(w, h * 0.25f), strokeWidth = 0.5.dp.toPx())
            drawLine(outlineColor.copy(alpha = 0.35f), Offset(0f, h * 0.75f), Offset(w, h * 0.75f), strokeWidth = 0.5.dp.toPx())

            val count = peaks.size.coerceAtLeast(1)
            val step = w / count
            val barWidth = (step * 0.58f).coerceAtLeast(2f)
            val brush = Brush.verticalGradient(listOf(activeTop, activeBottom, activeTop))

            for (i in 0 until count) {
                val amp = peaks[i].coerceIn(0.03f, 1f)
                val barHeight = (amp * h * 0.88f).coerceAtLeast(4f)
                val x = i * step + (step - barWidth) / 2f
                val y = centerY - barHeight / 2f
                val color = if (isRecording || isPaused) null else idleColor

                if (color != null) {
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, y),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                    )
                } else {
                    drawRoundRect(
                        brush = brush,
                        topLeft = Offset(x, y),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                        alpha = 0.35f + 0.65f * (i.toFloat() / count)
                    )
                }
            }
        }
    }
}

@Composable
fun SingleAudioWaveform(
    peaks: FloatArray,
    barColor: Color,
    modifier: Modifier = Modifier
) {
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(54.dp)
    ) {
        val w = size.width
        val h = size.height
        val centerY = h / 2f
        drawLine(gridColor, Offset(0f, centerY), Offset(w, centerY), strokeWidth = 1.dp.toPx())

        val count = peaks.size.coerceAtLeast(1)
        val step = w / count
        val barWidth = (step * 0.6f).coerceAtLeast(2f)

        for (i in 0 until count) {
            val amp = peaks[i].coerceIn(0.06f, 1f)
            val barHeight = (amp * h * 0.86f).coerceAtLeast(3f)
            val x = i * step + (step - barWidth) / 2f
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, centerY - barHeight / 2f),
                size = Size(barWidth, barHeight),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

/**
 * Interactive dual-layer Before/After waveform view for instant A/B timestamp scrubbing.
 * Upper half renders Original envelope, lower mirrored half renders Enhanced 48 kHz envelope.
 */
@Composable
fun ComparisonWaveformView(
    originalPeaks: FloatArray,
    enhancedPeaks: FloatArray,
    progressFraction: Float,
    showEnhanced: Boolean,
    onSeekFraction: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = MaterialTheme.colorScheme.surfaceContainerLowest
    val divider = MaterialTheme.colorScheme.outlineVariant
    val origActive = SignalOriginal
    val origHighlight = MaterialTheme.colorScheme.secondary
    val enhActive = if (showEnhanced) SignalEnhancedDark else SignalEnhanced.copy(alpha = 0.45f)
    val playheadColor = MaterialTheme.colorScheme.primary

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(118.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                    onSeekFraction(frac)
                }
            }
            .padding(horizontal = 10.dp, vertical = 10.dp)
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val centerY = h / 2f
            val halfH = (h / 2f) - 4.dp.toPx()

            // Center split line separating Before (top) & After (bottom)
            drawLine(divider, Offset(0f, centerY), Offset(w, centerY), strokeWidth = 1.dp.toPx())

            val count = maxOf(originalPeaks.size, enhancedPeaks.size).coerceAtLeast(1)
            val step = w / count
            val barWidth = (step * 0.62f).coerceAtLeast(2f)
            val playheadX = (progressFraction.coerceIn(0f, 1f)) * w

            for (i in 0 until count) {
                val x = i * step + (step - barWidth) / 2f
                val isPassed = x <= playheadX

                val origAmp = originalPeaks.getOrElse(i) { 0.05f }.coerceIn(0.05f, 1f)
                val enhAmp = enhancedPeaks.getOrElse(i) { 0.05f }.coerceIn(0.05f, 1f)

                val topH = (origAmp * halfH).coerceAtLeast(3f)
                val botH = (enhAmp * halfH).coerceAtLeast(3f)

                val topColor = when {
                    !showEnhanced && isPassed -> origHighlight
                    !showEnhanced -> origHighlight.copy(alpha = 0.55f)
                    isPassed -> origActive.copy(alpha = 0.55f)
                    else -> origActive.copy(alpha = 0.28f)
                }

                val botColor = when {
                    showEnhanced && isPassed -> enhActive
                    showEnhanced -> enhActive.copy(alpha = 0.5f)
                    isPassed -> SignalEnhanced.copy(alpha = 0.35f)
                    else -> SignalEnhanced.copy(alpha = 0.2f)
                }

                // Original bar (upward)
                drawRoundRect(
                    color = topColor,
                    topLeft = Offset(x, centerY - topH - 1.dp.toPx()),
                    size = Size(barWidth, topH),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                )

                // Enhanced 48 kHz bar (downward)
                drawRoundRect(
                    color = botColor,
                    topLeft = Offset(x, centerY + 1.dp.toPx()),
                    size = Size(barWidth, botH),
                    cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
                )
            }

            // Playhead needle
            drawLine(
                color = playheadColor,
                start = Offset(playheadX, 0f),
                end = Offset(playheadX, h),
                strokeWidth = 2.5.dp.toPx()
            )
            drawCircle(
                color = playheadColor,
                radius = 4.5.dp.toPx(),
                center = Offset(playheadX, 0f)
            )
            drawCircle(
                color = playheadColor,
                radius = 4.5.dp.toPx(),
                center = Offset(playheadX, h)
            )
        }
    }
}
