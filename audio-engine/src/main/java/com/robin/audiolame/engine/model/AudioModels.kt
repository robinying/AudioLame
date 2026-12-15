package com.robin.audiolame.engine.model

import android.net.Uri
import java.io.File
import java.util.UUID

public sealed interface AudioSource {
    public data class FilePath(public val path: String) : AudioSource
    public data class ContentUri(public val uri: Uri) : AudioSource
}

public data class AudioMetadata(
    public val durationMs: Long,
    public val sampleRate: Int,
    public val channelCount: Int,
    public val bitrateKbps: Int,
    public val mimeType: String,
    public val displayName: String,
)

public data class AudioClip(
    public val id: String = UUID.randomUUID().toString(),
    public val source: AudioSource,
    public val displayName: String,
    public val durationMs: Long,
    public val startMs: Long = 0L,
    public val endMs: Long = durationMs,
    public val sampleRate: Int = 44100,
    public val channelCount: Int = 2,
    public val gainDb: Float = 0f,
    public val fadeInMs: Long = 0L,
    public val fadeOutMs: Long = 0L,
) {
    public val trimmedDurationMs: Long
        get() = (endMs - startMs).coerceAtLeast(0L)
}

public enum class BitrateMode(public val nativeValue: Int) {
    CBR(0),
    VBR(1),
    ABR(2),
}

public data class Id3Metadata(
    public val title: String = "",
    public val artist: String = "",
    public val album: String = "",
    public val year: String = "",
    public val comment: String = "",
)

public data class ExportConfig(
    public val sampleRate: Int = 44100,
    public val channelCount: Int = 2,
    public val bitrateKbps: Int = 192,
    public val bitrateMode: BitrateMode = BitrateMode.CBR,
    public val vbrQuality: Int = 2,
    public val quality: Int = 2,
    public val id3: Id3Metadata = Id3Metadata(),
)

public sealed interface OutputTarget {
    public data class FileTarget(public val file: File) : OutputTarget
    public data class UriTarget(public val uri: Uri) : OutputTarget
}

public enum class EncodeStage {
    PROBING,
    ENCODING,
    FINALIZING,
}

public sealed interface EncodeEvent {
    public data class Progress(
        public val percent: Int,
        public val stage: EncodeStage,
        public val clipIndex: Int,
        public val clipCount: Int,
    ) : EncodeEvent

    public data class Completed(
        public val outputPath: String?,
        public val outputUri: Uri?,
        public val durationMs: Long,
        public val fileSizeBytes: Long,
    ) : EncodeEvent
}

public data class RecordingState(
    public val isRecording: Boolean = false,
    public val isPaused: Boolean = false,
    public val elapsedMs: Long = 0L,
    public val amplitudeNormalized: Float = 0f,
    public val outputPath: String? = null,
    public val errorMessage: String? = null,
)
