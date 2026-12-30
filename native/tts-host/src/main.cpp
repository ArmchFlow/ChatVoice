#include "host_app.h"
#include "logger.h"
#include "probe.h"

#include "qwen.h"

#include <windows.h>

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <string>
#include <vector>

namespace {

constexpr const char * kBuildBackend =
#if defined(GGML_USE_CUDA)
    "cuda"
#elif defined(GGML_USE_VULKAN)
    "vulkan"
#else
    "cpu"
#endif
    ;

std::string wide_to_utf8(const wchar_t * text) {
    if (text == nullptr || text[0] == L'\0') {
        return std::string();
    }
    const int len = (int) wcslen(text);
    const int need = WideCharToMultiByte(CP_UTF8, 0, text, len, nullptr, 0, nullptr, nullptr);
    if (need <= 0) {
        return std::string();
    }
    std::string out((size_t) need, '\0');
    WideCharToMultiByte(CP_UTF8, 0, text, len, out.data(), need, nullptr, nullptr);
    return out;
}

void print_usage() {
    std::printf(
        "chatvoice-tts-host %s (qwentts.cpp %s, ggml %s, qwen abi %d)\n"
        "\n"
        "Usage:\n"
        "  chatvoice-tts-host --version\n"
        "  chatvoice-tts-host --probe [--device auto|cuda|vulkan|cpu|DEVICE]\n"
        "  chatvoice-tts-host --serve --pipe-ctl NAME --pipe-audio NAME --token HEX\n"
        "        --talker PATH --tokenizer PATH [--device DEVICE] [--lang LANG]\n"
        "        [--warmup-text TEXT] [--log-file PATH] [--accept-timeout-ms N]\n"
        "        [--max-audio-queue-mb N] [--accent-dir PATH]\n"
        "        [--warmup-wait-voice-ms N]\n"
        "\n"
        "Serve mode creates both named pipes and waits for the client (default 15 s).\n"
        "Named pipes accept only the current user; the client must send HELLO with the token.\n",
        CHATVOICE_HOST_VERSION, CHATVOICE_QWENTTS_COMMIT, CHATVOICE_GGML_COMMIT, QT_ABI_VERSION);
}

struct Args {
    bool        help = false;
    bool        version = false;
    bool        probe = false;
    bool        serve = false;
    std::string device = "auto";
    std::string pipe_ctl;
    std::string pipe_audio;
    std::string token;
    std::string talker;
    std::string tokenizer;
    std::string lang = "russian";
    std::string warmup_text = "Привет! Как дела?";
    std::string log_file;
    std::string accent_dir;
    int         accept_timeout_ms = 15000;
    int         max_audio_queue_mb = 8;
    int         warmup_wait_voice_ms = 0;
};

bool parse_int(const std::string & s, int & out) {
    try {
        size_t pos = 0;
        const int v = std::stoi(s, &pos);
        if (pos != s.size()) {
            return false;
        }
        out = v;
        return true;
    } catch (...) {
        return false;
    }
}

}  // namespace

int wmain(int argc, wchar_t ** wargv) {
    std::vector<std::string> argv;
    argv.reserve((size_t) argc);
    for (int i = 0; i < argc; i++) {
        argv.push_back(wide_to_utf8(wargv[i]));
    }
    Args args;
    for (int i = 1; i < argc; i++) {
        const std::string & a = argv[(size_t) i];
        auto require_value = [&](std::string & target) -> bool {
            if (i + 1 >= argc) {
                std::fprintf(stderr, "chatvoice-tts-host: option %s requires a value\n", a.c_str());
                return false;
            }
            target = argv[(size_t) ++i];
            return true;
        };
        if (a == "--help" || a == "-h") {
            args.help = true;
        } else if (a == "--version") {
            args.version = true;
        } else if (a == "--probe") {
            args.probe = true;
        } else if (a == "--serve") {
            args.serve = true;
        } else if (a == "--device") {
            if (!require_value(args.device)) return 2;
        } else if (a == "--pipe-ctl") {
            if (!require_value(args.pipe_ctl)) return 2;
        } else if (a == "--pipe-audio") {
            if (!require_value(args.pipe_audio)) return 2;
        } else if (a == "--token") {
            if (!require_value(args.token)) return 2;
        } else if (a == "--talker") {
            if (!require_value(args.talker)) return 2;
        } else if (a == "--tokenizer") {
            if (!require_value(args.tokenizer)) return 2;
        } else if (a == "--lang") {
            if (!require_value(args.lang)) return 2;
        } else if (a == "--warmup-text") {
            if (!require_value(args.warmup_text)) return 2;
        } else if (a == "--log-file") {
            if (!require_value(args.log_file)) return 2;
        } else if (a == "--accent-dir") {
            if (!require_value(args.accent_dir)) return 2;
        } else if (a == "--accept-timeout-ms") {
            std::string v;
            if (!require_value(v) || !parse_int(v, args.accept_timeout_ms) || args.accept_timeout_ms < 1000 ||
                args.accept_timeout_ms > 600000) {
                std::fprintf(stderr, "chatvoice-tts-host: --accept-timeout-ms must be 1000..600000\n");
                return 2;
            }
        } else if (a == "--max-audio-queue-mb") {
            std::string v;
            if (!require_value(v) || !parse_int(v, args.max_audio_queue_mb) || args.max_audio_queue_mb < 1 ||
                args.max_audio_queue_mb > 256) {
                std::fprintf(stderr, "chatvoice-tts-host: --max-audio-queue-mb must be 1..256\n");
                return 2;
            }
        } else if (a == "--warmup-wait-voice-ms") {
            std::string v;
            if (!require_value(v) || !parse_int(v, args.warmup_wait_voice_ms) || args.warmup_wait_voice_ms < 0 ||
                args.warmup_wait_voice_ms > 60000) {
                std::fprintf(stderr, "chatvoice-tts-host: --warmup-wait-voice-ms must be 0..60000\n");
                return 2;
            }
        } else {
            std::fprintf(stderr, "chatvoice-tts-host: unknown option: %s\n", a.c_str());
            return 2;
        }
    }

    if (argc <= 1 || args.help) {
        print_usage();
        return argc <= 1 ? 2 : 0;
    }

    if (!args.log_file.empty()) {
        chv::Logger::instance().init(args.log_file);
    }
    chv::install_qt_log_bridge();

    if (args.version) {
        std::printf("chatvoice-tts-host %s (build backend: %s, qwentts.cpp %s, ggml %s, qwen abi %d, qwen lib %s)\n",
                    CHATVOICE_HOST_VERSION, kBuildBackend, CHATVOICE_QWENTTS_COMMIT, CHATVOICE_GGML_COMMIT,
                    QT_ABI_VERSION, qt_version());
        return 0;
    }

    if (args.probe) {
        chv::ProbeResult result = chv::run_probe(args.device.empty() ? "auto" : args.device, kBuildBackend);
        std::printf("%s\n", result.json.c_str());
        std::fflush(stdout);
        return result.ok ? 0 : 2;
    }

    if (args.serve) {
        chv::ServeOptions opts;
        opts.pipe_ctl = args.pipe_ctl;
        opts.pipe_audio = args.pipe_audio;
        opts.token = args.token;
        opts.device = args.device.empty() ? "auto" : args.device;
        opts.talker_path = args.talker;
        opts.tokenizer_path = args.tokenizer;
        opts.lang = args.lang;
        opts.warmup_text = args.warmup_text;
        opts.log_file = args.log_file;
        opts.accent_dir = args.accent_dir;
        opts.build_backend = kBuildBackend;
        opts.accept_timeout_ms = args.accept_timeout_ms;
        opts.max_audio_queue_mb = args.max_audio_queue_mb;
        opts.warmup_wait_voice_ms = args.warmup_wait_voice_ms;
        return chv::run_serve(opts);
    }

    std::fprintf(stderr, "chatvoice-tts-host: no mode selected (try --help)\n");
    return 2;
}
