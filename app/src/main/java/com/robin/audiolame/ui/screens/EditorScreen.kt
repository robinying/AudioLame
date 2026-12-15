package com.robin.audiolame.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.robin.audiolame.engine.model.AudioClip
import com.robin.audiolame.ui.StudioUiState
import com.robin.audiolame.ui.components.WaveformEditor
import com.robin.audiolame.ui.components.formatTimeMs
import java.util.Locale
import kotlin.math.abs

@Composable
fun EditorScreen(
    uiState: StudioUiState,
    onAddClips: () -> Unit,
    onPickBackgroundMix: () -> Unit,
    onClearBackgroundMix: () -> Unit,
    onMixVolumeChange: (Float) -> Unit,
    onSelectClip: (String) -> Unit,
    onTrimChange: (String, Long, Long) -> Unit,
    onEffectsChange: (String, Float, Long, Long) -> Unit,
    onMoveClip: (String, Int) -> Unit,
    onRemoveClip: (String) -> Unit,
    onTogglePreview: (AudioClip) -> Unit,
    onOpenExport: () -> Unit,
) {
    val selectedItem = uiState.clips.firstOrNull { it.clip.id == uiState.selectedClipId }
        ?: uiState.clips.firstOrNull()
    var effectsExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onAddClips,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("添加片段", maxLines = 1)
                }
                Button(
                    onClick = onOpenExport,
                    enabled = uiState.clips.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("导出 MP3", maxLines = 1)
                }
            }
        }

        if (selectedItem == null) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("工作区为空", style = MaterialTheme.typography.titleMedium)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "点击上方“添加片段”导入音频，或在首页生成演示音轨",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            val clip = selectedItem.clip
            val isPreviewing = uiState.isPlaying && uiState.playingId == clip.id
            val hasEffects = abs(clip.gainDb) > 0.05f || clip.fadeInMs > 0L || clip.fadeOutMs > 0L

            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = clip.displayName,
                                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "${clip.sampleRate / 1000.0} kHz · ${if (clip.channelCount == 1) "单声道" else "立体声"} · 总长 ${formatTimeMs(clip.durationMs)}",
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            FilledTonalButton(
                                onClick = { onTogglePreview(clip) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            ) {
                                Icon(
                                    imageVector = if (isPreviewing) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (isPreviewing) "停止" else "试听", maxLines = 1)
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        if (selectedItem.loadingWaveform) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            Spacer(modifier = Modifier.height(8.dp))
                        }

                        WaveformEditor(
                            amplitudes = selectedItem.waveform,
                            durationMs = clip.durationMs,
                            startMs = clip.startMs,
                            endMs = clip.endMs,
                            playbackPositionMs = if (isPreviewing) uiState.playbackPositionMs else null,
                            onRangeChange = { start, end -> onTrimChange(clip.id, start, end) },
                        )

                        Spacer(modifier = Modifier.height(12.dp))
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                        // Collapsible PCM Effects Panel so Splice Queue stays visible!
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { effectsExpanded = !effectsExpanded }
                                .padding(top = 10.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.Tune,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "PCM 音效",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = if (hasEffects) {
                                    String.format(Locale.US, "%+.1fdB · 淡入%d · 淡出%d", clip.gainDb, clip.fadeInMs, clip.fadeOutMs)
                                } else {
                                    "默认"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hasEffects) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                imageVector = if (effectsExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        AnimatedVisibility(visible = effectsExpanded) {
                            Column(modifier = Modifier.padding(top = 6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = String.format(Locale.US, "音量增益: %+.1f dB", clip.gainDb),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                    if (hasEffects) {
                                        TextButton(
                                            onClick = { onEffectsChange(clip.id, 0f, 0L, 0L) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        ) {
                                            Text("重置", style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                                Slider(
                                    value = clip.gainDb,
                                    onValueChange = { onEffectsChange(clip.id, it, clip.fadeInMs, clip.fadeOutMs) },
                                    valueRange = -12f..12f,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("淡入: ${clip.fadeInMs} ms", style = MaterialTheme.typography.labelMedium)
                                        Slider(
                                            value = clip.fadeInMs.toFloat(),
                                            onValueChange = { onEffectsChange(clip.id, clip.gainDb, it.toLong(), clip.fadeOutMs) },
                                            valueRange = 0f..3000f,
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("淡出: ${clip.fadeOutMs} ms", style = MaterialTheme.typography.labelMedium)
                                        Slider(
                                            value = clip.fadeOutMs.toFloat(),
                                            onValueChange = { onEffectsChange(clip.id, clip.gainDb, clip.fadeInMs, it.toLong()) },
                                            valueRange = 0f..3000f,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Optional Background Mix Card (when single primary clip)
            if (uiState.clips.size == 1) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("双轨混音（背景音乐）", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                if (uiState.mixBackgroundClip != null) {
                                    IconButton(onClick = onClearBackgroundMix, modifier = Modifier.size(34.dp)) {
                                        Icon(Icons.Default.Close, contentDescription = "清除背景轨")
                                    }
                                } else {
                                    FilledTonalButton(
                                        onClick = onPickBackgroundMix,
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text("选择背景轨", maxLines = 1)
                                    }
                                }
                            }
                            if (uiState.mixBackgroundClip != null) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "背景轨: ${uiState.mixBackgroundClip.displayName}（音量 ${(uiState.mixBackgroundVolume * 100).toInt()}%）",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Slider(
                                    value = uiState.mixBackgroundVolume,
                                    onValueChange = onMixVolumeChange,
                                    valueRange = 0.05f..1.2f,
                                )
                            }
                        }
                    }
                }
            }

            // Splice Queue Header
            item {
                val totalTrimmed = uiState.clips.sumOf { it.clip.trimmedDurationMs }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "拼接轨道队列 (${uiState.clips.size} 段)",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        text = "合计 ${formatTimeMs(totalTrimmed)}",
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            itemsIndexed(uiState.clips, key = { _, item -> item.clip.id }) { index, item ->
                val isSelected = item.clip.id == clip.id
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectClip(item.clip.id) },
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                        },
                    ),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.clip.displayName,
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${formatTimeMs(item.clip.startMs)} → ${formatTimeMs(item.clip.endMs)} · ${formatTimeMs(item.clip.trimmedDurationMs)}",
                                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { onMoveClip(item.clip.id, -1) },
                            enabled = index > 0,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Icons.Default.ArrowUpward, contentDescription = "上移", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { onMoveClip(item.clip.id, +1) },
                            enabled = index < uiState.clips.lastIndex,
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Icons.Default.ArrowDownward, contentDescription = "下移", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { onRemoveClip(item.clip.id) },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "移除", modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}
