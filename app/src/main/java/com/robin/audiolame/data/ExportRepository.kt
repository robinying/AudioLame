package com.robin.audiolame.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.robin.audiolame.engine.model.OutputTarget
import java.io.File

data class ExportedAudioItem(
    val id: String,
    val fileName: String,
    val filePath: String?,
    val contentUri: Uri?,
    val durationMs: Long,
    val fileSizeBytes: Long,
    val createdAtMs: Long,
)

class ExportRepository(private val context: Context) {

    private val localExportDir: File
        get() = File(context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir, "AudioLame")
            .apply { mkdirs() }

    /**
     * Creates a MediaStore target in Music/AudioLame on Android 10+, or a FileTarget on API 24-28.
     */
    fun createOutputTarget(desiredBaseName: String): Pair<String, OutputTarget> {
        val sanitized = desiredBaseName
            .replace(Regex("[^a-zA-Z0-9_\\-\\u4e00-\\u9fa5 ]"), "_")
            .trim()
            .ifBlank { "audiolame_${System.currentTimeMillis()}" }
        val fileName = if (sanitized.endsWith(".mp3", ignoreCase = true)) sanitized else "$sanitized.mp3"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/AudioLame")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                fileName to OutputTarget.UriTarget(uri)
            } else {
                fileName to OutputTarget.FileTarget(File(localExportDir, fileName))
            }
        } else {
            fileName to OutputTarget.FileTarget(File(localExportDir, fileName))
        }
    }

    fun finalizeMediaStoreItem(uri: Uri?, succeeded: Boolean) {
        if (uri == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            if (succeeded) {
                val values = ContentValues().apply {
                    put(MediaStore.Audio.Media.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, values, null, null)
            } else {
                context.contentResolver.delete(uri, null, null)
            }
        } catch (_: Exception) {
        }
    }

    fun listLocalExports(): List<ExportedAudioItem> {
        val result = mutableListOf<ExportedAudioItem>()

        // 1. Local app-private/external-files exports (e.g., recordings or fallback exports)
        localExportDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".mp3", ignoreCase = true) }
            ?.forEach { file ->
                result.add(
                    ExportedAudioItem(
                        id = file.absolutePath,
                        fileName = file.name,
                        filePath = file.absolutePath,
                        contentUri = null,
                        durationMs = 0L,
                        fileSizeBytes = file.length(),
                        createdAtMs = file.lastModified(),
                    )
                )
            }

        // 2. MediaStore Music/AudioLame items on Android 10+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.DISPLAY_NAME,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.SIZE,
                MediaStore.Audio.Media.DATE_MODIFIED,
            )
            val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
            val selectionArgs = arrayOf("%AudioLame%")
            val sortOrder = "${MediaStore.Audio.Media.DATE_MODIFIED} DESC"
            try {
                context.contentResolver.query(
                    MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    projection,
                    selection,
                    selectionArgs,
                    sortOrder,
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                    val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.SIZE)
                    val modCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val uri = Uri.withAppendedPath(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id.toString())
                        result.add(
                            ExportedAudioItem(
                                id = uri.toString(),
                                fileName = cursor.getString(nameCol) ?: "export.mp3",
                                filePath = null,
                                contentUri = uri,
                                durationMs = cursor.getLong(durCol),
                                fileSizeBytes = cursor.getLong(sizeCol),
                                createdAtMs = cursor.getLong(modCol) * 1000L,
                            )
                        )
                    }
                }
            } catch (_: Exception) {
            }
        }

        return result.sortedByDescending { it.createdAtMs }
    }

    fun createRecordingFile(): File {
        val fmt = java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US)
        val name = "rec_${fmt.format(java.util.Date())}.mp3"
        return File(localExportDir, name)
    }

    fun deleteExport(item: ExportedAudioItem): Boolean {
        return try {
            when {
                item.contentUri != null -> context.contentResolver.delete(item.contentUri, null, null) > 0
                item.filePath != null -> File(item.filePath).delete()
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun buildShareIntent(item: ExportedAudioItem): Intent? {
        val shareUri = when {
            item.contentUri != null -> item.contentUri
            item.filePath != null -> FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(item.filePath),
            )
            else -> return null
        }
        return Intent(Intent.ACTION_SEND).apply {
            type = "audio/mpeg"
            putExtra(Intent.EXTRA_STREAM, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
