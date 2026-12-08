#include "fd_model_loader.h"

#include <cerrno>
#include <climits>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <iostream>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

using namespace hanami::fdload;

namespace {

void fail(const std::string & msg) {
    std::cerr << "FAIL: " << msg << "\n";
    std::exit(1);
}

void test_parse_proc_self_fd() {
    if (parse_proc_self_fd("/proc/self/fd/0") != 0) fail("expected fd 0");
    if (parse_proc_self_fd("/proc/self/fd/179") != 179) fail("expected fd 179");
    if (parse_proc_self_fd("/proc/self/fd/" + std::to_string(INT_MAX)) != INT_MAX) {
        fail("expected INT_MAX fd");
    }
    if (parse_proc_self_fd("/proc/self/fd/" + std::to_string(static_cast<long long>(INT_MAX) + 1LL)) != -1) {
        fail("expected -1 on INT_MAX+1 overflow");
    }
    if (parse_proc_self_fd("/proc/self/fd/99999999999999999999") != -1) {
        fail("expected -1 on large overflow");
    }
    if (parse_proc_self_fd("/proc/self/fd/") != -1) fail("expected -1 on empty fd");
    if (parse_proc_self_fd("/proc/self/fd/-1") != -1) fail("expected -1 on negative fd");
    if (parse_proc_self_fd("/proc/self/fd/12a") != -1) fail("expected -1 on trailing char");
    if (parse_proc_self_fd("/proc/self/fd/12/extra") != -1) fail("expected -1 on path suffix");
    if (parse_proc_self_fd("/data/local/tmp/model.gguf") != -1) fail("expected -1 on regular path");
    if (parse_proc_self_fd("") != -1) fail("expected -1 on empty path");
}

void test_invalid_and_empty_descriptors() {
    if (dup_readable_fd(-1) != -1) fail("dup_readable_fd(-1) must fail");

    char empty_template[] = "/tmp/hanami_fd_empty_XXXXXX";
    int empty_fd = ::mkstemp(empty_template);
    if (empty_fd < 0) fail("mkstemp failed for empty file");
    if (dup_readable_fd(empty_fd) != -1) {
        ::close(empty_fd);
        ::unlink(empty_template);
        fail("dup_readable_fd on 0-byte file must fail");
    }
    ::close(empty_fd);
    ::unlink(empty_template);

    int pipe_fds[2] = {-1, -1};
    if (::pipe(pipe_fds) == 0) {
        if (dup_readable_fd(pipe_fds[0]) != -1) {
            ::close(pipe_fds[0]);
            ::close(pipe_fds[1]);
            fail("dup_readable_fd on non-seekable pipe must fail");
        }
        ::close(pipe_fds[0]);
        ::close(pipe_fds[1]);
    }
}

void test_unreopenable_fd_loads_and_reloads() {
    char path_template[] = "/tmp/hanami_fd_load_XXXXXX";
    int wfd = ::mkstemp(path_template);
    if (wfd < 0) fail("mkstemp failed");

    std::vector<unsigned char> payload(4096, 0x5A);
    const char header[] = "GGUF\x03\x00\x00\x00hanami-fd-test";
    std::memcpy(payload.data(), header, sizeof(header) - 1);
    ssize_t written = ::write(wfd, payload.data(), payload.size());
    ::close(wfd);
    if (written != static_cast<ssize_t>(payload.size())) {
        ::unlink(path_template);
        fail("write failed");
    }

    int rfd = ::open(path_template, O_RDONLY);
    if (rfd < 0) {
        ::unlink(path_template);
        fail("open O_RDONLY failed");
    }

    if (::chmod(path_template, 0) != 0) {
        ::close(rfd);
        ::unlink(path_template);
        fail("chmod 0000 failed");
    }

    // Cleanup guard: always restore mode before unlink.
    auto cleanup = [&]() {
        ::close(rfd);
        ::chmod(path_template, 0600);
        ::unlink(path_template);
    };

    const std::string proc_path = "/proc/self/fd/" + std::to_string(rfd);
    if (parse_proc_self_fd(proc_path) != rfd) {
        cleanup();
        fail("parse_proc_self_fd did not round-trip rfd");
    }

    // Negative control: reopening /proc/self/fd/<rfd> by path fails with EACCES under chmod 0000.
    if (::geteuid() != 0) {
        errno = 0;
        int reopened = ::open(proc_path.c_str(), O_RDONLY);
        if (reopened >= 0) {
            ::close(reopened);
            cleanup();
            fail("Expected EACCES when reopening chmod 0000 /proc/self/fd path");
        }
        if (errno != EACCES) {
            cleanup();
            fail(std::string("Expected errno == EACCES, got ") + std::strerror(errno));
        }
    }

    // Positive proof 1: mid-stream seek on source fd still yields FILE* at offset 0 with mmap support.
    if (::lseek(rfd, 7, SEEK_SET) == static_cast<off_t>(-1)) {
        cleanup();
        fail("lseek mid-stream failed");
    }
    bool mmap_ok = false;
    FILE * fp1 = open_file_ptr_from_fd(rfd, mmap_ok);
    if (!fp1) {
        cleanup();
        fail("open_file_ptr_from_fd failed on primary load");
    }
    if (!mmap_ok) {
        std::fclose(fp1);
        cleanup();
        fail("expected mmap_ok == true on regular chmod-0000 fd");
    }
    char buf1[sizeof(header) - 1] = {};
    if (std::fread(buf1, 1, sizeof(buf1), fp1) != sizeof(buf1)
            || std::memcmp(buf1, header, sizeof(buf1)) != 0) {
        std::fclose(fp1);
        cleanup();
        fail("fp1 did not read exact header from byte 0");
    }
    std::fclose(fp1);

    // Positive proof 2: retry (e.g. GPU->CPU fallback reload) after closing fp1 also succeeds from byte 0.
    bool mmap_ok2 = false;
    FILE * fp2 = open_file_ptr_from_fd(rfd, mmap_ok2);
    if (!fp2 || !mmap_ok2) {
        if (fp2) std::fclose(fp2);
        cleanup();
        fail("open_file_ptr_from_fd failed on fallback reload");
    }
    char buf2[sizeof(header) - 1] = {};
    if (std::fread(buf2, 1, sizeof(buf2), fp2) != sizeof(buf2)
            || std::memcmp(buf2, header, sizeof(buf2)) != 0) {
        std::fclose(fp2);
        cleanup();
        fail("fp2 did not read exact header from byte 0");
    }
    std::fclose(fp2);

    cleanup();
}

} // namespace

int main() {
    test_parse_proc_self_fd();
    test_invalid_and_empty_descriptors();
    test_unreopenable_fd_loads_and_reloads();
    std::cout << "fd_model_loader_test: PASSED\n";
    return 0;
}
