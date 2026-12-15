package com.robin.audiolame.engine

import android.content.Context
import com.robin.audiolame.engine.codec.AudioFormatNormalizer
import com.robin.audiolame.engine.codec.LameStreamEncoder
import com.robin.audiolame.engine.codec.MediaCodecPcmDecoder
import com.robin.audiolame.engine.codec.NativePcmResampler
import com.robin.audiolame.engine.model.AudioClip
import com.robin.audiolame.engine.model.EncodeEvent
import com.robin.audiolame.engine.model.EncodeStage
import com.robin.audiolame.engine.model.ExportConfig
import com.robin.audiolame.engine.model.OutputTarget
import com.robin.audiolame.engine.probe.AudioMetadataExtractor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Streaming audio processing pipeline:
 * Decodes clips via MediaCodec -> normalizes sample rate & channels -> applies PCM effects
 * -> streams directly into a single LAME MP3 session without intermediate PCM or double MP3 encoding.
 */
public class AudioPipeline(context: Context) {
    private val appContext: Context = context.applicationContext

    public fun exportMp3(
        clips: List<AudioClip>,
        output: OutputTarget,
        config: ExportConfig = ExportConfig(),
    ): Flow<EncodeEvent> = flow {
        require(clips.isNotEmpty()) { "Audio clips list must not be empty" }

        val targetSampleRate = AudioFormatNormalizer.normalizeSampleRate(config.sampleRate)
        val targetChannels = AudioFormatNormalizer.normalizeChannelCount(config.channelCount)
        val normalizedConfig = config.copy(
            sampleRate = targetSampleRate,
            channelCount = targetChannels,
            bitrateKbps = AudioFormatNormalizer.normalizeBitrateKbps(config.bitrateKbps, targetSampleRate),
        )

        emit(EncodeEvent.Progress(0, EncodeStage.PROBING, 0, clips.size))

        // Resolve valid durations for clips whose endMs wasn't pre-populated
        val resolvedClips = clips.map { clip ->
            if (clip.durationMs <= 0L || clip.endMs <= clip.startMs) {
                val meta = AudioMetadataExtractor.probe(appContext, clip.source)
                val safeEnd = if (clip.endMs > clip.startMs) clip.endMs else meta.durationMs
                clip.copy(
                    durationMs = meta.durationMs,
                    endMs = safeEnd.coerceAtLeast(clip.startMs + 1L),
                    sampleRate = meta.sampleRate,
                    channelCount = meta.channelCount,
                )
            } else {
                clip
            }
        }

        val totalTrimmedMs = resolvedClips.sumOf { it.trimmedDurationMs }.coerceAtLeast(1L)
        val tempOutputFile: File
        val shouldCopyToUri: Boolean
        when (output) {
            is OutputTarget.FileTarget -> {
                output.file.parentFile?.mkdirs()
                if (output.file.exists()) {
                    output.file.delete()
                }
                tempOutputFile = output.file
                shouldCopyToUri = false
            }

            is OutputTarget.UriTarget -> {
                val workDir = File(appContext.cacheDir, "audiolame_export").apply { mkdirs() }
                tempOutputFile = File(workDir, "export_${System.nanoTime()}.mp3")
                shouldCopyToUri = true
            }
        }

        var completed = false
        try {
            LameStreamEncoder(
                inSampleRate = targetSampleRate,
                inChannels = targetChannels,
                config = normalizedConfig,
            ).use { encoder ->
                var mp3Buffer = ByteArray(LameStreamEncoder.recommendedMp3BufferSize(4096))

                BufferedOutputStream(FileOutputStream(tempOutputFile), 32 * 1024).use { outStream ->
                    var accumulatedMs = 0L
                    var lastPercent = -1

                    for ((clipIdx, clip) in resolvedClips.withIndex()) {
                        currentCoroutineContext().ensureActive()

                        val clipDurationMs = clip.trimmedDurationMs.coerceAtLeast(1L)
                        val clipTotalFrames = (clipDurationMs * targetSampleRate) / 1000L
                        var clipElapsedFrames = 0L

                        var resampler: NativePcmResampler? = null
                        var resamplerInRate = -1
                        var resamplerInChannels = -1

                        try {
                            MediaCodecPcmDecoder.decode(
                                context = appContext,
                                source = clip.source,
                                startMs = clip.startMs,
                                endMs = clip.endMs,
                            ) { chunk ->
                                currentCoroutineContext().ensureActive()

                                if (resampler == null || resamplerInRate != chunk.sampleRate || resamplerInChannels != chunk.channels) {
                                    resampler?.close()
                                    resampler = NativePcmResampler(
                                        inRate = chunk.sampleRate,
                                        inChannels = chunk.channels,
                                        outRate = targetSampleRate,
                                        outChannels = targetChannels,
                                    )
                                    resamplerInRate = chunk.sampleRate
                                    resamplerInChannels = chunk.channels
                                }

                                val normalizedPcm = resampler!!.process(chunk.pcm, chunk.frames)
                                val outFrames = normalizedPcm.size / targetChannels
                                if (outFrames > 0) {
                                    AudioFormatNormalizer.applyPcmEffects(
                                        pcm = normalizedPcm,
                                        frames = outFrames,
                                        channels = targetChannels,
                                        sampleRate = targetSampleRate,
                                        clipElapsedFrames = clipElapsedFrames,
                                        clipTotalFrames = clipTotalFrames,
                                        gainDb = clip.gainDb,
                                        fadeInMs = clip.fadeInMs,
                                        fadeOutMs = clip.fadeOutMs,
                                    )
                                    clipElapsedFrames += outFrames

                                    val needed = LameStreamEncoder.recommendedMp3BufferSize(outFrames)
                                    if (mp3Buffer.size < needed) {
                                        mp3Buffer = ByteArray(needed)
                                    }

                                    val encodedBytes = encoder.encodeInterleaved(
                                        pcm = normalizedPcm,
                                        samplesPerChannel = outFrames,
                                        mp3Out = mp3Buffer,
                                    )
                                    if (encodedBytes > 0) {
                                        outStream.write(mp3Buffer, 0, encodedBytes)
                                    }
                                }

                                val clipProgressMs = ((chunk.presentationTimeUs / 1000L) - clip.startMs)
                                    .coerceIn(0L, clipDurationMs)
                                val percent = (((accumulatedMs + clipProgressMs) * 95L) / totalTrimmedMs)
                                    .toInt()
                                    .coerceIn(1, 95)
                                if (percent != lastPercent) {
                                    lastPercent = percent
                                    emit(
                                        EncodeEvent.Progress(
                                            percent = percent,
                                            stage = EncodeStage.ENCODING,
                                            clipIndex = clipIdx,
                                            clipCount = resolvedClips.size,
                                        )
                                    )
                                }
                            }
                        } finally {
                            resampler?.close()
                        }
                        accumulatedMs += clipDurationMs
                    }

                    emit(EncodeEvent.Progress(97, EncodeStage.FINALIZING, resolvedClips.size - 1, resolvedClips.size))
                    val flushedBytes = encoder.flush(mp3Buffer)
                    if (flushedBytes > 0) {
                        outStream.write(mp3Buffer, 0, flushedBytes)
                    }
                    outStream.flush()
                }

                // Write Xing/LAME VBR header back into the completed file
                encoder.writeVbrTag(tempOutputFile.absolutePath)
            }

            if (shouldCopyToUri && output is OutputTarget.UriTarget) {
                appContext.contentResolver.openOutputStream(output.uri, "w")?.use { uriOut ->
                    FileInputStream(tempOutputFile).use { fileIn ->
                        fileIn.copyTo(uriOut, bufferSize = 32 * 1024)
                    }
                } ?: throw IllegalStateException("Failed to open OutputStream for ${output.uri}")
            }

            completed = true
            val fileSize = tempOutputFile.length()
            emit(
                EncodeEvent.Completed(
                    outputPath = if (!shouldCopyToUri) tempOutputFile.absolutePath else null,
                    outputUri = (output as? OutputTarget.UriTarget)?.uri,
                    durationMs = totalTrimmedMs,
                    fileSizeBytes = fileSize,
                )
            )
        } finally {
            if (shouldCopyToUri || !completed) {
                if (tempOutputFile.exists()) {
                    tempOutputFile.delete()
                }
            }
        }
    }.flowOn(Dispatchers.Default)

    /**
     * Mixes a primary audio clip with a background clip (looped/truncated to primary length)
     * in the PCM domain and streams directly into an MP3 file.
     */
    public fun mixToMp3(
        primary: AudioClip,
        background: AudioClip,
        backgroundVolume: Float = 0.35f,
        output: OutputTarget,
        config: ExportConfig = ExportConfig(),
    ): Flow<EncodeEvent> = flow {
        val targetSampleRate = AudioFormatNormalizer.normalizeSampleRate(config.sampleRate)
        val targetChannels = AudioFormatNormalizer.normalizeChannelCount(config.channelCount)
        val normalizedConfig = config.copy(
            sampleRate = targetSampleRate,
            channelCount = targetChannels,
            bitrateKbps = AudioFormatNormalizer.normalizeBitrateKbps(config.bitrateKbps, targetSampleRate),
        )

        emit(EncodeEvent.Progress(5, EncodeStage.PROBING, 0, 2))
        val primaryPcm = decodeClipToNormalizedPcm(primary, targetSampleRate, targetChannels)
        emit(EncodeEvent.Progress(35, EncodeStage.ENCODING, 0, 2))
        val bgPcm = decodeClipToNormalizedPcm(background, targetSampleRate, targetChannels)
        emit(EncodeEvent.Progress(60, EncodeStage.ENCODING, 1, 2))

        val mixed = if (bgPcm.isEmpty()) {
            primaryPcm
        } else {
            val alignedBg = ShortArray(primaryPcm.size) { i -> bgPcm[i % bgPcm.size] }
            AudioFormatNormalizer.mixPcmBuffers(primaryPcm, alignedBg, backgroundVolume)
        }

        val tempFile = when (output) {
            is OutputTarget.FileTarget -> {
                output.file.parentFile?.mkdirs()
                output.file
            }

            is OutputTarget.UriTarget -> {
                val workDir = File(appContext.cacheDir, "audiolame_mix").apply { mkdirs() }
                File(workDir, "mix_${System.nanoTime()}.mp3")
            }
        }

        var completed = false
        try {
            LameStreamEncoder(targetSampleRate, targetChannels, normalizedConfig).use { encoder ->
                val chunkFrames = 4096
                val chunkShorts = chunkFrames * targetChannels
                val mp3Buf = ByteArray(LameStreamEncoder.recommendedMp3BufferSize(chunkFrames))
                BufferedOutputStream(FileOutputStream(tempFile), 32 * 1024).use { out ->
                    var offset = 0
                    while (offset < mixed.size) {
                        currentCoroutineContext().ensureActive()
                        val remainingShorts = mixed.size - offset
                        val frames = (minOf(chunkShorts, remainingShorts)) / targetChannels
                        if (frames > 0) {
                            val written = encoder.encodeInterleaved(mixed, frames, mp3Buf, offset)
                            if (written > 0) out.write(mp3Buf, 0, written)
                        }
                        offset += chunkShorts
                        val pct = (60 + (offset.toLong() * 35L / mixed.size.coerceAtLeast(1))).toInt().coerceIn(60, 95)
                        emit(EncodeEvent.Progress(pct, EncodeStage.ENCODING, 1, 2))
                    }
                    val flushed = encoder.flush(mp3Buf)
                    if (flushed > 0) out.write(mp3Buf, 0, flushed)
                    out.flush()
                }
                encoder.writeVbrTag(tempFile.absolutePath)
            }

            if (output is OutputTarget.UriTarget) {
                appContext.contentResolver.openOutputStream(output.uri, "w")?.use { uriOut ->
                    FileInputStream(tempFile).use { it.copyTo(uriOut, 32 * 1024) }
                } ?: throw IllegalStateException("Failed to open output stream for ${output.uri}")
            }

            completed = true
            val durationMs = (primaryPcm.size / targetChannels) * 1000L / targetSampleRate
            emit(
                EncodeEvent.Completed(
                    outputPath = (output as? OutputTarget.FileTarget)?.file?.absolutePath,
                    outputUri = (output as? OutputTarget.UriTarget)?.uri,
                    durationMs = durationMs,
                    fileSizeBytes = tempFile.length(),
                )
            )
        } finally {
            if (output is OutputTarget.UriTarget || !completed) {
                if (tempFile.exists()) tempFile.delete()
            }
        }
    }.flowOn(Dispatchers.Default)

    private suspend fun decodeClipToNormalizedPcm(
        clip: AudioClip,
        targetSampleRate: Int,
        targetChannels: Int,
    ): ShortArray {
        val chunks = mutableListOf<ShortArray>()
        var totalShorts = 0
        var resampler: NativePcmResampler? = null
        var inRate = -1
        var inCh = -1
        try {
            MediaCodecPcmDecoder.decode(appContext, clip.source, clip.startMs, clip.endMs) { chunk ->
                if (resampler == null || inRate != chunk.sampleRate || inCh != chunk.channels) {
                    resampler?.close()
                    resampler = NativePcmResampler(chunk.sampleRate, chunk.channels, targetSampleRate, targetChannels)
                    inRate = chunk.sampleRate
                    inCh = chunk.channels
                }
                val norm = resampler!!.process(chunk.pcm, chunk.frames)
                if (norm.isNotEmpty()) {
                    chunks.add(norm)
                    totalShorts += norm.size
                }
            }
        } finally {
            resampler?.close()
        }
        val combined = ShortArray(totalShorts)
        var pos = 0
        for (c in chunks) {
            c.copyInto(combined, pos)
            pos += c.size
        }
        return combined
    }
}
