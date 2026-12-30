// chatvoice-ipc.dll: JNI bridge to Windows named pipes for the Java 8 IPC client.
// Compiled against JDK 8 headers; works with Java 8..25 on Windows x64.
// All pipe handles are FILE_FLAG_OVERLAPPED. Reads block until data or pipe
// closure (never cancel a read on timeout: a concurrently completed read could
// otherwise lose bytes). Writes use a bounded timeout.

#include <jni.h>
#include <windows.h>

#include <chrono>
#include <cstdint>
#include <cstring>
#include <string>
#include <vector>

namespace {

using Clock = std::chrono::steady_clock;

std::string win32_message(DWORD code) {
    LPWSTR wide = nullptr;
    const DWORD flags = FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS;
    const DWORD n = FormatMessageW(flags, nullptr, code, MAKELANGID(LANG_ENGLISH, SUBLANG_ENGLISH_US),
                                   reinterpret_cast<LPWSTR>(&wide), 0, nullptr);
    std::string out;
    if (n > 0 && wide != nullptr) {
        const int need = WideCharToMultiByte(CP_UTF8, 0, wide, (int) n, nullptr, 0, nullptr, nullptr);
        if (need > 0) {
            out.resize((size_t) need);
            WideCharToMultiByte(CP_UTF8, 0, wide, (int) n, out.data(), need, nullptr, nullptr);
        }
        LocalFree(wide);
    }
    while (!out.empty() && (out.back() == '\r' || out.back() == '\n' || out.back() == ' ')) {
        out.pop_back();
    }
    char suffix[32];
    std::snprintf(suffix, sizeof(suffix), " (win32 %lu)", (unsigned long) code);
    return (out.empty() ? std::string("Windows error") : out) + suffix;
}

std::string jstring_to_utf8(JNIEnv * env, jstring jstr) {
    if (jstr == nullptr) {
        return std::string();
    }
    const jsize len = env->GetStringLength(jstr);
    const jchar * chars = env->GetStringChars(jstr, nullptr);
    if (chars == nullptr) {
        return std::string();
    }
    std::string out;
    for (jsize i = 0; i < len; i++) {
        const uint32_t cp = chars[i];
        if (cp < 0x80) {
            out.push_back((char) cp);
        } else if (cp < 0x800) {
            out.push_back((char) (0xC0 | (cp >> 6)));
            out.push_back((char) (0x80 | (cp & 0x3F)));
        } else {
            out.push_back((char) (0xE0 | (cp >> 12)));
            out.push_back((char) (0x80 | ((cp >> 6) & 0x3F)));
            out.push_back((char) (0x80 | (cp & 0x3F)));
        }
    }
    env->ReleaseStringChars(jstr, chars);
    return out;
}

std::wstring utf8_to_wide(const std::string & text) {
    if (text.empty()) {
        return std::wstring();
    }
    const int need = MultiByteToWideChar(CP_UTF8, 0, text.data(), (int) text.size(), nullptr, 0);
    if (need <= 0) {
        return std::wstring();
    }
    std::wstring out((size_t) need, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.data(), (int) text.size(), out.data(), need);
    return out;
}

void throw_io(JNIEnv * env, const std::string & message) {
    if (env->ExceptionCheck()) {
        return;
    }
    jclass cls = env->FindClass("java/io/IOException");
    if (cls == nullptr) {
        return;
    }
    env->ThrowNew(cls, message.c_str());
    env->DeleteLocalRef(cls);
}

bool is_closed_error(DWORD e) {
    return e == ERROR_BROKEN_PIPE || e == ERROR_OPERATION_ABORTED || e == ERROR_NO_DATA ||
           e == ERROR_PIPE_NOT_CONNECTED || e == ERROR_INVALID_HANDLE;
}

bool read_exact_bytes(HANDLE h, uint8_t * dst, size_t len, std::string & error) {
    size_t done = 0;
    while (done < len) {
        HANDLE event = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (event == nullptr) {
            error = "CreateEvent failed: " + win32_message(GetLastError());
            return false;
        }
        OVERLAPPED ov;
        std::memset(&ov, 0, sizeof(ov));
        ov.hEvent = event;
        const DWORD chunk = (DWORD) ((len - done) > (1u << 20) ? (1u << 20) : (len - done));
        BOOL ok = ReadFile(h, dst + done, chunk, nullptr, &ov);
        DWORD transferred = 0;
        if (!ok) {
            const DWORD e = GetLastError();
            if (e != ERROR_IO_PENDING) {
                CloseHandle(event);
                error = is_closed_error(e) ? "pipe closed by peer" : win32_message(e);
                return false;
            }
            const DWORD w = WaitForSingleObject(event, INFINITE);
            if (w != WAIT_OBJECT_0) {
                const DWORD we = GetLastError();
                CancelIoEx(h, &ov);
                CloseHandle(event);
                error = "WaitForSingleObject failed: " + win32_message(we);
                return false;
            }
            if (!GetOverlappedResult(h, &ov, &transferred, FALSE)) {
                const DWORD ge = GetLastError();
                CloseHandle(event);
                error = is_closed_error(ge) ? "pipe closed by peer" : win32_message(ge);
                return false;
            }
        } else {
            if (!GetOverlappedResult(h, &ov, &transferred, TRUE)) {
                const DWORD ge = GetLastError();
                CloseHandle(event);
                error = is_closed_error(ge) ? "pipe closed by peer" : win32_message(ge);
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

bool write_all_bytes(HANDLE h, const uint8_t * src, size_t len, int timeout_ms, std::string & error) {
    const auto deadline = Clock::now() + std::chrono::milliseconds(timeout_ms < 1 ? 1 : timeout_ms);
    size_t done = 0;
    while (done < len) {
        const auto remaining = std::chrono::duration_cast<std::chrono::milliseconds>(deadline - Clock::now()).count();
        if (remaining <= 0) {
            error = "pipe write timeout";
            return false;
        }
        HANDLE event = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        if (event == nullptr) {
            error = "CreateEvent failed: " + win32_message(GetLastError());
            return false;
        }
        OVERLAPPED ov;
        std::memset(&ov, 0, sizeof(ov));
        ov.hEvent = event;
        const DWORD chunk = (DWORD) ((len - done) > (1u << 20) ? (1u << 20) : (len - done));
        BOOL ok = WriteFile(h, src + done, chunk, nullptr, &ov);
        DWORD transferred = 0;
        if (!ok) {
            const DWORD e = GetLastError();
            if (e != ERROR_IO_PENDING) {
                CloseHandle(event);
                error = is_closed_error(e) ? "pipe closed by peer" : win32_message(e);
                return false;
            }
            const DWORD w = WaitForSingleObject(event, (DWORD) (remaining > 0x7FFFFFFF ? 0x7FFFFFFF : remaining));
            if (w == WAIT_TIMEOUT) {
                CancelIoEx(h, &ov);
                WaitForSingleObject(event, 5000);
                DWORD dummy = 0;
                GetOverlappedResult(h, &ov, &dummy, FALSE);
                CloseHandle(event);
                error = "pipe write timeout";
                return false;
            }
            if (w != WAIT_OBJECT_0) {
                const DWORD we = GetLastError();
                CancelIoEx(h, &ov);
                CloseHandle(event);
                error = "WaitForSingleObject failed: " + win32_message(we);
                return false;
            }
            if (!GetOverlappedResult(h, &ov, &transferred, FALSE)) {
                const DWORD ge = GetLastError();
                CloseHandle(event);
                error = is_closed_error(ge) ? "pipe closed by peer" : win32_message(ge);
                return false;
            }
        } else {
            if (!GetOverlappedResult(h, &ov, &transferred, TRUE)) {
                const DWORD ge = GetLastError();
                CloseHandle(event);
                error = is_closed_error(ge) ? "pipe closed by peer" : win32_message(ge);
                return false;
            }
        }
        CloseHandle(event);
        if (transferred == 0) {
            error = "WriteFile wrote zero bytes";
            return false;
        }
        done += transferred;
    }
    return true;
}

HANDLE handle_from_jlong(jlong value) {
    return reinterpret_cast<HANDLE>(static_cast<intptr_t>(value));
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_dev_chatvoice_ipc_NativePipe_nativeConnect(JNIEnv * env, jclass /*cls*/,
                                                                         jstring jpipe_name, jint timeout_ms) {
    const std::string name = jstring_to_utf8(env, jpipe_name);
    if (name.empty()) {
        throw_io(env, "pipe name is empty");
        return 0;
    }
    const std::wstring path = L"\\\\.\\pipe\\" + utf8_to_wide(name);
    const auto deadline = Clock::now() + std::chrono::milliseconds(timeout_ms < 1 ? 1 : timeout_ms);
    DWORD last_error = 0;
    for (;;) {
        HANDLE h = CreateFileW(path.c_str(), GENERIC_READ | GENERIC_WRITE, 0, nullptr, OPEN_EXISTING,
                               FILE_FLAG_OVERLAPPED, nullptr);
        if (h != INVALID_HANDLE_VALUE) {
            return (jlong) (intptr_t) h;
        }
        last_error = GetLastError();
        if (last_error != ERROR_FILE_NOT_FOUND && last_error != ERROR_PIPE_BUSY &&
            last_error != ERROR_SEM_TIMEOUT) {
            throw_io(env, "CreateFileW failed: " + win32_message(last_error));
            return 0;
        }
        if (Clock::now() >= deadline) {
            throw_io(env, "could not connect to pipe '" + name + "' within " + std::to_string((int) timeout_ms) +
                              " ms: " + win32_message(last_error));
            return 0;
        }
        Sleep(20);
    }
}

JNIEXPORT void JNICALL Java_dev_chatvoice_ipc_NativePipe_nativeReadExact(JNIEnv * env, jclass /*cls*/,
                                                                         jlong handle, jbyteArray buffer,
                                                                         jint offset, jint length) {
    if (handle == 0 || buffer == nullptr || offset < 0 || length < 0) {
        throw_io(env, "invalid arguments to nativeReadExact");
        return;
    }
    const jsize array_len = env->GetArrayLength(buffer);
    if (offset > array_len - length) {
        throw_io(env, "buffer range out of bounds");
        return;
    }
    if (length == 0) {
        return;
    }
    std::vector<uint8_t> tmp((size_t) length);
    std::string err;
    if (!read_exact_bytes(handle_from_jlong(handle), tmp.data(), tmp.size(), err)) {
        throw_io(env, err);
        return;
    }
    env->SetByteArrayRegion(buffer, offset, length, reinterpret_cast<const jbyte *>(tmp.data()));
}

JNIEXPORT void JNICALL Java_dev_chatvoice_ipc_NativePipe_nativeWriteAll(JNIEnv * env, jclass /*cls*/,
                                                                        jlong handle, jbyteArray data,
                                                                        jint offset, jint length,
                                                                        jint timeout_ms) {
    if (handle == 0 || data == nullptr || offset < 0 || length < 0) {
        throw_io(env, "invalid arguments to nativeWriteAll");
        return;
    }
    const jsize array_len = env->GetArrayLength(data);
    if (offset > array_len - length) {
        throw_io(env, "buffer range out of bounds");
        return;
    }
    if (length == 0) {
        return;
    }
    std::vector<uint8_t> tmp((size_t) length);
    env->GetByteArrayRegion(data, offset, length, reinterpret_cast<jbyte *>(tmp.data()));
    std::string err;
    if (!write_all_bytes(handle_from_jlong(handle), tmp.data(), tmp.size(), timeout_ms, err)) {
        throw_io(env, err);
    }
}

JNIEXPORT void JNICALL Java_dev_chatvoice_ipc_NativePipe_nativeClose(JNIEnv * env, jclass /*cls*/, jlong handle) {
    (void) env;
    HANDLE h = handle_from_jlong(handle);
    if (h != nullptr && h != INVALID_HANDLE_VALUE) {
        CancelIoEx(h, nullptr);
        CloseHandle(h);
    }
}

}  // extern "C"
