#include <jni.h>

#include <algorithm>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "cactus_runtime_lock.h"

#if defined(HANAMI_CACTUS_MIRAGE)
// Resolved from third_party/cactus/<abi>/ when scripts/fetch-cactus.sh has run.
#include "cactus.h"
#endif

namespace {

#if defined(HANAMI_CACTUS_MIRAGE)
// Generous for scene/objects/text JSON; mask bitmaps are opt-in and bounded by max_objects.
constexpr int kDescribeOutputCapacity = 8 * 1024 * 1024;
#endif

jstring make_jstring(JNIEnv * env, const std::string & value) {
    if (!env) return nullptr;
    return env->NewStringUTF(value.c_str());
}

std::string last_error_string_locked() {
#if defined(HANAMI_CACTUS_MIRAGE)
    const char * err = cactus_last_error();
    return err ? std::string(err) : std::string();
#else
    return "Cactus runtime is not available in this build";
#endif
}

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_notcherry_lfm3pocket_CactusMirageBridge_nativeProbe(JNIEnv *, jclass) {
#if defined(HANAMI_CACTUS_MIRAGE)
    return hanami::cactus_runtime_cpu_usable() ? JNI_TRUE : JNI_FALSE;
#else
    return JNI_FALSE;
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_notcherry_lfm3pocket_CactusMirageBridge_nativeLoad(
    JNIEnv * env, jclass, jbyteArray modelBytes) {
#if !defined(HANAMI_CACTUS_MIRAGE)
    (void) env;
    (void) modelBytes;
    return -1;
#else
    if (!env || !modelBytes) return -1;
    jsize len = env->GetArrayLength(modelBytes);
    if (len <= 0) return -1;
    std::vector<unsigned char> buffer(static_cast<size_t>(len));
    env->GetByteArrayRegion(modelBytes, 0, len, reinterpret_cast<jbyte *>(buffer.data()));
    std::lock_guard<std::mutex> lock(hanami::cactus_runtime_mutex());
    return cactus_load(buffer.data(), static_cast<unsigned long long>(buffer.size()));
#endif
}

extern "C" JNIEXPORT jint JNICALL
Java_com_notcherry_lfm3pocket_CactusMirageBridge_nativeModels(JNIEnv *, jclass) {
#if defined(HANAMI_CACTUS_MIRAGE)
    std::lock_guard<std::mutex> lock(hanami::cactus_runtime_mutex());
    return cactus_models();
#else
    return 0;
#endif
}

extern "C" JNIEXPORT void JNICALL
Java_com_notcherry_lfm3pocket_CactusMirageBridge_nativeSetThreads(
    JNIEnv *, jclass, jint threads) {
#if defined(HANAMI_CACTUS_MIRAGE)
    if (threads < 1) threads = 1;
    std::lock_guard<std::mutex> lock(hanami::cactus_runtime_mutex());
    cactus_set_threads(static_cast<int>(threads));
    hanami::cactus_record_threads(static_cast<int>(threads));
#else
    (void) threads;
#endif
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_CactusMirageBridge_nativeLastError(JNIEnv * env, jclass) {
    std::string message;
    {
        std::lock_guard<std::mutex> lock(hanami::cactus_runtime_mutex());
        message = last_error_string_locked();
    }
    return make_jstring(env, message);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_notcherry_lfm3pocket_CactusMirageBridge_nativeDescribe(
    JNIEnv * env, jclass, jobject rgbBuffer, jint width, jint height,
    jstring optionsJson, jstring language, jstring keywords, jint threads) {
#if !defined(HANAMI_CACTUS_MIRAGE)
    (void) env;
    (void) rgbBuffer;
    (void) width;
    (void) height;
    (void) optionsJson;
    (void) language;
    (void) keywords;
    (void) threads;
    return nullptr;
#else
    if (!env || !rgbBuffer || width <= 0 || height <= 0) return nullptr;
    const jlong expected =
        static_cast<jlong>(width) * static_cast<jlong>(height) * 3LL;
    if (expected <= 0) return nullptr;
    auto * rgb = static_cast<const unsigned char *>(
        env->GetDirectBufferAddress(rgbBuffer));
    const jlong capacity = env->GetDirectBufferCapacity(rgbBuffer);
    if (!rgb || capacity < expected) return nullptr;

    const char * options_chars =
        optionsJson ? env->GetStringUTFChars(optionsJson, nullptr) : nullptr;
    const char * lang_chars = language ? env->GetStringUTFChars(language, nullptr) : nullptr;
    const char * keys_chars = keywords ? env->GetStringUTFChars(keywords, nullptr) : nullptr;
    if ((optionsJson && !options_chars) || (language && !lang_chars) ||
        (keywords && !keys_chars)) {
        if (options_chars) env->ReleaseStringUTFChars(optionsJson, options_chars);
        if (lang_chars) env->ReleaseStringUTFChars(language, lang_chars);
        if (keys_chars) env->ReleaseStringUTFChars(keywords, keys_chars);
        return nullptr;
    }
    const char * options = options_chars ? options_chars : "{}";
    const char * lang = lang_chars ? lang_chars : "";
    const char * keys = keys_chars ? keys_chars : "";

    std::unique_ptr<char[]> out(new char[static_cast<size_t>(kDescribeOutputCapacity)]);
    out[0] = '\0';
    out[static_cast<size_t>(kDescribeOutputCapacity) - 1] = '\0';
    std::string result;
    int rc = -1;
    {
        std::lock_guard<std::mutex> lock(hanami::cactus_runtime_mutex());
        const int previous = hanami::cactus_previous_threads();
        const int applied = threads > 0 ? static_cast<int>(threads) : 1;
        cactus_set_threads(applied);
        hanami::cactus_record_threads(applied);
        try {
            rc = cactus_describe(
                rgb, static_cast<int>(width), static_cast<int>(height),
                options, lang, keys, out.get(), kDescribeOutputCapacity);
            if (rc >= 0) {
                // Like cactus_transcribe, success is rc >= 0 with a NUL-terminated
                // JSON record in out; rc is not documented as a byte length.
                out[static_cast<size_t>(kDescribeOutputCapacity) - 1] = '\0';
                result.assign(out.get());
            }
        } catch (...) {
            rc = -1;
        }
        // Restore the override tracked before this pass. 0 means "never set by
        // a bridge" and cactus_set_threads(0) semantics are undocumented, so
        // keep the applied value instead of guessing.
        if (previous > 0 && previous != applied) {
            cactus_set_threads(previous);
            hanami::cactus_record_threads(previous);
        }
    }

    if (options_chars) env->ReleaseStringUTFChars(optionsJson, options_chars);
    if (lang_chars) env->ReleaseStringUTFChars(language, lang_chars);
    if (keys_chars) env->ReleaseStringUTFChars(keywords, keys_chars);

    if (rc < 0) return nullptr;
    return make_jstring(env, result);
#endif
}
