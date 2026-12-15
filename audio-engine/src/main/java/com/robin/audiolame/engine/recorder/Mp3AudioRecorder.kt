package com.robin.audiolame.engine.recorder

import android.Manifest
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import com.robin.audiolame.engine.codec.LameStreamEncoder
import com.robin.audiolame.engine.model.ExportConfig
import com.robin.audiolame.engine.model.RecordingState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * Real-time AudioRecord -> streaming LAME MP3 recorder.
 * Supports start, pause, resume, stop, and live amplitude metering.
 */
public class Mp3AudioRecorder {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(RecordingState())
    public val state: StateFlow<RecordingState> = _state.asStateFlow()

    private val recordingFlag = AtomicBoolean(false)
    private val pausedFlag = AtomicBoolean(false)
    private var recordJob: Job? = null

    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    public fun start(
        outputFile: File,
        config: ExportConfig = ExportConfig(sampleRate = 44100, channelCount = 1, bitrateKbps = 128),
    ) {
        if (!recordingFlag.compareAndSet(false, true)) return
        pausedFlag.set(false)

        val sampleRate = config.sampleRate
        val channels = if (config.channelCount <= 1) 1 else 2
        val channelConfig = if (channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
        val minBufBytes = AudioRecord.getMinBufferSize(sampleRate, channelConfig, AudioFormat.ENCODING_PCM_16BIT)
            .coerceAtLeast(4096)

        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        _state.value = RecordingState(
            isRecording = true,
            isPaused = false,
            elapsedMs = 0L,
            amplitudeNormalized = 0f,
            outputPath = outputFile.absolutePath,
        )

        recordJob = scope.launch {
            var recorder: AudioRecord? = null
            try {
                recorder = AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    sampleRate,
                    channelConfig,
                    AudioFormat.ENCODING_PCM_16BIT,
                    minBufBytes * 2,
                )
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord initialization failed")
                }

                LameStreamEncoder(
                    inSampleRate = sampleRate,
                    inChannels = channels,
                    config = config.copy(sampleRate = sampleRate, channelCount = channels),
                ).use { encoder ->
                    val pcmBuffer = ShortArray(minBufBytes / 2)
                    val mp3Buffer = ByteArray(LameStreamEncoder.recommendedMp3BufferSize(pcmBuffer.size / channels))
                    var encodedFrames = 0L

                    BufferedOutputStream(FileOutputStream(outputFile), 16 * 1024).use { out ->
                        recorder.startRecording()

                        while (isActive && recordingFlag.get()) {
                            val readShorts = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                            if (readShorts <= 0) continue

                            if (pausedFlag.get()) {
                                _state.value = _state.value.copy(amplitudeNormalized = 0f, isPaused = true)
                                continue
                            }

                            val frames = readShorts / channels
                            if (frames > 0) {
                                val written = encoder.encodeInterleaved(pcmBuffer, frames, mp3Buffer)
                                if (written > 0) {
                                    out.write(mp3Buffer, 0, written)
                                }
                                encodedFrames += frames

                                var peak = 0
                                for (i in 0 until readShorts) {
                                    val v = abs(pcmBuffer[i].toInt())
                                    if (v > peak) peak = v
                                }
                                val normAmp = (peak / 32768f).coerceIn(0f, 1f)
                                val elapsedMs = encodedFrames * 1000L / sampleRate
                                _state.value = RecordingState(
                                    isRecording = true,
                                    isPaused = false,
                                    elapsedMs = elapsedMs,
                                    amplitudeNormalized = normAmp,
                                    outputPath = outputFile.absolutePath,
                                )
                            }
                        }

                        val flushed = encoder.flush(mp3Buffer)
                        if (flushed > 0) {
                            out.write(mp3Buffer, 0, flushed)
                        }
                        out.flush()
                    }
                    encoder.writeVbrTag(outputFile.absolutePath)
                }
            } catch (e: Exception) {
                _state.value = _state.value.copy(
                    isRecording = false,
                    isPaused = false,
                    amplitudeNormalized = 0f,
                    errorMessage = e.message ?: "Recording failed",
                )
            } finally {
                recordingFlag.set(false)
                pausedFlag.set(false)
                try {
                    recorder?.stop()
                } catch (_: Exception) {
                }
                try {
                    recorder?.release()
                } catch (_: Exception) {
                }
                if (_state.value.isRecording) {
                    _state.value = _state.value.copy(
                        isRecording = false,
                        isPaused = false,
                        amplitudeNormalized = 0f,
                    )
                }
            }
        }
    }

    public fun pause() {
        if (recordingFlag.get()) {
            pausedFlag.set(true)
            _state.value = _state.value.copy(isPaused = true, amplitudeNormalized = 0f)
        }
    }

    public fun resume() {
        if (recordingFlag.get()) {
            pausedFlag.set(false)
            _state.value = _state.value.copy(isPaused = false)
        }
    }

    public suspend fun stop(): File? {
        recordingFlag.set(false)
        pausedFlag.set(false)
        recordJob?.join()
        recordJob = null
        val path = _state.value.outputPath
        return path?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
    }
}
