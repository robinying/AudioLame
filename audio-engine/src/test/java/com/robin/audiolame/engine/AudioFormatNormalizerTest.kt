package com.robin.audiolame.engine

import com.robin.audiolame.engine.codec.AudioFormatNormalizer
import com.robin.audiolame.engine.model.AudioClip
import com.robin.audiolame.engine.model.AudioSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFormatNormalizerTest {

    @Test
    fun bpsToKbps_handlesBothBpsAndKbps() {
        assertEquals(128, AudioFormatNormalizer.bpsToKbps(128_000))
        assertEquals(192, AudioFormatNormalizer.bpsToKbps(192_000))
        assertEquals(128, AudioFormatNormalizer.bpsToKbps(128))
        assertEquals(128, AudioFormatNormalizer.bpsToKbps(0))
        assertEquals(128, AudioFormatNormalizer.bpsToKbps(-100))
    }

    @Test
    fun normalizeSampleRate_snapsToSupportedRates() {
        assertEquals(48000, AudioFormatNormalizer.normalizeSampleRate(96000))
        assertEquals(44100, AudioFormatNormalizer.normalizeSampleRate(44100))
        assertEquals(44100, AudioFormatNormalizer.normalizeSampleRate(43000))
        assertEquals(8000, AudioFormatNormalizer.normalizeSampleRate(4000))
        assertEquals(44100, AudioFormatNormalizer.normalizeSampleRate(0))
    }

    @Test
    fun normalizeBitrateKbps_respectsMpegLayerLimits() {
        assertEquals(320, AudioFormatNormalizer.normalizeBitrateKbps(512_000, 44100))
        assertEquals(192, AudioFormatNormalizer.normalizeBitrateKbps(192_000, 44100))
        assertEquals(160, AudioFormatNormalizer.normalizeBitrateKbps(320, 22050))
        assertEquals(64, AudioFormatNormalizer.normalizeBitrateKbps(128, 8000))
    }

    @Test
    fun applyPcmEffects_fadeInStartsAtZeroAndReachesFullLevel() {
        val sampleRate = 1000
        val frames = 100
        val pcm = ShortArray(frames) { 10000 }
        AudioFormatNormalizer.applyPcmEffects(
            pcm = pcm,
            frames = frames,
            channels = 1,
            sampleRate = sampleRate,
            clipElapsedFrames = 0L,
            clipTotalFrames = frames.toLong(),
            gainDb = 0f,
            fadeInMs = 50L,
            fadeOutMs = 0L,
        )
        assertEquals(0.toShort(), pcm[0])
        assertTrue("Mid fade should be roughly half", pcm[25] in 4500..5500)
        assertEquals(10000.toShort(), pcm[80])
    }

    @Test
    fun applyPcmEffects_softClipsHighGainWithoutOverflow() {
        val pcm = shortArrayOf(25000, -25000)
        AudioFormatNormalizer.applyPcmEffects(
            pcm = pcm,
            frames = 2,
            channels = 1,
            sampleRate = 44100,
            clipElapsedFrames = 0L,
            clipTotalFrames = 2L,
            gainDb = 12f,
            fadeInMs = 0L,
            fadeOutMs = 0L,
        )
        assertTrue(pcm[0] > 28000)
        assertTrue(pcm[1] < -28000)
    }

    @Test
    fun mixPcmBuffers_combinesAndClamps() {
        val a = shortArrayOf(10000, -10000)
        val b = shortArrayOf(10000, -10000)
        val mixed = AudioFormatNormalizer.mixPcmBuffers(a, b, 0.5f)
        assertEquals(15000.toShort(), mixed[0])
        assertEquals((-15000).toShort(), mixed[1])
    }

    @Test
    fun audioClip_trimmedDurationClampsNegativeToZero() {
        val clip = AudioClip(
            source = AudioSource.FilePath("/tmp/a.mp3"),
            displayName = "a.mp3",
            durationMs = 5000L,
            startMs = 4000L,
            endMs = 2000L,
        )
        assertEquals(0L, clip.trimmedDurationMs)
    }
}
