#include "win_pipe.h"

#include "logger.h"

#include <sddl.h>
#include <chrono>
#include <cstdio>
#include <vector>

namespace chv {

namespace {

using Clock = std::chrono::steady_clock;

bool is_valid_pipe_name(const std::string & name) {
    if (name.empty() || name.size() > 200) {
        return false;
    }
    for (unsigned char c : name) {
        const bool ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
                        c == '.' || c == '_' || c == '-';
        if (!ok) {
            return false;
        }
    }
    return true;
}

std::wstring utf8_to_wide(const std::string & text) {
    if (text.empty()) {
        return std::wstring();
    }
    int need = MultiByteToWideChar(CP_UTF8, 0, text.data(), (int) text.size(), nullptr, 0);
    if (need <= 0) {
        return std::wstring();
    }
    std::wstring out((size_t) need, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.data(), (int) text.size(), out.data(), need);
    return out;
}

// Builds an SDDL string granting full access on the pipe to the current user
// only (protected DACL). SYSTEM/Administrators are deliberately not added:
// the host is a per-user process and the pipe is a private same-session channel.
bool current_user_sddl(std::wstring & sddl, std::string & error) {
    HANDLE token = nullptr;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &token)) {
        error = "OpenProcessToken failed: " + win32_error_message(GetLastError());
        return false;
    }
    DWORD needed = 0;
    GetTokenInformation(token, TokenUser, nullptr, 0, &needed);
    if (needed == 0) {
        error = "GetTokenInformation(TokenUser) size failed: " + win32_error_message(GetLastError());
        CloseHandle(token);
        return false;
    }
    std::vector<uint8_t> buffer(needed);
    if (!GetTokenInformation(token, TokenUser, buffer.data(), needed, &needed)) {
        error = "GetTokenInformation(TokenUser) failed: " + win32_error_message(GetLastError());
        CloseHandle(token);
        return false;
    }
    CloseHandle(token);
    TOKEN_USER * user = reinterpret_cast<TOKEN_USER *>(buffer.data());
    LPWSTR sid_string = nullptr;
    if (!ConvertSidToStringSidW(user->User.Sid, &sid_string)) {
        error = "ConvertSidToStringSidW failed: " + win32_error_message(GetLastError());
        return false;
    }
    sddl = L"D:P(A;;GA;;;";
    sddl += sid_string;
    sddl += L")";
    LocalFree(sid_string);
    return true;
}

bool wait_io(HANDLE handle, OVERLAPPED & ov, HANDLE event, int timeout_ms, DWORD & transferred,
             bool & timed_out, std::string & error) {
    timed_out = false;
    const DWORD wait = WaitForSingleObject(event, (DWORD) (timeout_ms < 0 ? 0 : timeout_ms));
    if (wait == WAIT_TIMEOUT) {
        CancelIoEx(handle, &ov);
        WaitForSingleObject(event, 5000);
        DWORD dummy = 0;
        GetOverlappedResult(handle, &ov, &dummy, FALSE);
        timed_out = true;
        return false;
    }
    if (wait != WAIT_OBJECT_0) {
        error = "WaitForSingleObject failed: " + win32_error_message(GetLastError());
        return false;
    }
    transferred = 0;
    if (!GetOverlappedResult(handle, &ov, &transferred, FALSE)) {
        const DWORD e = GetLastError();
        if (e == ERROR_OPERATION_ABORTED) {
            timed_out = true;
            return false;
        }
        error = win32_error_message(e);
        return false;
    }
    return true;
}

bool overlapped_read_once(HANDLE handle, uint8_t * dst, size_t len, int timeout_ms, size_t & got,
                          std::string & error, bool & timed_out) {
    got = 0;
    timed_out = false;
    HANDLE event = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    if (event == nullptr) {
        error = "CreateEvent failed: " + win32_error_message(GetLastError());
        return false;
    }
    OVERLAPPED ov{};
    ov.hEvent = event;
    const DWORD to_read = (DWORD) (len > 1024 * 1024 ? 1024 * 1024 : len);
    BOOL ok = ReadFile(handle, dst, to_read, nullptr, &ov);
    if (ok) {
        DWORD transferred = 0;
        if (!GetOverlappedResult(handle, &ov, &transferred, TRUE)) {
            error = win32_error_message(GetLastError());
            CloseHandle(event);
            return false;
        }
        got = transferred;
        CloseHandle(event);
        return true;
    }
    const DWORD e = GetLastError();
    if (e == ERROR_IO_PENDING) {
        DWORD transferred = 0;
        const bool waited = wait_io(handle, ov, event, timeout_ms, transferred, timed_out, error);
        CloseHandle(event);
        if (waited) {
            got = transferred;
            return true;
        }
        return false;
    }
    error = win32_error_message(e);
    CloseHandle(event);
    return false;
}

bool overlapped_write_once(HANDLE handle, const uint8_t * src, size_t len, int timeout_ms, size_t & wrote,
                           std::string & error, bool & timed_out) {
    wrote = 0;
    timed_out = false;
    HANDLE event = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    if (event == nullptr) {
        error = "CreateEvent failed: " + win32_error_message(GetLastError());
        return false;
    }
    OVERLAPPED ov{};
    ov.hEvent = event;
    const DWORD to_write = (DWORD) (len > 1024 * 1024 ? 1024 * 1024 : len);
    BOOL ok = WriteFile(handle, src, to_write, nullptr, &ov);
    if (ok) {
        DWORD transferred = 0;
        if (!GetOverlappedResult(handle, &ov, &transferred, TRUE)) {
            error = win32_error_message(GetLastError());
            CloseHandle(event);
            return false;
        }
        wrote = transferred;
        CloseHandle(event);
        return true;
    }
    const DWORD e = GetLastError();
    if (e == ERROR_IO_PENDING) {
        DWORD transferred = 0;
        const bool waited = wait_io(handle, ov, event, timeout_ms, transferred, timed_out, error);
        CloseHandle(event);
        if (waited) {
            wrote = transferred;
            return true;
        }
        return false;
    }
    error = win32_error_message(e);
    CloseHandle(event);
    return false;
}

}  // namespace

std::string win32_error_message(DWORD code) {
    LPWSTR wide = nullptr;
    const DWORD flags = FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS;
    const DWORD n = FormatMessageW(flags, nullptr, code, MAKELANGID(LANG_ENGLISH, SUBLANG_ENGLISH_US), (LPWSTR) &wide,
                                   0, nullptr);
    std::string msg;
    if (n > 0 && wide != nullptr) {
        const int need = WideCharToMultiByte(CP_UTF8, 0, wide, (int) n, nullptr, 0, nullptr, nullptr);
        if (need > 0) {
            msg.resize((size_t) need);
            WideCharToMultiByte(CP_UTF8, 0, wide, (int) n, msg.data(), need, nullptr, nullptr);
        }
        LocalFree(wide);
    }
    while (!msg.empty() && (msg.back() == '\r' || msg.back() == '\n' || msg.back() == ' ')) {
        msg.pop_back();
    }
    char prefix[32];
    std::snprintf(prefix, sizeof(prefix), " (win32 %lu)", (unsigned long) code);
    return (msg.empty() ? std::string("Windows error") : msg) + prefix;
}

PipeStream::~PipeStream() { close(); }

void PipeStream::close() {
    if (handle_ != INVALID_HANDLE_VALUE) {
        CloseHandle(handle_);
        handle_ = INVALID_HANDLE_VALUE;
    }
}

bool PipeStream::create_server(const std::string & name, std::string & error) {
    close();
    if (!is_valid_pipe_name(name)) {
        error = "invalid pipe name (allowed: A-Z a-z 0-9 . _ -)";
        return false;
    }
    std::wstring sddl;
    if (!current_user_sddl(sddl, error)) {
        return false;
    }
    PSECURITY_DESCRIPTOR sd = nullptr;
    if (!ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl.c_str(), SDDL_REVISION_1, &sd, nullptr)) {
        error = "ConvertStringSecurityDescriptorToSecurityDescriptorW failed: " + win32_error_message(GetLastError());
        return false;
    }
    SECURITY_ATTRIBUTES sa{};
    sa.nLength = sizeof(sa);
    sa.lpSecurityDescriptor = sd;
    sa.bInheritHandle = FALSE;

    const std::wstring pipe_path = L"\\\\.\\pipe\\" + utf8_to_wide(name);
    const DWORD open_mode = PIPE_ACCESS_DUPLEX | FILE_FLAG_OVERLAPPED | FILE_FLAG_FIRST_PIPE_INSTANCE;
    const DWORD pipe_mode = PIPE_TYPE_BYTE | PIPE_READMODE_BYTE | PIPE_WAIT | PIPE_REJECT_REMOTE_CLIENTS;
    HANDLE h = CreateNamedPipeW(pipe_path.c_str(), open_mode, pipe_mode, 1, 256 * 1024, 256 * 1024, 0, &sa);
    LocalFree(sd);
    if (h == INVALID_HANDLE_VALUE) {
        error = "CreateNamedPipeW(" + name + ") failed: " + win32_error_message(GetLastError());
        return false;
    }
    handle_ = h;
    return true;
}

bool PipeStream::connect(const std::string & label, int timeout_ms, const std::function<bool()> & should_stop,
                         std::string & error) {
    if (handle_ == INVALID_HANDLE_VALUE) {
        error = label + ": pipe is not created";
        return false;
    }
    HANDLE event = CreateEventW(nullptr, TRUE, FALSE, nullptr);
    if (event == nullptr) {
        error = label + ": CreateEvent failed: " + win32_error_message(GetLastError());
        return false;
    }
    OVERLAPPED ov{};
    ov.hEvent = event;
    BOOL ok = ConnectNamedPipe(handle_, &ov);
    if (ok) {
        CloseHandle(event);
        return true;
    }
    DWORD e = GetLastError();
    if (e == ERROR_PIPE_CONNECTED) {
        CloseHandle(event);
        return true;
    }
    if (e != ERROR_IO_PENDING) {
        error = label + ": ConnectNamedPipe failed: " + win32_error_message(e);
        CloseHandle(event);
        return false;
    }
    const auto deadline = Clock::now() + std::chrono::milliseconds(timeout_ms);
    for (;;) {
        const DWORD remaining = (DWORD) std::chrono::duration_cast<std::chrono::milliseconds>(deadline - Clock::now()).count();
        if ((int) remaining <= 0) {
            CancelIoEx(handle_, &ov);
            WaitForSingleObject(event, 5000);
            error = label + ": client did not connect within " + std::to_string(timeout_ms) + " ms";
            CloseHandle(event);
            return false;
        }
        const DWORD wait = WaitForSingleObject(event, remaining > 250 ? 250 : remaining);
        if (wait == WAIT_OBJECT_0) {
            DWORD transferred = 0;
            if (!GetOverlappedResult(handle_, &ov, &transferred, FALSE)) {
                const DWORD ge = GetLastError();
                if (ge != ERROR_PIPE_CONNECTED) {
                    error = label + ": ConnectNamedPipe completion failed: " + win32_error_message(ge);
                    CloseHandle(event);
                    return false;
                }
            }
            CloseHandle(event);
            return true;
        }
        if (wait != WAIT_TIMEOUT) {
            error = label + ": WaitForSingleObject failed: " + win32_error_message(GetLastError());
            CloseHandle(event);
            return false;
        }
        if (should_stop && should_stop()) {
            CancelIoEx(handle_, &ov);
            WaitForSingleObject(event, 5000);
            error = label + ": stopped while waiting for client";
            CloseHandle(event);
            return false;
        }
    }
}

bool PipeStream::read_exact(uint8_t * dst, size_t len, int chunk_timeout_ms, int overall_timeout_ms,
                            const std::function<bool()> & should_stop, std::string & error, bool & stopped) {
    stopped = false;
    if (handle_ == INVALID_HANDLE_VALUE) {
        error = "pipe is not connected";
        return false;
    }
    const bool has_deadline = overall_timeout_ms > 0;
    const auto deadline = Clock::now() + std::chrono::milliseconds(has_deadline ? overall_timeout_ms : 0);
    const DWORD sliceMs = (DWORD) (chunk_timeout_ms > 0 ? chunk_timeout_ms : 250);
    size_t done = 0;
    while (done < len) {
        if (should_stop && should_stop()) {
            stopped = true;
            error = "stopped";
            return false;
        }
        if (has_deadline && Clock::now() >= deadline) {
            error = "pipe read timeout";
            return false;
        }
        HANDLE event = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (event == nullptr) {
            error = "CreateEvent failed: " + win32_error_message(GetLastError());
            return false;
        }
        OVERLAPPED ov{};
        ov.hEvent = event;
        const DWORD want = (DWORD) std::min<size_t>(len - done, 1024 * 1024);
        DWORD transferred = 0;
        BOOL ok = ReadFile(handle_, dst + done, want, nullptr, &ov);
        if (ok) {
            if (!GetOverlappedResult(handle_, &ov, &transferred, TRUE)) {
                error = win32_error_message(GetLastError());
                CloseHandle(event);
                return false;
            }
        } else {
            const DWORD readError = GetLastError();
            if (readError != ERROR_IO_PENDING) {
                error = win32_error_message(readError);
                CloseHandle(event);
                return false;
            }
            bool completed = false;
            for (;;) {
                DWORD waitMs = sliceMs;
                if (has_deadline) {
                    const auto remaining =
                        std::chrono::duration_cast<std::chrono::milliseconds>(deadline - Clock::now()).count();
                    if (remaining <= 0) {
                        CancelIoEx(handle_, &ov);
                        WaitForSingleObject(event, 5000);
                        DWORD dummy = 0;
                        GetOverlappedResult(handle_, &ov, &dummy, FALSE);
                        CloseHandle(event);
                        error = "pipe read timeout";
                        return false;
                    }
                    if ((DWORD) remaining < waitMs) {
                        waitMs = (DWORD) remaining;
                    }
                }
                const DWORD wait = WaitForSingleObject(event, waitMs);
                if (wait == WAIT_OBJECT_0) {
                    if (!GetOverlappedResult(handle_, &ov, &transferred, FALSE)) {
                        const DWORD ge = GetLastError();
                        error = ge == ERROR_OPERATION_ABORTED ? "pipe read cancelled"
                                                              : win32_error_message(ge);
                        CloseHandle(event);
                        return false;
                    }
                    completed = true;
                    break;
                }
                if (wait != WAIT_TIMEOUT) {
                    const DWORD we = GetLastError();
                    CancelIoEx(handle_, &ov);
                    WaitForSingleObject(event, 5000);
                    DWORD dummy = 0;
                    GetOverlappedResult(handle_, &ov, &dummy, FALSE);
                    CloseHandle(event);
                    error = "WaitForSingleObject failed: " + win32_error_message(we);
                    return false;
                }
                if (should_stop && should_stop()) {
                    CancelIoEx(handle_, &ov);
                    WaitForSingleObject(event, 5000);
                    DWORD dummy = 0;
                    GetOverlappedResult(handle_, &ov, &dummy, FALSE);
                    CloseHandle(event);
                    stopped = true;
                    error = "stopped";
                    return false;
                }
                // Timeout slice elapsed but the overall read is still pending:
                // keep waiting on the same OVERLAPPED operation (never cancel on a
                // polling slice, otherwise concurrently arrived bytes are lost).
            }
            if (!completed) {
                CloseHandle(event);
                return false;
            }
        }
        CloseHandle(event);
        if (transferred == 0) {
            error = "pipe closed by peer";
            return false;
        }
        done += transferred;
    }
    return true;
}

bool PipeStream::write_all(const uint8_t * src, size_t len, int timeout_ms, std::string & error) {
    if (handle_ == INVALID_HANDLE_VALUE) {
        error = "pipe is not connected";
        return false;
    }
    const auto deadline = Clock::now() + std::chrono::milliseconds(timeout_ms);
    size_t done = 0;
    while (done < len) {
        const int remaining = (int) std::chrono::duration_cast<std::chrono::milliseconds>(deadline - Clock::now()).count();
        if (remaining <= 0) {
            error = "pipe write timeout";
            return false;
        }
        size_t wrote = 0;
        bool timed_out = false;
        std::string io_error;
        if (!overlapped_write_once(handle_, src + done, len - done, remaining, wrote, io_error, timed_out)) {
            error = timed_out ? "pipe write timeout" : io_error;
            return false;
        }
        if (wrote == 0) {
            error = "pipe write returned zero bytes";
            return false;
        }
        done += wrote;
    }
    return true;
}

}  // namespace chv
