#pragma once

#include <string>

namespace chv {

struct ServeOptions {
    std::string pipe_ctl;
    std::string pipe_audio;
    std::string token;
    std::string device = "auto";
    std::string talker_path;
    std::string tokenizer_path;
    std::string lang = "russian";
    std::string warmup_text = "Привет! Как дела?";
    std::string log_file;
    std::string accent_dir;
    std::string build_backend = "cpu";
    int         accept_timeout_ms = 15000;
    int         max_audio_queue_mb = 8;
    int         warmup_wait_voice_ms = 0;
};

// Runs the Host in named-pipe serve mode. Returns process exit code.
// Returns only on an orderly shutdown; abrupt client disconnects may terminate
// the process after flushing logs so a blocked engine thread cannot hang exit.
int run_serve(const ServeOptions & options);

}  // namespace chv
