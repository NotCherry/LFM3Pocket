#include <jni.h>

#include <algorithm>
#include <cstddef>
#include <mutex>
#include <string>
#include <vector>

#if defined(HANAMI_TSTT)
#include "tstt.h"
#endif

namespace {

std::mutex g_tstt_mutex;
std::string g_tstt_last_error;

#if defined(HANAMI_TSTT)
tstt_model * g_tstt_model = nullptr;
#endif

jstring make_jstring(JNIEnv * env, const std::string & value) {
    if (!env) return nullptr;
    return env->NewStringUTF(value.c_str());
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_notcherry_lfm3pocket_TsttBridge_nativeProbe(JNIEnv *, jclass) {
#if defined(HANAMI_TSTT)
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_notcherry_lfm3pocket_TsttBridge_nativeLoad(JNIEnv * env, jclass, jstring modelPath, jint threads) {
#if !defined(HANAMI_TSTT)
    (void) env;
    (void) modelPath;
    (void) threads;
    std::lock_guard<std::mutex> lock(g_tstt_mutex);
    g_tstt_last_error = "tstt runtime is not available in this build";
    return -1;
#else
    if (!env || !modelPath) {
        std::lock_guard<std::mutex> lock(g_tstt_mutex);
        g_tstt_last_error = "tstt model path is missing";
        return -1;
    }
    const char * path = env->GetStringUTFChars(modelPath, nullptr);
    if (!path) {
        std::lock_guard<std::mutex> lock(g_tstt_mutex);
        g_tstt_last_error = "Could not read tstt model path";
        return -1;
    }
    std::string pathCopy(path);
    env->ReleaseStringUTFChars(modelPath, path);

    std::lock_guard<std::mutex> lock(g_tstt_mutex);
    if (g_tstt_model) {
        tstt_free(g_tstt_model);
        g_tstt_model = nullptr;
    }
    try {
        g_tstt_model = tstt_load(pathCopy.c_str());
    } catch (...) {
        g_tstt_model = nullptr;
        g_tstt_last_error = "Unexpected native exception while loading tstt model";
        return -1;
    }
    if (!g_tstt_model) {
        g_tstt_last_error = "Could not load tstt model (missing, corrupt, or unsupported format)";
        return -1;
    }
    if (threads > 1) {
        tstt_set_threads(g_tstt_model, static_cast<int>(threads));
    }
    g_tstt_last_error.clear();
    return 0;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_TsttBridge_nativeUnload(JNIEnv *, jclass) {
#if defined(HANAMI_TSTT)
    std::lock_guard<std::mutex> lock(g_tstt_mutex);
    if (g_tstt_model) {
        tstt_free(g_tstt_model);
        g_tstt_model = nullptr;
    }
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_TsttBridge_nativeLastError(JNIEnv * env, jclass) {
    std::lock_guard<std::mutex> lock(g_tstt_mutex);
    return make_jstring(env, g_tstt_last_error);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_TsttBridge_nativeTranscribe(JNIEnv * env, jclass,
                                                          jfloatArray pcmArray, jint samples) {
#if !defined(HANAMI_TSTT)
    (void) env;
    (void) pcmArray;
    (void) samples;
    std::lock_guard<std::mutex> lock(g_tstt_mutex);
    g_tstt_last_error = "tstt runtime is not available in this build";
    return nullptr;
#else
    if (!env || !pcmArray || samples <= 0) {
        std::lock_guard<std::mutex> lock(g_tstt_mutex);
        g_tstt_last_error = "No audio samples provided";
        return nullptr;
    }
    jsize len = env->GetArrayLength(pcmArray);
    if (len < samples) samples = len;
    if (samples <= 0) {
        std::lock_guard<std::mutex> lock(g_tstt_mutex);
        g_tstt_last_error = "No audio samples provided";
        return nullptr;
    }
    std::vector<float> pcm(static_cast<size_t>(samples));
    env->GetFloatArrayRegion(pcmArray, 0, samples, pcm.data());

    const size_t capacity = std::max<size_t>(65536, static_cast<size_t>(samples / 16000) * 4096 + 8192);
    std::vector<char> out(capacity, '\0');

    std::string result;
    int rc = -1;
    {
        std::lock_guard<std::mutex> lock(g_tstt_mutex);
        if (!g_tstt_model) {
            g_tstt_last_error = "tstt model is not loaded";
            return nullptr;
        }
        try {
            if (samples <= 16000 * 20) {
                rc = tstt_transcribe(g_tstt_model, pcm.data(), static_cast<int>(samples),
                                     out.data(), out.size());
            } else {
                rc = tstt_transcribe_chunked(g_tstt_model, pcm.data(), static_cast<int>(samples),
                                             20.0f, out.data(), out.size());
            }
        } catch (...) {
            g_tstt_last_error = "Unexpected native exception during tstt transcription";
            return nullptr;
        }
        if (rc < 0) {
            g_tstt_last_error = "tstt transcription failed";
            return nullptr;
        }
        out.back() = '\0';
        result.assign(out.data());
        g_tstt_last_error.clear();
    }
    return make_jstring(env, result);
#endif
}
