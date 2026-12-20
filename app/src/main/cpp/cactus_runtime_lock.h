#ifndef HANAMI_CACTUS_RUNTIME_LOCK_H
#define HANAMI_CACTUS_RUNTIME_LOCK_H

#include <atomic>
#include <mutex>

#if defined(__ANDROID__) && defined(__aarch64__)
#include <sys/auxv.h>
#ifndef AT_HWCAP
#define AT_HWCAP 16
#endif
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1UL << 20)
#endif
#endif

namespace hanami {

/**
 * Process-wide Cactus C API lock shared by the Whistle and Mirage JNI bridges.
 * The inline function-local static is one object across translation units in
 * liblfm3pocket.so, so co-resident engines serialize every Cactus call.
 */
inline std::mutex &cactus_runtime_mutex() {
    static std::mutex mutex;
    return mutex;
}

/**
 * The Cactus runtime keeps one global thread override and exposes no getter.
 * JNI bridges record the last value they applied so a temporary override (for
 * example a Mirage describe pass) can restore the previous configuration.
 */
inline std::atomic<int> &cactus_tracked_threads() {
    static std::atomic<int> threads{0};
    return threads;
}

inline int cactus_previous_threads() {
    return cactus_tracked_threads().load(std::memory_order_relaxed);
}

inline void cactus_record_threads(int threads) {
    cactus_tracked_threads().store(threads, std::memory_order_relaxed);
}

/**
 * DOTPROD gate shared by both bridges: the pinned libcactus.a contains sdot
 * kernels, so on ARM64 Android the runtime is usable only with ASIMDDP
 * (docs/adr/0001-arm64-dotprod-and-kv-residency.md).
 */
inline bool cactus_runtime_cpu_usable() {
#if defined(__ANDROID__) && defined(__aarch64__)
    const unsigned long hwcap = getauxval(AT_HWCAP);
    return (hwcap & HWCAP_ASIMDDP) != 0;
#else
    return true;
#endif
}

} // namespace hanami

#endif
