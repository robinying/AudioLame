package com.robin.audiolame.engine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.robin.audiolame.engine.codec.LameStreamEncoder
import com.robin.audiolame.engine.model.AudioClip
import com.robin.audiolame.engine.model.AudioSource
import com.robin.audiolame.engine.model.BitrateMode
import com.robin.audiolame.engine.model.EncodeEvent
import com.robin.audiolame.engine.model.ExportConfig
import com.robin.audiolame.engine.model.Id3Metadata
import com.robin.audiolame.engine.model.OutputTarget
import com.robin.audiolame.engine.probe.AudioMetadataExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class AudioEngineInstrumentedTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun lameNativeLibraryLoadsAndReportsVersion() {
        val version = LameStreamEncoder.lameVersion()
        assertTrue("Expected LAME version string, got: $version", version.startsWith("3."))
    }

    @Test
    fun singleClipTrimAndCbrEncodeWithId3(): Unit = runBlocking {
        val wavFile = File(context.cacheDir, "test_44k_stereo.wav")
        val mp3File = File(context.cacheDir, "out_single.mp3")
        writeSineWav(wavFile, sampleRate = 44100, channels = 2, durationSec = 2.0, freqHz = 440.0)

        val meta = AudioMetadataExtractor.probe(context, AudioSource.FilePath(wavFile.absolutePath))
        assertEquals(44100, meta.sampleRate)
        assertEquals(2, meta.channelCount)
        assertTrue(meta.durationMs in 1900L..2100L)

        val waveform = AudioMetadataExtractor.extractWaveform(context, AudioSource.FilePath(wavFile.absolutePath), 40)
        assertEquals(40, waveform.size)
        assertTrue(waveform.max() > 0.5f)

        val clip = AudioClip(
            source = AudioSource.FilePath(wavFile.absolutePath),
            displayName = wavFile.name,
            durationMs = meta.durationMs,
            startMs = 200L,
            endMs = 1400L,
            gainDb = 1.5f,
            fadeInMs = 150L,
            fadeOutMs = 150L,
        )

        val pipeline = AudioPipeline(context)
        val events = pipeline.exportMp3(
            clips = listOf(clip),
            output = OutputTarget.FileTarget(mp3File),
            config = ExportConfig(
                sampleRate = 44100,
                channelCount = 2,
                bitrateKbps = 192,
                bitrateMode = BitrateMode.CBR,
                id3 = Id3Metadata(title = "Test Tone", artist = "AudioLame", album = "QA"),
            ),
        ).toList()

        val completed = events.filterIsInstance<EncodeEvent.Completed>().firstOrNull()
        assertNotNull("Expected Completed event", completed)
        assertTrue(mp3File.exists() && mp3File.length() > 10_000L)

        val outMeta = AudioMetadataExtractor.probe(context, AudioSource.FilePath(mp3File.absolutePath))
        assertEquals("audio/mpeg", outMeta.mimeType)
        assertEquals(44100, outMeta.sampleRate)
        assertTrue("Expected ~1200ms trimmed output, got ${outMeta.durationMs}ms", outMeta.durationMs in 900L..1600L)

        wavFile.delete()
        mp3File.delete()
    }

    @Test
    fun multiClipHeterogeneousSpliceToVbrMp3(): Unit = runBlocking {
        val wav1 = File(context.cacheDir, "test_splice_44k_stereo.wav")
        val wav2 = File(context.cacheDir, "test_splice_16k_mono.wav")
        val mp3Out = File(context.cacheDir, "out_spliced_vbr.mp3")

        writeSineWav(wav1, sampleRate = 44100, channels = 2, durationSec = 1.0, freqHz = 440.0)
        writeSineWav(wav2, sampleRate = 16000, channels = 1, durationSec = 1.0, freqHz = 880.0)

        val clip1 = AudioClip(
            source = AudioSource.FilePath(wav1.absolutePath),
            displayName = wav1.name,
            durationMs = 1000L,
            startMs = 0L,
            endMs = 1000L,
        )
        val clip2 = AudioClip(
            source = AudioSource.FilePath(wav2.absolutePath),
            displayName = wav2.name,
            durationMs = 1000L,
            startMs = 0L,
            endMs = 1000L,
        )

        val pipeline = AudioPipeline(context)
        val events = pipeline.exportMp3(
            clips = listOf(clip1, clip2),
            output = OutputTarget.FileTarget(mp3Out),
            config = ExportConfig(
                sampleRate = 44100,
                channelCount = 2,
                bitrateMode = BitrateMode.VBR,
                vbrQuality = 2,
            ),
        ).toList()

        assertTrue(events.any { it is EncodeEvent.Completed })
        assertTrue(mp3Out.exists() && mp3Out.length() > 10_000L)

        val outMeta = AudioMetadataExtractor.probe(context, AudioSource.FilePath(mp3Out.absolutePath))
        assertEquals("audio/mpeg", outMeta.mimeType)
        assertEquals(44100, outMeta.sampleRate)
        assertTrue("Expected ~2000ms spliced output, got ${outMeta.durationMs}ms", outMeta.durationMs in 1700L..2400L)

        wav1.delete()
        wav2.delete()
        mp3Out.delete()
    }

    @Test
    fun mixTwoTracksProducesValidMp3(): Unit = runBlocking {
        val wav1 = File(context.cacheDir, "mix_primary.wav")
        val wav2 = File(context.cacheDir, "mix_bg.wav")
        val mp3Out = File(context.cacheDir, "out_mixed.mp3")

        writeSineWav(wav1, sampleRate = 44100, channels = 2, durationSec = 1.2, freqHz = 440.0)
        writeSineWav(wav2, sampleRate = 22050, channels = 1, durationSec = 0.6, freqHz = 660.0)

        val pipeline = AudioPipeline(context)
        val events = pipeline.mixToMp3(
            primary = AudioClip(source = AudioSource.FilePath(wav1.absolutePath), displayName = "p", durationMs = 1200L),
            background = AudioClip(source = AudioSource.FilePath(wav2.absolutePath), displayName = "b", durationMs = 600L),
            backgroundVolume = 0.4f,
            output = OutputTarget.FileTarget(mp3Out),
        ).toList()

        assertTrue(events.any { it is EncodeEvent.Completed })
        assertTrue(mp3Out.exists() && mp3Out.length() > 8000L)

        wav1.delete()
        wav2.delete()
        mp3Out.delete()
    }

    @Test
    fun cancellationCleansUpOutputFile(): Unit = runBlocking {
        val wav = File(context.cacheDir, "cancel_test.wav")
        val mp3Out = File(context.cacheDir, "out_cancelled.mp3")
        writeSineWav(wav, sampleRate = 44100, channels = 2, durationSec = 5.0, freqHz = 440.0)

        val pipeline = AudioPipeline(context)
        var cancelled = false
        val job = launch {
            try {
                pipeline.exportMp3(
                    clips = listOf(AudioClip(source = AudioSource.FilePath(wav.absolutePath), displayName = "c", durationMs = 5000L)),
                    output = OutputTarget.FileTarget(mp3Out),
                ).collect { event ->
                    if (event is EncodeEvent.Progress && event.percent >= 5) {
                        throw CancellationException("User cancelled")
                    }
                }
            } catch (_: CancellationException) {
                cancelled = true
            }
        }
        job.join()
        assertTrue("Expected pipeline to cancel cleanly", cancelled)
        assertTrue("Partial output should be deleted on cancel", !mp3Out.exists())
        wav.delete()
    }

    private fun writeSineWav(file: File, sampleRate: Int, channels: Int, durationSec: Double, freqHz: Double) {
        val numFrames = (sampleRate * durationSec).toInt()
        val dataBytes = numFrames * channels * 2
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataBytes)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray())
            putInt(dataBytes)
        }
        FileOutputStream(file).use { out ->
            out.write(header.array())
            val buf = ByteBuffer.allocate(4096 * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            var frame = 0
            while (frame < numFrames) {
                buf.clear()
                val batch = minOf(4096, numFrames - frame)
                for (i in 0 until batch) {
                    val sample = (sin(2.0 * PI * freqHz * (frame + i) / sampleRate) * 20000.0).toInt().toShort()
                    for (c in 0 until channels) {
                        buf.putShort(sample)
                    }
                }
                out.write(buf.array(), 0, batch * channels * 2)
                frame += batch
            }
        }
    }
}
