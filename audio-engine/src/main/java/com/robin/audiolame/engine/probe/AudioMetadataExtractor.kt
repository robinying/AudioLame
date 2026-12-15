package com.robin.audiolame.engine.probe

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.provider.OpenableColumns
import com.robin.audiolame.engine.codec.AudioFormatNormalizer
import com.robin.audiolame.engine.codec.MediaCodecPcmDecoder
import com.robin.audiolame.engine.model.AudioMetadata
import com.robin.audiolame.engine.model.AudioSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

public object AudioMetadataExtractor {

    public suspend fun probe(context: Context, source: AudioSource): AudioMetadata =
        withContext(Dispatchers.IO) {
            val extractor = MediaExtractor()
            var afd = when (source) {
                is AudioSource.FilePath -> null
                is AudioSource.ContentUri -> context.contentResolver.openAssetFileDescriptor(source.uri, "r")
                    ?: throw IllegalArgumentException("Unable to open Uri: ${source.uri}")
            }
            try {
                when (source) {
                    is AudioSource.FilePath -> extractor.setDataSource(source.path)
                    is AudioSource.ContentUri -> {
                        val descriptor = afd!!
                        if (descriptor.declaredLength >= 0) {
                            extractor.setDataSource(
                                descriptor.fileDescriptor,
                                descriptor.startOffset,
                                descriptor.declaredLength,
                            )
                        } else {
                            extractor.setDataSource(descriptor.fileDescriptor)
                        }
                    }
                }

                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("audio/")) {
                        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
                            format.getLong(MediaFormat.KEY_DURATION)
                        } else {
                            0L
                        }
                        val sampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        } else {
                            44100
                        }
                        val channelCount = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        } else {
                            2
                        }
                        val rawBitrate = if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
                            format.getInteger(MediaFormat.KEY_BIT_RATE)
                        } else {
                            128_000
                        }

                        return@withContext AudioMetadata(
                            durationMs = (durationUs / 1000L).coerceAtLeast(0L),
                            sampleRate = sampleRate,
                            channelCount = channelCount,
                            bitrateKbps = AudioFormatNormalizer.bpsToKbps(rawBitrate),
                            mimeType = mime,
                            displayName = resolveDisplayName(context, source),
                        )
                    }
                }
                throw IllegalStateException("No audio track found in source")
            } finally {
                try {
                    extractor.release()
                } catch (_: Exception) {
                }
                try {
                    afd?.close()
                } catch (_: Exception) {
                }
                afd = null
            }
        }

    /**
     * Decodes audio and computes normalized RMS amplitudes [0f..1f] across [bucketCount] buckets
     * for waveform rendering.
     */
    public suspend fun extractWaveform(
        context: Context,
        source: AudioSource,
        bucketCount: Int = 100,
    ): FloatArray = withContext(Dispatchers.Default) {
        val safeBuckets = bucketCount.coerceIn(16, 400)
        val meta = probe(context, source)
        val totalDurationUs = (meta.durationMs * 1000L).coerceAtLeast(1L)
        val sumSquares = DoubleArray(safeBuckets)
        val counts = LongArray(safeBuckets)

        MediaCodecPcmDecoder.decode(
            context = context,
            source = source,
            startMs = 0L,
            endMs = meta.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE / 1000L,
        ) { chunk ->
            val channels = chunk.channels.coerceAtLeast(1)
            val sampleRate = chunk.sampleRate.coerceAtLeast(1)
            val totalFrames = chunk.frames.coerceAtLeast(1)
            val frameStep = (totalFrames / 32).coerceAtLeast(1)
            var frame = 0
            while (frame < totalFrames) {
                val frameTimeUs = chunk.presentationTimeUs + (frame.toLong() * 1_000_000L) / sampleRate
                val bucketIdx = ((frameTimeUs * safeBuckets) / totalDurationUs)
                    .toInt()
                    .coerceIn(0, safeBuckets - 1)
                val sampleIdx = frame * channels
                if (sampleIdx < chunk.pcm.size) {
                    val normalized = abs(chunk.pcm[sampleIdx].toDouble()) / 32768.0
                    sumSquares[bucketIdx] += normalized * normalized
                    counts[bucketIdx] += 1L
                }
                frame += frameStep
            }
        }

        val rawRms = FloatArray(safeBuckets) { i ->
            if (counts[i] > 0L) sqrt(sumSquares[i] / counts[i]).toFloat() else -1f
        }
        // Fill any untouched bucket by interpolating from neighbors
        for (i in 0 until safeBuckets) {
            if (rawRms[i] < 0f) {
                val prev = (i - 1 downTo 0).firstOrNull { rawRms[it] >= 0f }?.let { rawRms[it] }
                val next = (i + 1 until safeBuckets).firstOrNull { rawRms[it] >= 0f }?.let { rawRms[it] }
                rawRms[i] = when {
                    prev != null && next != null -> (prev + next) * 0.5f
                    prev != null -> prev
                    next != null -> next
                    else -> 0.15f
                }
            }
        }
        val maxVal = rawRms.maxOrNull()?.takeIf { it > 0.0001f } ?: 1f
        FloatArray(safeBuckets) { i ->
            (rawRms[i] / maxVal).coerceIn(0.12f, 1f)
        }
    }

    private fun resolveDisplayName(context: Context, source: AudioSource): String {
        return when (source) {
            is AudioSource.FilePath -> File(source.path).name
            is AudioSource.ContentUri -> {
                var name: String? = null
                context.contentResolver.query(source.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) {
                                name = cursor.getString(idx)
                            }
                        }
                    }
                name ?: source.uri.lastPathSegment ?: "audio_clip"
            }
        }
    }
}
