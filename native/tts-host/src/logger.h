#pragma once

#include <cstdio>
#include <mutex>
#include <string>

namespace chv {

enum class LogLevel { Debug, Info, Warn, Error };

const char * log_level_name(LogLevel level);

class Logger {
public:
    static Logger & instance();

    // Empty path disables the file sink. Appends if the file exists.
    void init(const std::string & file_path);

    void log(LogLevel level, const std::string & message);

    void debug(const std::string & message) { log(LogLevel::Debug, message); }
    void info(const std::string & message) { log(LogLevel::Info, message); }
    void warn(const std::string & message) { log(LogLevel::Warn, message); }
    void error(const std::string & message) { log(LogLevel::Error, message); }

private:
    Logger() = default;

    std::mutex    mu_;
    std::FILE *   file_ = nullptr;
    std::string   last_line_;
    int           repeat_count_ = 0;
    bool          initialized_ = false;
};

// Convenience free functions.
void log_debug(const std::string & message);
void log_info(const std::string & message);
void log_warn(const std::string & message);
void log_error(const std::string & message);

// qwen.h qt_log_cb-compatible bridge: installs qt_log_set(log_qt_callback, nullptr).
void install_qt_log_bridge();

}  // namespace chv
