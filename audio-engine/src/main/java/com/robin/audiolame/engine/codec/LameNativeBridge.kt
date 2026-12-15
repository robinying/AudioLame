package com.robin.audiolame.engine.codec

internal object LameNativeBridge {
    init {
        System.loadLibrary("audiolame")
    }

    external fun nativeGetVersion(): String

    external fun nativeInit(
        inSampleRate: Int,
        inChannels: Int,
        outSampleRate: Int,
        outChannels: Int,
        bitrateKbps: Int,
        vbrMode: Int,
        vbrQuality: Int,
        quality: Int,
        title: String,
        artist: String,
        album: String,
        year: String,
        comment: String,
    ): Long

    external fun nativeEncodeInterleaved(
        handle: Long,
        pcm: ShortArray,
        offsetShorts: Int,
        samplesPerChannel: Int,
        mp3Out: ByteArray,
    ): Int

    external fun nativeFlush(
        handle: Long,
        mp3Out: ByteArray,
    ): Int

    external fun nativeWriteVbrTag(
        handle: Long,
        filePath: String,
    ): Boolean

    external fun nativeClose(handle: Long)

    external fun nativeResamplerCreate(
        inRate: Int,
        inChannels: Int,
        outRate: Int,
        outChannels: Int,
    ): Long

    external fun nativeResamplerProcess(
        handle: Long,
        pcm: ShortArray,
        inFrames: Int,
        inChannels: Int,
    ): ShortArray

    external fun nativeResamplerRelease(handle: Long)
}
