package com.robin.audiolame.engine.codec

import com.robin.audiolame.engine.model.ExportConfig
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streaming LAME MP3 encoder backed by a native session handle.
 * Thread-safe close semantics via [Closeable].
 */
public class LameStreamEncoder(
    inSampleRate: Int,
    inChannels: Int,
    config: ExportConfig = ExportConfig(),
) : Closeable {

    public val outSampleRate: Int = AudioFormatNormalizer.normalizeSampleRate(config.sampleRate)
    public val outChannels: Int = AudioFormatNormalizer.normalizeChannelCount(config.channelCount)
    public val outBitrateKbps: Int = AudioFormatNormalizer.normalizeBitrateKbps(config.bitrateKbps, outSampleRate)

    private val closed = AtomicBoolean(false)
    private var handle: Long

    init {
        val safeInRate = if (inSampleRate > 0) inSampleRate else outSampleRate
        val safeInChannels = AudioFormatNormalizer.normalizeChannelCount(inChannels)
        handle = LameNativeBridge.nativeInit(
            inSampleRate = safeInRate,
            inChannels = safeInChannels,
            outSampleRate = outSampleRate,
            outChannels = outChannels,
            bitrateKbps = outBitrateKbps,
            vbrMode = config.bitrateMode.nativeValue,
            vbrQuality = config.vbrQuality.coerceIn(0, 9),
            quality = config.quality.coerceIn(0, 9),
            title = config.id3.title,
            artist = config.id3.artist,
            album = config.id3.album,
            year = config.id3.year,
            comment = config.id3.comment,
        )
        require(handle != 0L) { "Failed to initialize native LAME encoder" }
    }

    public fun encodeInterleaved(
        pcm: ShortArray,
        samplesPerChannel: Int,
        mp3Out: ByteArray,
        offsetShorts: Int = 0,
    ): Int {
        check(!closed.get()) { "LameStreamEncoder is already closed" }
        if (samplesPerChannel <= 0) return 0
        return LameNativeBridge.nativeEncodeInterleaved(
            handle = handle,
            pcm = pcm,
            offsetShorts = offsetShorts,
            samplesPerChannel = samplesPerChannel,
            mp3Out = mp3Out,
        )
    }

    public fun flush(mp3Out: ByteArray): Int {
        check(!closed.get()) { "LameStreamEncoder is already closed" }
        return LameNativeBridge.nativeFlush(handle, mp3Out)
    }

    public fun writeVbrTag(filePath: String): Boolean {
        if (closed.get()) return false
        return LameNativeBridge.nativeWriteVbrTag(handle, filePath)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            val h = handle
            handle = 0L
            if (h != 0L) {
                LameNativeBridge.nativeClose(h)
            }
        }
    }

    public companion object {
        public fun lameVersion(): String = LameNativeBridge.nativeGetVersion()

        public fun recommendedMp3BufferSize(samplesPerChannel: Int): Int {
            return (1.25 * samplesPerChannel).toInt() + 7200
        }
    }
}

internal class NativePcmResampler(
    private val inRate: Int,
    private val inChannels: Int,
    private val outRate: Int,
    private val outChannels: Int,
) : Closeable {

    private val closed = AtomicBoolean(false)
    private var handle: Long = LameNativeBridge.nativeResamplerCreate(
        inRate = inRate,
        inChannels = inChannels,
        outRate = outRate,
        outChannels = outChannels,
    )

    fun process(pcm: ShortArray, inFrames: Int): ShortArray {
        check(!closed.get()) { "NativePcmResampler is already closed" }
        if (inFrames <= 0) return ShortArray(0)
        return LameNativeBridge.nativeResamplerProcess(handle, pcm, inFrames, inChannels)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            val h = handle
            handle = 0L
            if (h != 0L) {
                LameNativeBridge.nativeResamplerRelease(h)
            }
        }
    }
}
