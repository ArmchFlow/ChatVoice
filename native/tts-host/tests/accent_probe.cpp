#include "accent_engine.h"

#include <windows.h>

#include <cstdio>
#include <string>
#include <vector>

namespace chv {
void log_debug(const std::string & message) { (void) message; }
void log_info(const std::string & message) { std::fprintf(stderr, "[info] %s\n", message.c_str()); }
void log_warn(const std::string & message) { std::fprintf(stderr, "[warn] %s\n", message.c_str()); }
void log_error(const std::string & message) { std::fprintf(stderr, "[error] %s\n", message.c_str()); }
} // namespace chv

static std::string wide_to_utf8(const wchar_t * s) {
    if (!s || !*s) return std::string();
    int n = WideCharToMultiByte(CP_UTF8, 0, s, -1, nullptr, 0, nullptr, nullptr);
    if (n <= 1) return std::string();
    std::string out((size_t) (n - 1), '\0');
    WideCharToMultiByte(CP_UTF8, 0, s, -1, &out[0], n - 1, nullptr, nullptr);
    return out;
}

int wmain(int argc, wchar_t ** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "usage: accent_probe <accent-dir> < text > text\n");
        return 2;
    }
    std::string dir = wide_to_utf8(argv[1]);
    chv::AccentEngine engine;
    if (!engine.init(dir, 2)) {
        std::fprintf(stderr, "init failed: %s\n", engine.lastError().c_str());
        return 1;
    }
    std::string input;
    char buf[8192];
    size_t got;
    while ((got = std::fread(buf, 1, sizeof(buf), stdin)) > 0) input.append(buf, got);
    bool applied = false, changed = false;
    std::string out = engine.accentText(input, applied, changed);
    std::fwrite(out.data(), 1, out.size(), stdout);
    std::fprintf(stderr, "\n[probe] applied=%d changed=%d in=%zu out=%zu\n", applied ? 1 : 0, changed ? 1 : 0,
                 input.size(), out.size());
    return 0;
}
