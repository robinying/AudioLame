#include <jni.h>
#include <cstdio>
#include <string>
#include <vector>
#include <sys/stat.h>
#include "lamemp3/lame.h"

#define INBUFSIZE 4096
#define MP3BUFSIZE (int) (1.25 * INBUFSIZE) + 7200

namespace {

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

} // namespace

extern "C"
JNIEXPORT void JNICALL
Java_com_robin_audiolame_SimpleLame_convert(JNIEnv *env, jobject /* type */, jobject encoder,
                                            jstring jwav_, jstring jmp3_,
                                            jint inSampleRate, jint inChannel, jint outChannel,
                                            jint outSampleRate, jint outBitrate,
                                            jint quality) {
    if (encoder == nullptr || jwav_ == nullptr || jmp3_ == nullptr) {
        throwJavaException(env, "java/lang/IllegalArgumentException",
                           "encoder, jwav, and jmp3 must not be null");
        return;
    }
    if ((inChannel != 1 && inChannel != 2) || (outChannel != 1 && outChannel != 2)) {
        throwJavaException(env, "java/lang/IllegalArgumentException",
                           "inChannel and outChannel must be 1 or 2");
        return;
    }
    if (inSampleRate <= 0 || outSampleRate <= 0 || outBitrate <= 0) {
        throwJavaException(env, "java/lang/IllegalArgumentException",
                           "Sample rates and bitrate must be positive");
        return;
    }

    const char *jwav = env->GetStringUTFChars(jwav_, nullptr);
    const char *jmp3 = env->GetStringUTFChars(jmp3_, nullptr);
    if (jwav == nullptr || jmp3 == nullptr) {
        if (jwav != nullptr) env->ReleaseStringUTFChars(jwav_, jwav);
        if (jmp3 != nullptr) env->ReleaseStringUTFChars(jmp3_, jmp3);
        return;
    }

    jclass cls = env->GetObjectClass(encoder);
    if (cls == nullptr) {
        env->ReleaseStringUTFChars(jwav_, jwav);
        env->ReleaseStringUTFChars(jmp3_, jmp3);
        return;
    }
    jmethodID mid = env->GetMethodID(cls, "setProgress", "(JJ)V");
    env->DeleteLocalRef(cls);
    if (mid == nullptr) {
        env->ReleaseStringUTFChars(jwav_, jwav);
        env->ReleaseStringUTFChars(jmp3_, jmp3);
        return;
    }

    struct stat st {};
    jlong fileSize = (stat(jwav, &st) == 0 && st.st_size > 0) ? static_cast<jlong>(st.st_size) : 0;

    FILE *fwav = fopen(jwav, "rb");
    FILE *fmp3 = fopen(jmp3, "wb");
    if (fwav == nullptr || fmp3 == nullptr) {
        if (fwav != nullptr) fclose(fwav);
        if (fmp3 != nullptr) fclose(fmp3);
        env->ReleaseStringUTFChars(jwav_, jwav);
        env->ReleaseStringUTFChars(jmp3_, jmp3);
        throwJavaException(env, "java/io/IOException", "Failed to open PCM or MP3 file");
        return;
    }

    lame_t lameConvert = lame_init();
    if (lameConvert == nullptr) {
        fclose(fwav);
        fclose(fmp3);
        env->ReleaseStringUTFChars(jwav_, jwav);
        env->ReleaseStringUTFChars(jmp3_, jmp3);
        throwJavaException(env, "java/lang/IllegalStateException", "lame_init failed");
        return;
    }

    lame_set_in_samplerate(lameConvert, inSampleRate);
    lame_set_out_samplerate(lameConvert, outSampleRate);
    const int lameChannels = (inChannel == 2 || outChannel == 2) ? 2 : 1;
    lame_set_num_channels(lameConvert, lameChannels);
    if (outChannel == 1) {
        lame_set_mode(lameConvert, MONO);
    }
    lame_set_brate(lameConvert, outBitrate);
    lame_set_quality(lameConvert, quality);

    if (lame_init_params(lameConvert) < 0) {
        lame_close(lameConvert);
        fclose(fwav);
        fclose(fmp3);
        env->ReleaseStringUTFChars(jwav_, jwav);
        env->ReleaseStringUTFChars(jmp3_, jmp3);
        throwJavaException(env, "java/lang/IllegalArgumentException", "lame_init_params failed");
        return;
    }

    std::vector<short int> wavBuffer(static_cast<size_t>(INBUFSIZE) * static_cast<size_t>(inChannel));
    std::vector<unsigned char> mp3Buffer(MP3BUFSIZE);

    size_t read = 0;
    jlong total = 0;
    bool failed = false;
    const char *errorMessage = nullptr;

    do {
        read = fread(wavBuffer.data(),
                     sizeof(short int) * static_cast<size_t>(inChannel),
                     INBUFSIZE,
                     fwav);
        if (ferror(fwav)) {
            failed = true;
            errorMessage = "Failed reading PCM input file";
            break;
        }

        total += static_cast<jlong>(read) * static_cast<jlong>(sizeof(short int) * inChannel);
        env->CallVoidMethod(encoder, mid, fileSize, total);
        if (env->ExceptionCheck()) {
            failed = true;
            break;
        }

        int write = 0;
        if (read != 0) {
            if (inChannel == 2) {
                write = lame_encode_buffer_interleaved(
                        lameConvert,
                        wavBuffer.data(),
                        static_cast<int>(read),
                        mp3Buffer.data(),
                        MP3BUFSIZE);
            } else {
                write = lame_encode_buffer(
                        lameConvert,
                        wavBuffer.data(),
                        wavBuffer.data(),
                        static_cast<int>(read),
                        mp3Buffer.data(),
                        MP3BUFSIZE);
            }
        } else {
            write = lame_encode_flush(lameConvert, mp3Buffer.data(), MP3BUFSIZE);
        }

        if (write < 0) {
            failed = true;
            errorMessage = "LAME encoding failed";
            break;
        }
        if (write > 0) {
            size_t written = fwrite(mp3Buffer.data(),
                                    sizeof(unsigned char),
                                    static_cast<size_t>(write),
                                    fmp3);
            if (written != static_cast<size_t>(write) || ferror(fmp3)) {
                failed = true;
                errorMessage = "Failed writing MP3 output file";
                break;
            }
        }
    } while (read != 0);

    if (!failed) {
        lame_mp3_tags_fid(lameConvert, fmp3);
    }

    lame_close(lameConvert);
    fclose(fwav);
    fclose(fmp3);
    env->ReleaseStringUTFChars(jwav_, jwav);
    env->ReleaseStringUTFChars(jmp3_, jmp3);

    if (failed && !env->ExceptionCheck() && errorMessage != nullptr) {
        throwJavaException(env, "java/lang/RuntimeException", errorMessage);
    }
}
