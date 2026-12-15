package com.robin.audiolame.engine.codec

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

public object AudioFormatNormalizer {
    private val supportedSampleRates = intArrayOf(48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000)
    private val mpeg1Bitrates = intArrayOf(320, 256, 224, 192, 160, 128, 112, 96, 80, 64, 56, 48, 40, 32)
    private val mpeg2Bitrates = intArrayOf(160, 144, 128, 112, 96, 80, 64, 56, 48, 40, 32, 24, 16, 8)
    private val mpeg25Bitrates = intArrayOf(64, 56, 48, 40, 32, 24, 16, 8)

    /**
     * Converts raw MediaFormat KEY_BIT_RATE (bps) or already-kbps value into safe kbps.
     */
    public fun bpsToKbps(rawBitrate: Int): Int {
        if (rawBitrate <= 0) return 128
        return if (rawBitrate > 1000) rawBitrate / 1000 else rawBitrate
    }

    public fun normalizeSampleRate(sampleRate: Int): Int {
        if (sampleRate <= 0) return 44100
        return snapToDescending(sampleRate, supportedSampleRates)
    }

    public fun normalizeChannelCount(channelCount: Int): Int {
        return if (channelCount <= 1) 1 else 2
    }

    public fun normalizeBitrateKbps(bitrateKbps: Int, normalizedSampleRate: Int): Int {
        val safeKbps = bpsToKbps(bitrateKbps)
        val table = when {
            normalizedSampleRate >= 32000 -> mpeg1Bitrates
            normalizedSampleRate <= 12000 -> mpeg25Bitrates
            else -> mpeg2Bitrates
        }
        return snapToDescending(safeKbps, table)
    }

    private fun snapToDescending(value: Int, table: IntArray): Int {
        if (value >= table.first()) return table.first()
        if (value <= table.last()) return table.last()
        var best = table.first()
        var bestDiff = kotlin.math.abs(value - best)
        for (candidate in table) {
            val diff = kotlin.math.abs(value - candidate)
            if (diff < bestDiff) {
                bestDiff = diff
                best = candidate
            }
        }
        return best
    }

    /**
     * Applies gain (dB) with soft-clipping and linear fade-in/fade-out envelopes in-place.
     */
    public fun applyPcmEffects(
        pcm: ShortArray,
        frames: Int,
        channels: Int,
        sampleRate: Int,
        clipElapsedFrames: Long,
        clipTotalFrames: Long,
        gainDb: Float,
        fadeInMs: Long,
        fadeOutMs: Long,
    ) {
        val hasGain = kotlin.math.abs(gainDb) > 0.01f
        val hasFadeIn = fadeInMs > 0L
        val hasFadeOut = fadeOutMs > 0L
        if (!hasGain && !hasFadeIn && !hasFadeOut) return

        val linearGain = if (hasGain) 10.0.pow(gainDb / 20.0) else 1.0
        val fadeInFrames = if (hasFadeIn) (fadeInMs * sampleRate / 1000L).coerceAtLeast(1L) else 0L
        val fadeOutFrames = if (hasFadeOut) (fadeOutMs * sampleRate / 1000L).coerceAtLeast(1L) else 0L
        val fadeOutStartFrame = (clipTotalFrames - fadeOutFrames).coerceAtLeast(0L)

        for (frame in 0 until frames) {
            val globalFrame = clipElapsedFrames + frame
            var envelope = linearGain
            if (hasFadeIn && globalFrame < fadeInFrames) {
                envelope *= (globalFrame.toDouble() / fadeInFrames.toDouble()).coerceIn(0.0, 1.0)
            }
            if (hasFadeOut && clipTotalFrames > 0L && globalFrame >= fadeOutStartFrame) {
                val remaining = (clipTotalFrames - globalFrame).coerceAtLeast(0L)
                envelope *= (remaining.toDouble() / fadeOutFrames.toDouble()).coerceIn(0.0, 1.0)
            }

            val base = frame * channels
            for (ch in 0 until channels) {
                val idx = base + ch
                if (idx >= pcm.size) break
                val scaled = pcm[idx].toDouble() * envelope
                val limited = if (scaled > 30000.0 || scaled < -30000.0) {
                    tanh(scaled / 32768.0) * 32767.0
                } else {
                    scaled
                }
                pcm[idx] = limited.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }

    /**
     * Mixes two same-format interleaved PCM buffers into a new buffer with soft clipping.
     */
    public fun mixPcmBuffers(
        primary: ShortArray,
        secondary: ShortArray,
        secondaryGain: Float,
    ): ShortArray {
        val len = maxOf(primary.size, secondary.size)
        val out = ShortArray(len)
        val gain = secondaryGain.coerceIn(0f, 2f).toDouble()
        for (i in 0 until len) {
            val a = if (i < primary.size) primary[i].toDouble() else 0.0
            val b = if (i < secondary.size) secondary[i].toDouble() * gain else 0.0
            val sum = a + b
            val limited = if (sum > 30000.0 || sum < -30000.0) {
                tanh(sum / 32768.0) * 32767.0
            } else {
                sum
            }
            out[i] = limited.roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
        return out
    }
}
