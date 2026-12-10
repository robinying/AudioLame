package com.robin.audiolame




object SimpleLame {
    /**
     * pcm文件转换mp3函数（输入输出声道数一致的兼容重载）
     */
    @JvmStatic
    fun convert(
        encoder: AudioEncoder?, jwav: String?, jmp3: String?,
        inSampleRate: Int, outChannel: Int, outSampleRate: Int, outBitrate: Int,
        quality: Int
    ) {
        convert(
            encoder, jwav, jmp3,
            inSampleRate, outChannel, outChannel,
            outSampleRate, outBitrate, quality
        )
    }

    /**
     * pcm文件转换mp3函数（支持区分输入与输出声道数）
     */
    external fun convert(
        encoder: AudioEncoder?, jwav: String?, jmp3: String?,
        inSampleRate: Int, inChannel: Int, outChannel: Int, outSampleRate: Int, outBitrate: Int,
        quality: Int
    )

    init {
        System.loadLibrary("audiolame")
    }
}