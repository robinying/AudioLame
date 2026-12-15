package com.robin.audiolame.ui

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.annotation.RequiresPermission
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.robin.audiolame.data.ExportRepository
import com.robin.audiolame.data.ExportedAudioItem
import com.robin.audiolame.engine.codec.LameStreamEncoder
import com.robin.audiolame.engine.model.AudioClip
import com.robin.audiolame.engine.model.AudioSource
import com.robin.audiolame.engine.model.ExportConfig
import com.robin.audiolame.engine.model.RecordingState
import com.robin.audiolame.engine.probe.AudioMetadataExtractor
import com.robin.audiolame.engine.recorder.Mp3AudioRecorder
import com.robin.audiolame.service.ExportJobState
import com.robin.audiolame.service.ExportRequest
import com.robin.audiolame.service.ExportTaskCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

data class EditorClipItem(
    val clip: AudioClip,
    val waveform: FloatArray = FloatArray(0),
    val loadingWaveform: Boolean = false,
)

data class StudioUiState(
    val clips: List<EditorClipItem> = emptyList(),
    val selectedClipId: String? = null,
    val mixBackgroundClip: AudioClip? = null,
    val mixBackgroundVolume: Float = 0.35f,
    val exports: List<ExportedAudioItem> = emptyList(),
    val exportConfig: ExportConfig = ExportConfig(),
    val outputFileName: String = "audiolame_export",
    val isPlaying: Boolean = false,
    val playingId: String? = null,
    val playbackPositionMs: Long? = null,
    val statusBanner: String? = null,
    val lameVersion: String = "",
)

class StudioViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val exportRepo = ExportRepository(appContext)
    private val recorder = Mp3AudioRecorder()
    private val player: ExoPlayer = ExoPlayer.Builder(appContext).build()

    private val _uiState = MutableStateFlow(
        StudioUiState(
            lameVersion = runCatching { LameStreamEncoder.lameVersion() }.getOrDefault("unknown"),
        )
    )
    val uiState: StateFlow<StudioUiState> = _uiState.asStateFlow()
    val exportJobState: StateFlow<ExportJobState> = ExportTaskCoordinator.state
    val recordingState: StateFlow<RecordingState> = recorder.state

    private var playbackPollJob: Job? = null
    private var activePreviewEndMs: Long = Long.MAX_VALUE

    init {
        refreshExports()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _uiState.update { it.copy(isPlaying = isPlaying) }
                if (!isPlaying) {
                    playbackPollJob?.cancel()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    _uiState.update { it.copy(isPlaying = false, playingId = null, playbackPositionMs = null) }
                }
            }
        })

        viewModelScope.launch {
            exportJobState.collect { state ->
                if (state is ExportJobState.Success) {
                    refreshExports()
                    _uiState.update { it.copy(statusBanner = "导出完成: ${state.item.fileName}") }
                } else if (state is ExportJobState.Failed) {
                    _uiState.update { it.copy(statusBanner = "导出失败: ${state.reason}") }
                }
            }
        }
    }

    fun refreshExports() {
        viewModelScope.launch(Dispatchers.IO) {
            val list = exportRepo.listLocalExports()
            _uiState.update { it.copy(exports = list) }
        }
    }

    fun importUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            for (uri in uris) {
                runCatching {
                    appContext.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                addAudioSource(AudioSource.ContentUri(uri))
            }
        }
    }

    fun importBackgroundMixUri(uri: Uri) {
        viewModelScope.launch {
            runCatching {
                val source = AudioSource.ContentUri(uri)
                val meta = AudioMetadataExtractor.probe(appContext, source)
                val clip = AudioClip(
                    source = source,
                    displayName = meta.displayName,
                    durationMs = meta.durationMs,
                    sampleRate = meta.sampleRate,
                    channelCount = meta.channelCount,
                )
                _uiState.update {
                    it.copy(
                        mixBackgroundClip = clip,
                        statusBanner = "已设置混音背景轨: ${meta.displayName}",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(statusBanner = "读取背景音轨失败: ${err.message}") }
            }
        }
    }

    fun clearBackgroundMix() {
        _uiState.update { it.copy(mixBackgroundClip = null) }
    }

    fun updateMixBackgroundVolume(volume: Float) {
        _uiState.update { it.copy(mixBackgroundVolume = volume.coerceIn(0.05f, 1.5f)) }
    }

    fun generateDemoClips() {
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) {
                val demoDir = File(appContext.cacheDir, "demo_audio").apply { mkdirs() }
                val f1 = File(demoDir, "demo_chord_44k_stereo.wav")
                val f2 = File(demoDir, "demo_melody_22k_mono.wav")
                writeDemoWav(f1, 44100, 2, 3.0, doubleArrayOf(261.63, 329.63, 392.00))
                writeDemoWav(f2, 22050, 1, 2.5, doubleArrayOf(523.25, 659.25))
                listOf(f1, f2)
            }
            for (file in files) {
                addAudioSource(AudioSource.FilePath(file.absolutePath))
            }
            _uiState.update { it.copy(statusBanner = "已生成 2 段异构演示音频（44.1kHz 双声道 + 22kHz 单声道）") }
        }
    }

    private suspend fun addAudioSource(source: AudioSource) {
        runCatching {
            val meta = AudioMetadataExtractor.probe(appContext, source)
            val clip = AudioClip(
                source = source,
                displayName = meta.displayName,
                durationMs = meta.durationMs,
                startMs = 0L,
                endMs = meta.durationMs,
                sampleRate = meta.sampleRate,
                channelCount = meta.channelCount,
            )
            val item = EditorClipItem(clip = clip, loadingWaveform = true)
            _uiState.update { state ->
                state.copy(
                    clips = state.clips + item,
                    selectedClipId = state.selectedClipId ?: clip.id,
                    statusBanner = "已导入 ${clip.displayName}",
                )
            }
            loadWaveformAsync(clip)
        }.onFailure { err ->
            _uiState.update { it.copy(statusBanner = "导入失败: ${err.message}") }
        }
    }

    private fun loadWaveformAsync(clip: AudioClip) {
        viewModelScope.launch {
            val amplitudes = runCatching {
                AudioMetadataExtractor.extractWaveform(appContext, clip.source, bucketCount = 72)
            }.getOrDefault(FloatArray(48) { 0.3f })

            _uiState.update { state ->
                state.copy(
                    clips = state.clips.map { item ->
                        if (item.clip.id == clip.id) {
                            item.copy(waveform = amplitudes, loadingWaveform = false)
                        } else {
                            item
                        }
                    }
                )
            }
        }
    }

    fun selectClip(clipId: String) {
        _uiState.update { it.copy(selectedClipId = clipId) }
    }

    fun updateClipTrim(clipId: String, startMs: Long, endMs: Long) {
        _uiState.update { state ->
            state.copy(
                clips = state.clips.map { item ->
                    if (item.clip.id == clipId) {
                        item.copy(clip = item.clip.copy(startMs = startMs, endMs = endMs))
                    } else {
                        item
                    }
                }
            )
        }
    }

    fun updateClipEffects(clipId: String, gainDb: Float, fadeInMs: Long, fadeOutMs: Long) {
        _uiState.update { state ->
            state.copy(
                clips = state.clips.map { item ->
                    if (item.clip.id == clipId) {
                        item.copy(
                            clip = item.clip.copy(
                                gainDb = gainDb.coerceIn(-12f, 12f),
                                fadeInMs = fadeInMs.coerceIn(0L, 5000L),
                                fadeOutMs = fadeOutMs.coerceIn(0L, 5000L),
                            )
                        )
                    } else {
                        item
                    }
                }
            )
        }
    }

    fun moveClip(clipId: String, delta: Int) {
        _uiState.update { state ->
            val list = state.clips.toMutableList()
            val idx = list.indexOfFirst { it.clip.id == clipId }
            val target = idx + delta
            if (idx >= 0 && target in list.indices) {
                val item = list.removeAt(idx)
                list.add(target, item)
            }
            state.copy(clips = list)
        }
    }

    fun removeClip(clipId: String) {
        _uiState.update { state ->
            val updated = state.clips.filterNot { it.clip.id == clipId }
            val nextSelected = if (state.selectedClipId == clipId) {
                updated.firstOrNull()?.clip?.id
            } else {
                state.selectedClipId
            }
            state.copy(clips = updated, selectedClipId = nextSelected)
        }
    }

    fun updateExportConfig(transform: (ExportConfig) -> ExportConfig) {
        _uiState.update { it.copy(exportConfig = transform(it.exportConfig)) }
    }

    fun updateOutputFileName(name: String) {
        _uiState.update { it.copy(outputFileName = name) }
    }

    fun startExport() {
        val state = _uiState.value
        if (state.clips.isEmpty()) {
            _uiState.update { it.copy(statusBanner = "请先导入至少一段音频") }
            return
        }
        val request = ExportRequest(
            clips = state.clips.map { it.clip },
            outputName = state.outputFileName,
            config = state.exportConfig,
            mixBackground = state.mixBackgroundClip,
            mixBackgroundVolume = state.mixBackgroundVolume,
        )
        ExportTaskCoordinator.startExport(appContext, request)
    }

    fun cancelExport() {
        ExportTaskCoordinator.cancelExport(appContext)
    }

    fun resetExportState() {
        ExportTaskCoordinator.resetState()
    }

    fun togglePreviewClip(clip: AudioClip) {
        if (_uiState.value.isPlaying && _uiState.value.playingId == clip.id) {
            stopPlayback()
            return
        }
        val mediaUri = when (val src = clip.source) {
            is AudioSource.FilePath -> Uri.fromFile(File(src.path))
            is AudioSource.ContentUri -> src.uri
        }
        activePreviewEndMs = clip.endMs.takeIf { it > clip.startMs } ?: Long.MAX_VALUE
        player.stop()
        player.setMediaItem(MediaItem.fromUri(mediaUri))
        player.prepare()
        player.seekTo(clip.startMs)
        player.play()
        _uiState.update { it.copy(playingId = clip.id, playbackPositionMs = clip.startMs) }
        startPlaybackPolling()
    }

    fun togglePlayExport(item: ExportedAudioItem) {
        if (_uiState.value.isPlaying && _uiState.value.playingId == item.id) {
            stopPlayback()
            return
        }
        val uri = item.contentUri ?: item.filePath?.let { Uri.fromFile(File(it)) } ?: return
        activePreviewEndMs = Long.MAX_VALUE
        player.stop()
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        player.play()
        _uiState.update { it.copy(playingId = item.id) }
        startPlaybackPolling()
    }

    fun stopPlayback() {
        playbackPollJob?.cancel()
        player.pause()
        _uiState.update { it.copy(isPlaying = false, playingId = null, playbackPositionMs = null) }
    }

    private fun startPlaybackPolling() {
        playbackPollJob?.cancel()
        playbackPollJob = viewModelScope.launch {
            while (isActive) {
                val pos = player.currentPosition
                _uiState.update { it.copy(playbackPositionMs = pos) }
                if (pos >= activePreviewEndMs) {
                    stopPlayback()
                    break
                }
                delay(60L)
            }
        }
    }

    fun deleteExport(item: ExportedAudioItem) {
        viewModelScope.launch(Dispatchers.IO) {
            if (exportRepo.deleteExport(item)) {
                refreshExports()
                _uiState.update { it.copy(statusBanner = "已删除 ${item.fileName}") }
            }
        }
    }

    fun buildShareIntent(item: ExportedAudioItem): Intent? = exportRepo.buildShareIntent(item)

    fun importExportIntoEditor(item: ExportedAudioItem) {
        viewModelScope.launch {
            val source = when {
                item.contentUri != null -> AudioSource.ContentUri(item.contentUri)
                item.filePath != null -> AudioSource.FilePath(item.filePath)
                else -> return@launch
            }
            addAudioSource(source)
        }
    }

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun startRecording() {
        stopPlayback()
        val file = exportRepo.createRecordingFile()
        recorder.start(file, _uiState.value.exportConfig.copy(channelCount = 1))
    }

    fun pauseRecording() = recorder.pause()

    fun resumeRecording() = recorder.resume()

    fun stopRecording(importToEditor: Boolean = true) {
        viewModelScope.launch {
            val recordedFile = recorder.stop()
            refreshExports()
            if (recordedFile != null) {
                if (importToEditor) {
                    addAudioSource(AudioSource.FilePath(recordedFile.absolutePath))
                }
                _uiState.update { it.copy(statusBanner = "录音已保存: ${recordedFile.name}") }
            }
        }
    }

    fun clearBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }

    override fun onCleared() {
        playbackPollJob?.cancel()
        player.release()
        super.onCleared()
    }

    private fun writeDemoWav(file: File, sampleRate: Int, channels: Int, durationSec: Double, freqs: DoubleArray) {
        val numFrames = (sampleRate * durationSec).toInt()
        val dataBytes = numFrames * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1)
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray())
            putInt(dataBytes)
        }
        FileOutputStream(file).use { out ->
            out.write(header.array())
            val buf = ByteBuffer.allocate(4096 * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            var frame = 0
            while (frame < numFrames) {
                buf.clear()
                val batch = minOf(4096, numFrames - frame)
                for (i in 0 until batch) {
                    val t = (frame + i).toDouble() / sampleRate
                    var sum = 0.0
                    for (f in freqs) {
                        sum += sin(2.0 * PI * f * t)
                    }
                    val sample = ((sum / freqs.size) * 18000.0).toInt().toShort()
                    for (c in 0 until channels) {
                        buf.putShort(sample)
                    }
                }
                out.write(buf.array(), 0, batch * channels * 2)
                frame += batch
            }
        }
    }
}
