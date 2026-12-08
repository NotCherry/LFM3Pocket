#pragma once

#include <cerrno>
#include <climits>
#include <cstddef>
#include <cstdio>
#include <string>

#if defined(__unix__) || defined(__linux__) || defined(__ANDROID__)
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#endif

namespace hanami::fdload {

/**
 * Parses a strict {@code /proc/self/fd/<N>} path into a non-negative file descriptor.
 * Returns -1 for any other path, negative values, trailing characters, or integer overflow.
 */
inline int parse_proc_self_fd(const std::string & path) {
    constexpr const char kPrefix[] = "/proc/self/fd/";
    constexpr std::size_t kPrefixLen = sizeof(kPrefix) - 1;
    if (path.size() <= kPrefixLen || path.compare(0, kPrefixLen, kPrefix) != 0) {
        return -1;
    }
    unsigned long long acc = 0;
    for (std::size_t i = kPrefixLen; i < path.size(); ++i) {
        const char c = path[i];
        if (c < '0' || c > '9') {
            return -1;
        }
        const unsigned digit = static_cast<unsigned>(c - '0');
        if (acc > (static_cast<unsigned long long>(INT_MAX) - digit) / 10ULL) {
            return -1;
        }
        acc = acc * 10ULL + digit;
    }
    return static_cast<int>(acc);
}

/**
 * Duplicates {@code src_fd} with {@code FD_CLOEXEC}, verifies {@code fstat} reports non-empty
 * size and the descriptor is seekable, and rewinds to offset 0. Returns -1 on failure.
 */
inline int dup_readable_fd(int src_fd) {
    if (src_fd < 0) {
        return -1;
    }
#if defined(__unix__) || defined(__linux__) || defined(__ANDROID__)
    int dup_fd = ::fcntl(src_fd, F_DUPFD_CLOEXEC, 0);
    if (dup_fd < 0) {
        return -1;
    }
    struct stat st{};
    if (::fstat(dup_fd, &st) != 0 || st.st_size <= 0) {
        ::close(dup_fd);
        return -1;
    }
    if (::lseek(dup_fd, 0, SEEK_SET) == static_cast<off_t>(-1)) {
        ::close(dup_fd);
        return -1;
    }
    return dup_fd;
#else
    return -1;
#endif
}

/** Probes whether a 1-byte {@code PROT_READ, MAP_SHARED} mapping succeeds on {@code fd}. */
inline bool probe_fd_mmap_readable(int fd) {
    if (fd < 0) {
        return false;
    }
#if defined(__unix__) || defined(__linux__) || defined(__ANDROID__)
    struct stat st{};
    if (::fstat(fd, &st) != 0 || st.st_size <= 0) {
        return false;
    }
    void * mapped = ::mmap(nullptr, 1, PROT_READ, MAP_SHARED, fd, 0);
    if (mapped == MAP_FAILED) {
        return false;
    }
    ::munmap(mapped, 1);
    return true;
#else
    return false;
#endif
}

/**
 * Duplicates {@code src_fd}, checks mmap capability, rewinds to offset 0, and wraps the new
 * descriptor in a read-only binary {@code FILE*}. Caller owns and must {@code std::fclose()} it.
 */
inline FILE * open_file_ptr_from_fd(int src_fd, bool & out_mmap_supported) {
    out_mmap_supported = false;
#if defined(__unix__) || defined(__linux__) || defined(__ANDROID__)
    int dup_fd = dup_readable_fd(src_fd);
    if (dup_fd < 0) {
        return nullptr;
    }
    out_mmap_supported = probe_fd_mmap_readable(dup_fd);
    if (::lseek(dup_fd, 0, SEEK_SET) == static_cast<off_t>(-1)) {
        ::close(dup_fd);
        return nullptr;
    }
    FILE * fp = ::fdopen(dup_fd, "rb");
    if (!fp) {
        ::close(dup_fd);
        return nullptr;
    }
    return fp;
#else
    (void) src_fd;
    return nullptr;
#endif
}

} // namespace hanami::fdload
