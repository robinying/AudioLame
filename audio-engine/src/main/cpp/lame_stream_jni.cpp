#include <jni.h>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <vector>

#include "lamemp3/lame.h"
#include "pcm_processor.h"

namespace {

struct LameEncoderContext {
    lame_t lame = nullptr;
    int inChannels = 2;
    int outChannels = 2;
    int inSampleRate = 44100;
    int outSampleRate = 44100;
    std::vector<int16_t> pcmScratch;
    std::vector<unsigned char> mp3Scratch;

    ~LameEncoderContext() {
        if (lame != nullptr) {
            lame_close(lame);
            lame = nullptr;
        }
    }
};

struct ResamplerContext {
    std::unique_ptr<audiolame::PcmResampler> resampler;
    std::vector<int16_t> inBuf;
    std::vector<int16_t> outBuf;
};

void throwJavaException(JNIEnv *env, const char *className, const char *message) {
    if (env->ExceptionCheck()) {
        return;
    }
    jclass exClass = env->FindClass(className);
    if (exClass != nullptr) {
        env->ThrowNew(exClass, message);
        env->DeleteLocalRef(exClass);
    }
}

std::string jstringToStdString(JNIEnv *env, jstring jstr) {
    if (jstr == nullptr) return "";
    const char *chars = env->GetStringUTFChars(jstr, nullptr);
    if (chars == nullptr) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

} // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeGetVersion(
        JNIEnv *env,
        jobject /* thiz */) {
    return env->NewStringUTF(get_lame_version());
}

JNIEXPORT jlong JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeInit(
        JNIEnv *env,
        jobject /* thiz */,
        jint inSampleRate,
        jint inChannels,
        jint outSampleRate,
        jint outChannels,
        jint bitrateKbps,
        jint vbrMode,
        jint vbrQuality,
        jint quality,
        jstring title_,
        jstring artist_,
        jstring album_,
        jstring year_,
        jstring comment_) {
    if (inSampleRate <= 0 || outSampleRate <= 0 || bitrateKbps <= 0) {
        throwJavaException(env, "java/lang/IllegalArgumentException",
                           "Sample rates and bitrateKbps must be positive");
        return 0L;
    }
    if ((inChannels != 1 && inChannels != 2) || (outChannels != 1 && outChannels != 2)) {
        throwJavaException(env, "java/lang/IllegalArgumentException",
                           "inChannels and outChannels must be 1 or 2");
        return 0L;
    }
    if (quality < 0 || quality > 9) {
        throwJavaException(env, "java/lang/IllegalArgumentException",
                           "quality must be in range 0..9");
        return 0L;
    }

    auto ctx = std::make_unique<LameEncoderContext>();
    ctx->lame = lame_init();
    if (ctx->lame == nullptr) {
        throwJavaException(env, "java/lang/IllegalStateException", "lame_init failed");
        return 0L;
    }

    ctx->inChannels = inChannels;
    ctx->outChannels = outChannels;
    ctx->inSampleRate = inSampleRate;
    ctx->outSampleRate = outSampleRate;

    lame_set_in_samplerate(ctx->lame, inSampleRate);
    lame_set_out_samplerate(ctx->lame, outSampleRate);
    const int lameNumChannels = (inChannels == 2 || outChannels == 2) ? 2 : 1;
    lame_set_num_channels(ctx->lame, lameNumChannels);
    lame_set_mode(ctx->lame, outChannels == 1 ? MONO : JOINT_STEREO);
    lame_set_quality(ctx->lame, quality);

    // vbrMode: 0 = CBR, 1 = VBR (vbr_default), 2 = ABR
    if (vbrMode == 1) {
        lame_set_VBR(ctx->lame, vbr_default);
        const int clampedVbrQ = (vbrQuality < 0) ? 0 : (vbrQuality > 9 ? 9 : vbrQuality);
        lame_set_VBR_q(ctx->lame, clampedVbrQ);
    } else if (vbrMode == 2) {
        lame_set_VBR(ctx->lame, vbr_abr);
        lame_set_VBR_mean_bitrate_kbps(ctx->lame, bitrateKbps);
    } else {
        lame_set_VBR(ctx->lame, vbr_off);
        lame_set_brate(ctx->lame, bitrateKbps);
    }

    // Optional ID3v2 tags
    const std::string title = jstringToStdString(env, title_);
    const std::string artist = jstringToStdString(env, artist_);
    const std::string album = jstringToStdString(env, album_);
    const std::string year = jstringToStdString(env, year_);
    const std::string comment = jstringToStdString(env, comment_);

    if (!title.empty() || !artist.empty() || !album.empty() || !year.empty() || !comment.empty()) {
        id3tag_init(ctx->lame);
        id3tag_add_v2(ctx->lame);
        if (!title.empty()) id3tag_set_title(ctx->lame, title.c_str());
        if (!artist.empty()) id3tag_set_artist(ctx->lame, artist.c_str());
        if (!album.empty()) id3tag_set_album(ctx->lame, album.c_str());
        if (!year.empty()) id3tag_set_year(ctx->lame, year.c_str());
        if (!comment.empty()) id3tag_set_comment(ctx->lame, comment.c_str());
    }

    if (lame_init_params(ctx->lame) < 0) {
        throwJavaException(env, "java/lang/IllegalArgumentException", "lame_init_params failed");
        return 0L;
    }

    return reinterpret_cast<jlong>(ctx.release());
}

JNIEXPORT jint JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeEncodeInterleaved(
        JNIEnv *env,
        jobject /* thiz */,
        jlong handle,
        jshortArray pcmArray,
        jint offsetShorts,
        jint samplesPerChannel,
        jbyteArray mp3Out) {
    if (handle == 0L || pcmArray == nullptr || mp3Out == nullptr) {
        throwJavaException(env, "java/lang/IllegalArgumentException", "Invalid arguments to nativeEncodeInterleaved");
        return -1;
    }
    if (samplesPerChannel <= 0 || offsetShorts < 0) {
        return 0;
    }

    auto *ctx = reinterpret_cast<LameEncoderContext *>(handle);
    const jsize pcmLen = env->GetArrayLength(pcmArray);
    const jsize requiredShorts = static_cast<jsize>(samplesPerChannel) * ctx->inChannels;
    if (offsetShorts + requiredShorts > pcmLen) {
        throwJavaException(env, "java/lang/IndexOutOfBoundsException", "PCM slice exceeds array bounds");
        return -1;
    }

    const jsize mp3Cap = env->GetArrayLength(mp3Out);
    if (mp3Cap <= 0) {
        throwJavaException(env, "java/lang/IllegalArgumentException", "mp3Out buffer must not be empty");
        return -1;
    }

    ctx->pcmScratch.resize(static_cast<size_t>(requiredShorts));
    env->GetShortArrayRegion(pcmArray, offsetShorts, requiredShorts, ctx->pcmScratch.data());
    if (env->ExceptionCheck()) {
        return -1;
    }

    ctx->mp3Scratch.resize(static_cast<size_t>(mp3Cap));
    int written = 0;
    if (ctx->inChannels == 2) {
        written = lame_encode_buffer_interleaved(
                ctx->lame,
                ctx->pcmScratch.data(),
                samplesPerChannel,
                ctx->mp3Scratch.data(),
                mp3Cap);
    } else {
        written = lame_encode_buffer(
                ctx->lame,
                ctx->pcmScratch.data(),
                ctx->pcmScratch.data(),
                samplesPerChannel,
                ctx->mp3Scratch.data(),
                mp3Cap);
    }

    if (written < 0) {
        throwJavaException(env, "java/lang/RuntimeException", "LAME encoding failed");
        return written;
    }
    if (written > 0) {
        env->SetByteArrayRegion(mp3Out, 0, written, reinterpret_cast<const jbyte *>(ctx->mp3Scratch.data()));
    }
    return written;
}

JNIEXPORT jint JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeFlush(
        JNIEnv *env,
        jobject /* thiz */,
        jlong handle,
        jbyteArray mp3Out) {
    if (handle == 0L || mp3Out == nullptr) {
        return 0;
    }
    auto *ctx = reinterpret_cast<LameEncoderContext *>(handle);
    const jsize mp3Cap = env->GetArrayLength(mp3Out);
    if (mp3Cap <= 0) {
        return 0;
    }

    ctx->mp3Scratch.resize(static_cast<size_t>(mp3Cap));
    const int written = lame_encode_flush(ctx->lame, ctx->mp3Scratch.data(), mp3Cap);
    if (written < 0) {
        throwJavaException(env, "java/lang/RuntimeException", "LAME flush failed");
        return written;
    }
    if (written > 0) {
        env->SetByteArrayRegion(mp3Out, 0, written, reinterpret_cast<const jbyte *>(ctx->mp3Scratch.data()));
    }
    return written;
}

JNIEXPORT jboolean JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeWriteVbrTag(
        JNIEnv *env,
        jobject /* thiz */,
        jlong handle,
        jstring filePath_) {
    if (handle == 0L || filePath_ == nullptr) {
        return JNI_FALSE;
    }
    auto *ctx = reinterpret_cast<LameEncoderContext *>(handle);
    const std::string path = jstringToStdString(env, filePath_);
    if (path.empty()) {
        return JNI_FALSE;
    }
    FILE *fp = fopen(path.c_str(), "rb+");
    if (fp == nullptr) {
        return JNI_FALSE;
    }
    lame_mp3_tags_fid(ctx->lame, fp);
    fclose(fp);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeClose(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong handle) {
    if (handle != 0L) {
        auto *ctx = reinterpret_cast<LameEncoderContext *>(handle);
        delete ctx;
    }
}

// --- Native Resampler JNI ---

JNIEXPORT jlong JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeResamplerCreate(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jint inRate,
        jint inChannels,
        jint outRate,
        jint outChannels) {
    auto ctx = std::make_unique<ResamplerContext>();
    ctx->resampler = std::make_unique<audiolame::PcmResampler>(inRate, inChannels, outRate, outChannels);
    return reinterpret_cast<jlong>(ctx.release());
}

JNIEXPORT jshortArray JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeResamplerProcess(
        JNIEnv *env,
        jobject /* thiz */,
        jlong handle,
        jshortArray pcmArray,
        jint inFrames,
        jint inChannels) {
    if (handle == 0L || pcmArray == nullptr || inFrames <= 0 || inChannels <= 0) {
        return env->NewShortArray(0);
    }
    auto *ctx = reinterpret_cast<ResamplerContext *>(handle);
    const jsize requiredShorts = static_cast<jsize>(inFrames) * inChannels;
    if (requiredShorts > env->GetArrayLength(pcmArray)) {
        throwJavaException(env, "java/lang/IndexOutOfBoundsException", "Resampler input exceeds array bounds");
        return nullptr;
    }
    ctx->inBuf.resize(static_cast<size_t>(requiredShorts));
    env->GetShortArrayRegion(pcmArray, 0, requiredShorts, ctx->inBuf.data());
    if (env->ExceptionCheck()) {
        return nullptr;
    }

    ctx->resampler->process(ctx->inBuf.data(), inFrames, ctx->outBuf);
    const auto outLen = static_cast<jsize>(ctx->outBuf.size());
    jshortArray result = env->NewShortArray(outLen);
    if (result != nullptr && outLen > 0) {
        env->SetShortArrayRegion(result, 0, outLen, ctx->outBuf.data());
    }
    return result;
}

JNIEXPORT void JNICALL
Java_com_robin_audiolame_engine_codec_LameNativeBridge_nativeResamplerRelease(
        JNIEnv * /* env */,
        jobject /* thiz */,
        jlong handle) {
    if (handle != 0L) {
        auto *ctx = reinterpret_cast<ResamplerContext *>(handle);
        delete ctx;
    }
}

} // extern "C"
