#include "logger.h"

#include "qwen.h"

#include <chrono>
#include <ctime>

namespace chv {

const char * log_level_name(LogLevel level) {
    switch (level) {
        case LogLevel::Debug: return "DEBUG";
        case LogLevel::Info:  return "INFO";
        case LogLevel::Warn:  return "WARN";
        case LogLevel::Error: return "ERROR";
    }
    return "INFO";
}

Logger & Logger::instance() {
    static Logger logger;
    return logger;
}

void Logger::init(const std::string & file_path) {
    std::lock_guard<std::mutex> lock(mu_);
    if (file_ != nullptr) {
        std::fclose(file_);
        file_ = nullptr;
    }
    if (!file_path.empty()) {
        file_ = std::fopen(file_path.c_str(), "ab");
        if (file_ == nullptr) {
            std::fprintf(stderr, "[chatvoice-host] cannot open log file: %s\n", file_path.c_str());
        }
    }
    initialized_ = true;
}

static std::string format_timestamp() {
    using namespace std::chrono;
    const auto now = system_clock::now();
    const auto ms  = duration_cast<milliseconds>(now.time_since_epoch()) % 1000;
    const std::time_t tt = system_clock::to_time_t(now);
    std::tm tm_local{};
    localtime_s(&tm_local, &tt);
    char buf[64];
    std::snprintf(buf, sizeof(buf), "%04d-%02d-%02d %02d:%02d:%02d.%03d", tm_local.tm_year + 1900,
                  tm_local.tm_mon + 1, tm_local.tm_mday, tm_local.tm_hour, tm_local.tm_min, tm_local.tm_sec,
                  (int) ms.count());
    return std::string(buf);
}

void Logger::log(LogLevel level, const std::string & message) {
    std::lock_guard<std::mutex> lock(mu_);

    // Collapse immediate repeats (chatty backend loaders) into a counter.
    if (message == last_line_) {
        repeat_count_++;
        return;
    }
    if (repeat_count_ > 0) {
        char repeat_buf[96];
        std::snprintf(repeat_buf, sizeof(repeat_buf), "[previous message repeated %d more time(s)]", repeat_count_);
        const std::string line = format_timestamp() + " [" + log_level_name(LogLevel::Info) + "] " + repeat_buf + "\n";
        std::fwrite(line.data(), 1, line.size(), stderr);
        if (file_ != nullptr) {
            std::fwrite(line.data(), 1, line.size(), file_);
            std::fflush(file_);
        }
    }
    last_line_ = message;
    repeat_count_ = 0;

    const std::string line =
        format_timestamp() + " [" + log_level_name(level) + "] " + message + "\n";
    std::fwrite(line.data(), 1, line.size(), stderr);
    std::fflush(stderr);
    if (file_ != nullptr) {
        std::fwrite(line.data(), 1, line.size(), file_);
        std::fflush(file_);
    }
}

void log_debug(const std::string & message) { Logger::instance().debug(message); }
void log_info(const std::string & message) { Logger::instance().info(message); }
void log_warn(const std::string & message) { Logger::instance().warn(message); }
void log_error(const std::string & message) { Logger::instance().error(message); }

static void qt_log_callback(enum qt_log_level level, const char * msg, void * /*user_data*/) {
    if (msg == nullptr) {
        return;
    }
    std::string text(msg);
    // Some backend messages contain embedded newlines; keep one line per log entry.
    for (char & c : text) {
        if (c == '\r' || c == '\n') {
            c = ' ';
        }
    }
    LogLevel mapped = LogLevel::Info;
    if (level == QT_LOG_DEBUG) {
        mapped = LogLevel::Debug;
    } else if (level == QT_LOG_WARN) {
        mapped = LogLevel::Warn;
    } else if (level == QT_LOG_ERROR) {
        mapped = LogLevel::Error;
    }
    Logger::instance().log(mapped, text);
}

void install_qt_log_bridge() {
    qt_log_set(qt_log_callback, nullptr);
}

}  // namespace chv
