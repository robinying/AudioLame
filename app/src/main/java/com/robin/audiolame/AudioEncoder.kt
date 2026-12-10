package com.robin.audiolame

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlin.math.min

class AudioEncoder @JvmOverloads constructor(
    private val tempDir: File? = null
) {
    private val audioThread: HandlerThread = HandlerThread("AudioEncoder").apply { start() }
    private val audioHandler: Handler = Handler(audioThread.looper)

    @Volatile
    private var encoderListener: OnAudioEncoderListener? = null

    @Volatile
    private var released = false

    @Volatile
    private var decoderHolder: AudioHolderBean? = null

    fun setEncoderListener(encoderListener: OnAudioEncoderListener?) {
        this.encoderListener = encoderListener
    }

    fun start(path: String, list: List<AudioHolderBean>) {
        if (released) {
            encoderListener?.onError(IllegalStateException("AudioEncoder has been released"))
            return
        }
        audioHandler.post(Runnable { encoders(path, list) })
    }

    fun start(path: String, list: List<AudioHolderBean>, encoderListener: OnAudioEncoderListener?) {
        this.encoderListener = encoderListener
        start(path, list)
    }

    /**
     * 释放后台线程与回调监听，避免生命周期泄漏。
     */
    fun release() {
        released = true
        encoderListener = null
        audioHandler.removeCallbacksAndMessages(null)
        audioThread.quitSafely()
    }

    /**
     * 进行解码和拼接
     */
    private fun encoders(path: String, list: List<AudioHolderBean>) {
        val tempFiles = mutableListOf<File>()
        try {
            if (path.isBlank()) {
                throw IllegalArgumentException("Output path must not be blank")
            }
            if (list.isEmpty()) {
                throw IllegalArgumentException("Audio list must not be empty")
            }

            val outputFile = File(path)
            outputFile.parentFile?.mkdirs()
            if (outputFile.exists() && !outputFile.delete()) {
                throw IllegalStateException("Failed to delete existing output file: $path")
            }

            val workBaseDir = tempDir ?: outputFile.parentFile ?: File(System.getProperty("java.io.tmpdir") ?: ".")
            val workDir = File(workBaseDir, "audiolame_tmp").apply { mkdirs() }

            // 统一采样率，比特率和声道
            var bitRate: Int = list[0].bitRate
            var sampleRate: Int = list[0].sampleRate
            var channelCount: Int = list[0].channelCount
            if (list.size != 1) {
                for (holder in list) {
                    bitRate = min(bitRate, holder.bitRate)
                    sampleRate = min(sampleRate, holder.sampleRate)
                    channelCount = min(channelCount, holder.channelCount)
                }
                sampleRate = format(sampleRate, SampleRates)
                bitRate = if (sampleRate >= SampleRates[2]) {
                    format(bitRate, Mpeg1BitRates)
                } else if (sampleRate <= SampleRates[6]) {
                    format(bitRate, Mpeg25BitRates)
                } else {
                    format(bitRate, Mpeg2BitRates)
                }
            }

            val pcmFile = File(workDir, "encode_${System.nanoTime()}.pcm")
            tempFiles.add(pcmFile)
            val pcm = pcmFile.absolutePath

            val mp3s = ArrayList<String>(list.size)
            // 总时长，用来计算进度
            var duration: Long = 0
            for ((index, holder) in list.withIndex()) {
                val mp3: String
                if (list.size == 1) {
                    mp3 = path
                    decoderHolder = null
                } else {
                    decoderHolder = holder
                    val segFile = File(workDir, "seg_${index}_${System.nanoTime()}.mp3")
                    tempFiles.add(segFile)
                    mp3 = segFile.absolutePath
                }

                // 将音频解码成pcm文件
                duration += decoderPCM(holder, pcm)
                // 把pcm文件转成mp3
                val inChannels = if (holder.channelCount in 1..2) holder.channelCount else channelCount
                SimpleLame.convert(
                    this, pcm, mp3, holder.sampleRate,
                    inChannels, channelCount, sampleRate, bitRate,
                    1
                )
                mp3s.add(mp3)
            }

            // 只有一个音频就完成操作
            if (list.size == 1) {
                encoderListener?.onOver(path)
                return
            }

            decoderHolder = null
            if (pcmFile.exists()) {
                pcmFile.delete()
            }

            var total: Long = 0
            FileOutputStream(pcmFile).use { pcmos ->
                for (mp3 in mp3s) {
                    total += encoderMP3(mp3, pcmos, total, duration)
                }
                pcmos.flush()
            }

            // 把拼接后的pcm文件转成mp3
            SimpleLame.convert(
                this, pcm, path, sampleRate,
                channelCount, channelCount, sampleRate, bitRate,
                1
            )
            encoderListener?.onOver(path)
        } catch (e: Exception) {
            encoderListener?.onError(e)
        } finally {
            decoderHolder = null
            for (tempFile in tempFiles) {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            }
        }
    }

    /**
     * 将音频裁剪并解码为 PCM
     */
    private fun decoderPCM(holder: AudioHolderBean, pcm: String): Long {
        val sourceFile = holder.file
            ?: throw IllegalArgumentException("AudioHolderBean.file must not be null")
        val startTime = (holder.start * 1_000_000.0).toLong()
        val endTime = (holder.end * 1_000_000.0).toLong()
        if (startTime < 0L || endTime <= startTime) {
            throw IllegalArgumentException("Invalid time range: start=${holder.start}, end=${holder.end}")
        }
        val duration = endTime - startTime

        val pcmFile = File(pcm)
        pcmFile.parentFile?.mkdirs()
        if (pcmFile.exists()) {
            pcmFile.delete()
        }

        FileOutputStream(pcmFile).use { pcmos ->
            decodeAudioToPcm(
                sourcePath = sourceFile,
                pcmos = pcmos,
                seekToUs = startTime,
                endTimeUs = endTime
            ) { presentationTimeUs ->
                val listener = encoderListener
                if (listener != null && duration > 0L) {
                    val progress = ((presentationTimeUs - startTime) * 50 / duration)
                        .toInt()
                        .coerceIn(0, 50)
                    val currentHolder = decoderHolder
                    if (currentHolder == null) {
                        listener.onEncoder(progress)
                    } else {
                        listener.onDecoder(currentHolder, progress)
                    }
                }
            }
            pcmos.flush()
        }
        return duration
    }

    /**
     * mp3转pcm
     */
    private fun encoderMP3(mp3: String, pcmos: OutputStream, startTime: Long, duration: Long): Long {
        return decodeAudioToPcm(
            sourcePath = mp3,
            pcmos = pcmos,
            seekToUs = 0L,
            endTimeUs = Long.MAX_VALUE
        ) { presentationTimeUs ->
            val listener = encoderListener
            if (listener != null && duration > 0L) {
                val progress = ((presentationTimeUs + startTime) * 50 / duration)
                    .toInt()
                    .coerceIn(0, 50)
                listener.onEncoder(progress)
            }
        }
    }

    private fun decodeAudioToPcm(
        sourcePath: String,
        pcmos: OutputStream,
        seekToUs: Long,
        endTimeUs: Long,
        onProgress: (presentationTimeUs: Long) -> Unit
    ): Long {
        val audioExtractor = MediaExtractor()
        var audioDecoder: MediaCodec? = null
        var trackDurationUs = 0L
        try {
            audioExtractor.setDataSource(sourcePath)
            var selected = false
            for (i in 0 until audioExtractor.trackCount) {
                val format = audioExtractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME)
                if (mime != null && mime.startsWith(AUDIO)) {
                    if (format.containsKey(MediaFormat.KEY_DURATION)) {
                        trackDurationUs = format.getLong(MediaFormat.KEY_DURATION)
                    }
                    audioExtractor.selectTrack(i)
                    if (seekToUs > 0L) {
                        audioExtractor.seekTo(seekToUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    }
                    val decoder = MediaCodec.createDecoderByType(mime)
                    decoder.configure(format, null, null, 0)
                    decoder.start()
                    audioDecoder = decoder
                    selected = true
                    break
                }
            }
            if (!selected || audioDecoder == null) {
                throw IllegalStateException("No audio track found in $sourcePath")
            }

            val decoder = audioDecoder
            val info = MediaCodec.BufferInfo()
            var inputSawEos = false
            while (true) {
                if (!inputSawEos) {
                    inputSawEos = extractorInputBuffer(audioExtractor, decoder)
                }
                val outIndex = decoder.dequeueOutputBuffer(info, CODEC_TIMEOUT_US)
                if (outIndex >= 0) {
                    var reachedEndTime = false
                    try {
                        val data: ByteBuffer? = decoder.getOutputBuffer(outIndex)
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                            info.size = 0
                        }
                        if (info.size > 0 && data != null) {
                            val inRange = info.presentationTimeUs >= seekToUs && info.presentationTimeUs <= endTimeUs
                            if (inRange) {
                                data.position(info.offset)
                                data.limit(info.offset + info.size)
                                val bytes = ByteArray(info.size)
                                data.get(bytes)
                                pcmos.write(bytes)
                                onProgress(info.presentationTimeUs)
                            }
                        }
                        if (endTimeUs != Long.MAX_VALUE && info.presentationTimeUs >= endTimeUs) {
                            reachedEndTime = true
                        }
                    } finally {
                        decoder.releaseOutputBuffer(outIndex, false)
                    }
                    if (reachedEndTime || (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0)) {
                        break
                    }
                }
            }
        } finally {
            try {
                audioDecoder?.stop()
            } catch (_: Exception) {
            }
            try {
                audioDecoder?.release()
            } catch (_: Exception) {
            }
            try {
                audioExtractor.release()
            } catch (_: Exception) {
            }
        }
        return trackDurationUs
    }

    private fun extractorInputBuffer(mediaExtractor: MediaExtractor, mediaCodec: MediaCodec): Boolean {
        val inputIndex = mediaCodec.dequeueInputBuffer(CODEC_TIMEOUT_US)
        if (inputIndex < 0) {
            return false
        }
        val inputBuffer: ByteBuffer = mediaCodec.getInputBuffer(inputIndex) ?: return false
        val sampleTime = mediaExtractor.sampleTime
        val sampleSize = mediaExtractor.readSampleData(inputBuffer, 0)
        return if (sampleSize >= 0 && mediaExtractor.advance()) {
            mediaCodec.queueInputBuffer(inputIndex, 0, sampleSize, sampleTime, 0)
            false
        } else {
            val validSize = if (sampleSize > 0) sampleSize else 0
            val pts = if (sampleTime >= 0) sampleTime else 0L
            mediaCodec.queueInputBuffer(
                inputIndex,
                0,
                validSize,
                pts,
                MediaCodec.BUFFER_FLAG_END_OF_STREAM
            )
            true
        }
    }

    private fun format(f: Int, fs: IntArray): Int {
        if (fs.isEmpty()) return -1
        if (f >= fs[0]) {
            return fs[0]
        } else if (f <= fs[fs.size - 1]) {
            return fs[fs.size - 1]
        } else {
            for (i in 1 until fs.size) {
                if (f >= fs[i]) {
                    return fs[i]
                }
            }
        }
        return -1
    }

    /**
     * jni回调的进度条函数，进度条以解码占50，pcm转mp3占50
     */
    fun setProgress(size: Long, total: Long) {
        if (size <= 0L) return
        val listener = encoderListener ?: return
        val progress = (50 + (total * 50 / size).toInt()).coerceIn(50, 100)
        val currentHolder = decoderHolder
        if (currentHolder == null) {
            listener.onEncoder(progress)
        } else {
            listener.onDecoder(currentHolder, progress)
        }
    }

    interface OnAudioEncoderListener {
        fun onDecoder(decoderHolder: AudioHolderBean?, progress: Int)
        fun onEncoder(progress: Int)
        fun onOver(path: String?)
        fun onError(e: Exception) {}
    }

    companion object {
        private const val AUDIO = "audio/"
        private const val CODEC_TIMEOUT_US = 50_000L
        private val SampleRates = intArrayOf(48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000)
        private val Mpeg1BitRates = intArrayOf(320, 256, 224, 192, 160, 128, 112, 96, 80, 64, 56, 48, 40, 32)
        private val Mpeg2BitRates = intArrayOf(160, 144, 128, 112, 96, 80, 64, 56, 48, 40, 32, 24, 16, 8)
        private val Mpeg25BitRates = intArrayOf(64, 56, 48, 40, 32, 24, 16, 8)
    }
}
