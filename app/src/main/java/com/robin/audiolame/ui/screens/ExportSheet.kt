package com.robin.audiolame.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.robin.audiolame.engine.model.BitrateMode
import com.robin.audiolame.engine.model.ExportConfig
import com.robin.audiolame.service.ExportJobState
import com.robin.audiolame.ui.StudioUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExportSheetContent(
    uiState: StudioUiState,
    exportJobState: ExportJobState,
    onOutputNameChange: (String) -> Unit,
    onConfigChange: ((ExportConfig) -> ExportConfig) -> Unit,
    onStartExport: () -> Unit,
    onCancelExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val config = uiState.exportConfig

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("导出 MP3 设置", style = MaterialTheme.typography.titleLarge)

        OutlinedTextField(
            value = uiState.outputFileName,
            onValueChange = onOutputNameChange,
            label = { Text("输出文件名（自动添加 .mp3）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        Text("编码模式", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BitrateMode.entries.forEach { mode ->
                FilterChip(
                    selected = config.bitrateMode == mode,
                    onClick = { onConfigChange { it.copy(bitrateMode = mode) } },
                    label = { Text(mode.name) },
                )
            }
        }

        if (config.bitrateMode == BitrateMode.VBR) {
            Text("VBR 品质档位（V0 最高 ~ V6 轻量）", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 2, 4, 6).forEach { q ->
                    FilterChip(
                        selected = config.vbrQuality == q,
                        onClick = { onConfigChange { it.copy(vbrQuality = q) } },
                        label = { Text("V$q") },
                    )
                }
            }
        } else {
            Text("码率预设 (kbps)", style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(64 to "语音 64k", 128 to "标准 128k", 192 to "高品 192k", 320 to "极品 320k").forEach { (kbps, label) ->
                    FilterChip(
                        selected = config.bitrateKbps == kbps,
                        onClick = { onConfigChange { it.copy(bitrateKbps = kbps) } },
                        label = { Text(label) },
                    )
                }
            }
        }

        Text("采样率与声道", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(22050, 44100, 48000).forEach { sr ->
                FilterChip(
                    selected = config.sampleRate == sr,
                    onClick = { onConfigChange { it.copy(sampleRate = sr) } },
                    label = { Text("${sr / 1000.0} kHz") },
                )
            }
            FilterChip(
                selected = config.channelCount == 1,
                onClick = { onConfigChange { it.copy(channelCount = 1) } },
                label = { Text("单声道") },
            )
            FilterChip(
                selected = config.channelCount == 2,
                onClick = { onConfigChange { it.copy(channelCount = 2) } },
                label = { Text("立体声") },
            )
        }

        Text("ID3v2 标签（可选）", style = MaterialTheme.typography.titleSmall)
        OutlinedTextField(
            value = config.id3.title,
            onValueChange = { v -> onConfigChange { it.copy(id3 = it.id3.copy(title = v)) } },
            label = { Text("标题 (Title)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = config.id3.artist,
                onValueChange = { v -> onConfigChange { it.copy(id3 = it.id3.copy(artist = v)) } },
                label = { Text("艺术家") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = config.id3.album,
                onValueChange = { v -> onConfigChange { it.copy(id3 = it.id3.copy(album = v)) } },
                label = { Text("专辑") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
        }

        when (exportJobState) {
            is ExportJobState.Running -> {
                Text(exportJobState.message, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(
                    progress = { exportJobState.percent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedButton(onClick = onCancelExport, modifier = Modifier.fillMaxWidth()) {
                    Text("取消导出")
                }
            }

            is ExportJobState.Success -> {
                Text(
                    text = "导出成功: ${exportJobState.item.fileName} (${exportJobState.item.fileSizeBytes / 1024} KB)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text("完成")
                }
            }

            is ExportJobState.Failed -> {
                Text(
                    text = "导出失败: ${exportJobState.reason}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Button(onClick = onStartExport, modifier = Modifier.fillMaxWidth()) {
                    Text("重试导出")
                }
            }

            else -> {
                Button(onClick = onStartExport, modifier = Modifier.fillMaxWidth()) {
                    Text("开始后台流式导出")
                }
            }
        }

        Spacer(modifier = Modifier.height(20.dp))
    }
}
