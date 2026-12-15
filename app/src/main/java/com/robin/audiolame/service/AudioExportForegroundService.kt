package com.robin.audiolame.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.robin.audiolame.MainActivity
import com.robin.audiolame.R
import com.robin.audiolame.data.ExportRepository
import com.robin.audiolame.data.ExportedAudioItem
import com.robin.audiolame.engine.AudioPipeline
import com.robin.audiolame.engine.model.AudioClip
import com.robin.audiolame.engine.model.EncodeEvent
import com.robin.audiolame.engine.model.EncodeStage
import com.robin.audiolame.engine.model.ExportConfig
import com.robin.audiolame.engine.model.OutputTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ExportRequest(
    val clips: List<AudioClip>,
    val outputName: String,
    val config: ExportConfig,
    val mixBackground: AudioClip? = null,
    val mixBackgroundVolume: Float = 0.35f,
)

sealed interface ExportJobState {
    data object Idle : ExportJobState
    data class Running(val percent: Int, val stage: EncodeStage, val message: String) : ExportJobState
    data class Success(val item: ExportedAudioItem) : ExportJobState
    data class Failed(val reason: String) : ExportJobState
    data object Cancelled : ExportJobState
}

object ExportTaskCoordinator {
    private val _state = MutableStateFlow<ExportJobState>(ExportJobState.Idle)
    val state: StateFlow<ExportJobState> = _state.asStateFlow()

    @Volatile
    internal var pendingRequest: ExportRequest? = null

    fun startExport(context: Context, request: ExportRequest) {
        pendingRequest = request
        _state.value = ExportJobState.Running(0, EncodeStage.PROBING, "准备转码...")
        val intent = Intent(context, AudioExportForegroundService::class.java).apply {
            action = AudioExportForegroundService.ACTION_START
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun cancelExport(context: Context) {
        val intent = Intent(context, AudioExportForegroundService::class.java).apply {
            action = AudioExportForegroundService.ACTION_CANCEL
        }
        context.startService(intent)
    }

    fun resetState() {
        _state.value = ExportJobState.Idle
    }

    internal fun updateState(newState: ExportJobState) {
        _state.value = newState
    }
}

class AudioExportForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null
    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                activeJob?.cancel()
                ExportTaskCoordinator.updateState(ExportJobState.Cancelled)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START -> {
                val request = ExportTaskCoordinator.pendingRequest
                if (request == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                startForegroundCompat(buildNotification(0, "准备导出 MP3..."))
                launchExport(request)
            }
        }
        return START_NOT_STICKY
    }

    private fun launchExport(request: ExportRequest) {
        activeJob?.cancel()
        val repository = ExportRepository(applicationContext)
        val pipeline = AudioPipeline(applicationContext)

        activeJob = serviceScope.launch {
            val (fileName, target) = repository.createOutputTarget(request.outputName)
            val targetUri = (target as? OutputTarget.UriTarget)?.uri
            var succeeded = false
            try {
                val flow = if (request.mixBackground != null && request.clips.size == 1) {
                    pipeline.mixToMp3(
                        primary = request.clips.first(),
                        background = request.mixBackground,
                        backgroundVolume = request.mixBackgroundVolume,
                        output = target,
                        config = request.config,
                    )
                } else {
                    pipeline.exportMp3(
                        clips = request.clips,
                        output = target,
                        config = request.config,
                    )
                }

                flow.collect { event ->
                    when (event) {
                        is EncodeEvent.Progress -> {
                            val stageLabel = when (event.stage) {
                                EncodeStage.PROBING -> "解析音频元数据..."
                                EncodeStage.ENCODING -> "流式编码 MP3 (${event.clipIndex + 1}/${event.clipCount}) ${event.percent}%"
                                EncodeStage.FINALIZING -> "写入 MP3 标签与收尾..."
                            }
                            ExportTaskCoordinator.updateState(
                                ExportJobState.Running(event.percent, event.stage, stageLabel)
                            )
                            notificationManager.notify(
                                NOTIFICATION_ID,
                                buildNotification(event.percent, stageLabel),
                            )
                        }

                        is EncodeEvent.Completed -> {
                            succeeded = true
                            repository.finalizeMediaStoreItem(targetUri, succeeded = true)
                            val item = ExportedAudioItem(
                                id = event.outputUri?.toString() ?: event.outputPath ?: fileName,
                                fileName = fileName,
                                filePath = event.outputPath,
                                contentUri = event.outputUri,
                                durationMs = event.durationMs,
                                fileSizeBytes = event.fileSizeBytes,
                                createdAtMs = System.currentTimeMillis(),
                            )
                            ExportTaskCoordinator.updateState(ExportJobState.Success(item))
                        }
                    }
                }
            } catch (_: CancellationException) {
                repository.finalizeMediaStoreItem(targetUri, succeeded = false)
                ExportTaskCoordinator.updateState(ExportJobState.Cancelled)
            } catch (e: Exception) {
                repository.finalizeMediaStoreItem(targetUri, succeeded = false)
                ExportTaskCoordinator.updateState(
                    ExportJobState.Failed(e.message ?: "导出失败")
                )
            } finally {
                if (!succeeded) {
                    repository.finalizeMediaStoreItem(targetUri, succeeded = false)
                }
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "音频转码导出",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "展示 MP3 转码与导出进度"
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(percent: Int, contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, AudioExportForegroundService::class.java).apply { action = ACTION_CANCEL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AudioLame MP3 导出")
            .setContentText(contentText)
            .setProgress(100, percent.coerceIn(0, 100), percent == 0)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "取消", cancelIntent)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        activeJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.robin.audiolame.action.START_EXPORT"
        const val ACTION_CANCEL = "com.robin.audiolame.action.CANCEL_EXPORT"
        private const val CHANNEL_ID = "audiolame_export_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
