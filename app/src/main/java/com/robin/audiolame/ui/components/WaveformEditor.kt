package com.robin.audiolame.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

@Composable
fun WaveformEditor(
    amplitudes: FloatArray,
    durationMs: Long,
    startMs: Long,
    endMs: Long,
    playbackPositionMs: Long?,
    onRangeChange: (Long, Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeDuration = durationMs.coerceAtLeast(1L)
    val startFraction = (startMs.toFloat() / safeDuration).coerceIn(0f, 1f)
    val endFraction = (endMs.toFloat() / safeDuration).coerceIn(startFraction, 1f)

    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.28f)
    val selectionBg = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
    val handleEdgeColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    val centerLineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val cursorColor = MaterialTheme.colorScheme.tertiary

    Column(modifier = modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(108.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.background)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f), RoundedCornerShape(14.dp))
                .padding(horizontal = 8.dp, vertical = 10.dp),
        ) {
            Canvas(modifier = Modifier.matchParentSize()) {
                val width = size.width
                val height = size.height
                val selStartX = width * startFraction
                val selEndX = width * endFraction

                // Subtle center zero-line
                drawLine(
                    color = centerLineColor,
                    start = Offset(0f, height / 2f),
                    end = Offset(width, height / 2f),
                    strokeWidth = 1.5f,
                )

                // Highlight selected trim window
                drawRoundRect(
                    color = selectionBg,
                    topLeft = Offset(selStartX, 0f),
                    size = Size((selEndX - selStartX).coerceAtLeast(2f), height),
                    cornerRadius = CornerRadius(10f, 10f),
                )

                val bars = if (amplitudes.isNotEmpty()) amplitudes else FloatArray(56) { 0.28f }
                val barCount = bars.size
                val slotWidth = width / barCount
                val barWidth = (slotWidth * 0.58f).coerceAtLeast(2.5f)

                for (i in 0 until barCount) {
                    val fraction = (i + 0.5f) / barCount
                    val inRange = fraction in startFraction..endFraction
                    val barHeight = (bars[i].coerceIn(0.10f, 1f) * height * 0.86f)
                    val left = i * slotWidth + (slotWidth - barWidth) / 2f
                    val top = (height - barHeight) / 2f
                    drawRoundRect(
                        color = if (inRange) activeColor else inactiveColor,
                        topLeft = Offset(left, top),
                        size = Size(barWidth, barHeight),
                        cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
                    )
                }

                // Selection start/end crisp boundary markers
                drawLine(
                    color = handleEdgeColor,
                    start = Offset(selStartX, 0f),
                    end = Offset(selStartX, height),
                    strokeWidth = 3f,
                )
                drawLine(
                    color = handleEdgeColor,
                    start = Offset(selEndX, 0f),
                    end = Offset(selEndX, height),
                    strokeWidth = 3f,
                )

                // Playback cursor
                if (playbackPositionMs != null && playbackPositionMs in 0L..safeDuration) {
                    val cursorX = width * (playbackPositionMs.toFloat() / safeDuration)
                    drawLine(
                        color = cursorColor,
                        start = Offset(cursorX, 0f),
                        end = Offset(cursorX, height),
                        strokeWidth = 4f,
                    )
                    drawCircle(
                        color = cursorColor,
                        radius = 6f,
                        center = Offset(cursorX, 6f),
                    )
                }
            }
        }

        RangeSlider(
            value = startFraction..endFraction,
            onValueChange = { range ->
                val newStart = (range.start * safeDuration).toLong().coerceIn(0L, safeDuration)
                val newEnd = (range.endInclusive * safeDuration).toLong()
                    .coerceIn((newStart + 100L).coerceAtMost(safeDuration), safeDuration)
                onRangeChange(newStart, newEnd)
            },
            valueRange = 0f..1f,
            modifier = Modifier.padding(top = 2.dp),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TimePill(label = "起点", time = formatTimeMs(startMs))
            TimePill(label = "选区", time = formatTimeMs((endMs - startMs).coerceAtLeast(0L)), emphasized = true)
            TimePill(label = "终点", time = formatTimeMs(endMs))
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Compact single-line fine-tune buttons (zero wrapping)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FineTuneChip(
                text = "起 -0.1s",
                onClick = { onRangeChange((startMs - 100L).coerceAtLeast(0L), endMs) },
                modifier = Modifier.weight(1f),
            )
            FineTuneChip(
                text = "起 +0.1s",
                onClick = { onRangeChange((startMs + 100L).coerceAtMost((endMs - 100L).coerceAtLeast(0L)), endMs) },
                modifier = Modifier.weight(1f),
            )
            FineTuneChip(
                text = "终 -0.1s",
                onClick = { onRangeChange(startMs, (endMs - 100L).coerceAtLeast((startMs + 100L).coerceAtMost(safeDuration))) },
                modifier = Modifier.weight(1f),
            )
            FineTuneChip(
                text = "终 +0.1s",
                onClick = { onRangeChange(startMs, (endMs + 100L).coerceAtMost(safeDuration)) },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun TimePill(
    label: String,
    time: String,
    emphasized: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = time,
            style = MaterialTheme.typography.labelMedium.copy(
                fontFeatureSettings = "tnum",
                fontWeight = if (emphasized) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun FineTuneChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FilledTonalButton(
        onClick = onClick,
        modifier = modifier.height(34.dp),
        shape = RoundedCornerShape(10.dp),
        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            maxLines = 1,
            softWrap = false,
        )
    }
}

fun formatTimeMs(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val totalSec = safe / 1000L
    val min = totalSec / 60L
    val sec = totalSec % 60L
    val tenths = (safe % 1000L) / 100L
    return String.format(Locale.US, "%02d:%02d.%d", min, sec, tenths)
}
