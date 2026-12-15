package com.robin.audiolame.engine.codec

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.robin.audiolame.engine.model.AudioSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

internal data class DecodedPcmChunk(
    val pcm: ShortArray,
    val frames: Int,
    val sampleRate: Int,
    val channels: Int,
    val presentationTimeUs: Long,
)

internal object MediaCodecPcmDecoder {
    private const val TIMEOUT_US = 10_000L

    suspend fun decode(
        context: Context,
        source: AudioSource,
        startMs: Long,
        endMs: Long,
        onChunk: suspend (DecodedPcmChunk) -> Unit,
    ) {
        val startUs = (startMs.coerceAtLeast(0L)) * 1000L
        val endUs = if (endMs <= 0L || endMs == Long.MAX_VALUE) Long.MAX_VALUE else endMs * 1000L
        require(endUs > startUs) { "Invalid trim range: startMs=$startMs, endMs=$endMs" }

        val extractor = MediaExtractor()
        var afd = when (source) {
            is AudioSource.FilePath -> null
            is AudioSource.ContentUri -> context.contentResolver.openAssetFileDescriptor(source.uri, "r")
                ?: throw IllegalArgumentException("Unable to open Uri: ${source.uri}")
        }
        var decoder: MediaCodec? = null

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

            var trackFormat: MediaFormat? = null
            var mime: String? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val trackMime = fmt.getString(MediaFormat.KEY_MIME)
                if (trackMime != null && trackMime.startsWith("audio/")) {
                    extractor.selectTrack(i)
                    trackFormat = fmt
                    mime = trackMime
                    break
                }
            }
            if (trackFormat == null || mime == null) {
                throw IllegalStateException("No audio track found in $source")
            }

            if (startUs > 0L) {
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }

            var currentSampleRate = trackFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44100)
            var currentChannels = trackFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var currentPcmEncoding = trackFormat.getIntegerOrDefault(
                MediaFormat.KEY_PCM_ENCODING,
                AudioFormat.ENCODING_PCM_16BIT,
            )

            decoder = MediaCodec.createDecoderByType(mime).apply {
                configure(trackFormat, null, null, 0)
                start()
            }

            val info = MediaCodec.BufferInfo()
            var inputSawEos = false
            var outputSawEos = false

            while (!outputSawEos) {
                currentCoroutineContext().ensureActive()

                if (!inputSawEos) {
                    val inputIndex = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            val sampleTime = extractor.sampleTime
                            if (sampleSize < 0) {
                                decoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputSawEos = true
                            } else {
                                val reachedEnd = endUs != Long.MAX_VALUE && sampleTime > endUs + 200_000L
                                val hasMore = !reachedEnd && extractor.advance()
                                val flags = if (!hasMore) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                                decoder.queueInputBuffer(
                                    inputIndex,
                                    0,
                                    sampleSize,
                                    sampleTime.coerceAtLeast(0L),
                                    flags,
                                )
                                if (!hasMore) {
                                    inputSawEos = true
                                }
                            }
                        }
                    }
                }

                val outIndex = decoder.dequeueOutputBuffer(info, TIMEOUT_US)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = decoder.outputFormat
                        currentSampleRate = outFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, currentSampleRate)
                        currentChannels = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, currentChannels)
                        currentPcmEncoding = outFmt.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            currentPcmEncoding,
                        )
                    }

                    outIndex >= 0 -> {
                        var reachedEndTime = false
                        try {
                            val outBuf = decoder.getOutputBuffer(outIndex)
                            val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (!isConfig && info.size > 0 && outBuf != null) {
                                val ptsUs = info.presentationTimeUs
                                if (ptsUs >= startUs && ptsUs <= endUs) {
                                    val pcmShorts = extractPcm16(outBuf, info.offset, info.size, currentPcmEncoding)
                                    val frames = pcmShorts.size / currentChannels.coerceAtLeast(1)
                                    if (frames > 0) {
                                        onChunk(
                                            DecodedPcmChunk(
                                                pcm = pcmShorts,
                                                frames = frames,
                                                sampleRate = currentSampleRate,
                                                channels = currentChannels,
                                                presentationTimeUs = ptsUs,
                                            )
                                        )
                                    }
                                }
                                if (endUs != Long.MAX_VALUE && ptsUs >= endUs) {
                                    reachedEndTime = true
                                }
                            }
                        } finally {
                            decoder.releaseOutputBuffer(outIndex, false)
                        }

                        if (reachedEndTime || (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputSawEos = true
                        }
                    }
                }
            }
        } finally {
            try {
                decoder?.stop()
            } catch (_: Exception) {
            }
            try {
                decoder?.release()
            } catch (_: Exception) {
            }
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

    private fun extractPcm16(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        pcmEncoding: Int,
    ): ShortArray {
        val dup = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        dup.position(offset)
        dup.limit(offset + size)

        return when (pcmEncoding) {
            AudioFormat.ENCODING_PCM_FLOAT -> {
                val floatCount = size / 4
                val result = ShortArray(floatCount)
                for (i in 0 until floatCount) {
                    val sample = dup.float.coerceIn(-1f, 1f)
                    result[i] = (sample * 32767f).roundToInt().toShort()
                }
                result
            }

            AudioFormat.ENCODING_PCM_8BIT -> {
                val result = ShortArray(size)
                for (i in 0 until size) {
                    val unsigned = dup.get().toInt() and 0xFF
                    result[i] = ((unsigned - 128) shl 8).toShort()
                }
                result
            }

            else -> {
                val shortCount = size / 2
                val result = ShortArray(shortCount)
                dup.asShortBuffer().get(result)
                result
            }
        }
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, defaultValue: Int): Int {
        return if (containsKey(key)) getInteger(key) else defaultValue
    }
}
