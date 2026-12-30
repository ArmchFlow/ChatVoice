#pragma once

#include <windows.h>

#include <cstdint>
#include <functional>
#include <string>

namespace chv {

std::string win32_error_message(DWORD code);

// Overlapped Win32 named pipe endpoint. A server endpoint creates the pipe
// with an owner-only DACL and waits for one local client. Separate reader and
// writer threads may use the same duplex handle concurrently (one direction
// each); overlapping operations on the same direction are not supported.
class PipeStream {
public:
    PipeStream() = default;
    ~PipeStream();
    PipeStream(const PipeStream &) = delete;
    PipeStream & operator=(const PipeStream &) = delete;

    // name is a bare pipe name ([A-Za-z0-9._-]+), prefixed with \\.\pipe\.
    bool create_server(const std::string & name, std::string & error);
    bool connect(const std::string & label, int timeout_ms, const std::function<bool()> & should_stop,
                 std::string & error);

    // Reads exactly len bytes. chunck_timeout_ms bounds each overlapped read so
    // an idle client does not prevent should_stop from being polled.
    bool read_exact(uint8_t * dst, size_t len, int chunk_timeout_ms, int overall_timeout_ms,
                    const std::function<bool()> & should_stop, std::string & error, bool & stopped);

    bool write_all(const uint8_t * src, size_t len, int timeout_ms, std::string & error);

    void close();
    bool valid() const { return handle_ != INVALID_HANDLE_VALUE; }
    HANDLE native_handle() const { return handle_; }

private:
    HANDLE handle_ = INVALID_HANDLE_VALUE;
};

}  // namespace chv
