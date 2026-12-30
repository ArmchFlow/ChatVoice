#include "host_app.h"

#include "host_engine.h"
#include "json_writer.h"
#include "logger.h"
#include "protocol.h"
#include "voice_registry.h"
#include "win_pipe.h"

#include <windows.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <deque>
#include <functional>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace chv {

namespace {

int64_t epoch_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch())
        .count();
}

// Single-writer queue for the control pipe. All user/engine/heartbeat events
// enqueue JSON strings; the writer thread serializes frames with a bounded
// write timeout and flags connection failure so the main loop can exit.
class ControlWriter {
public:
    ~ControlWriter() {
        if (thread_.joinable()) {
            stop_now();
        }
    }

    void start(PipeStream * pipe) {
        pipe_ = pipe;
        {
            std::lock_guard<std::mutex> lock(mu_);
            queue_.clear();
            stop_ = false;
            failed_ = false;
            writing_ = false;
            error_.clear();
        }
        thread_ = std::thread(&ControlWriter::loop, this);
    }

    bool send(const std::string & json) {
        if (json.size() > kControlMaxJsonBytes) {
            return false;
        }
        {
            std::lock_guard<std::mutex> lock(mu_);
            if (stop_ || failed_) {
                return false;
            }
            if (queue_.size() >= 4096) {
                return false;
            }
            queue_.push_back(json);
        }
        cv_.notify_all();
        return true;
    }

    bool failed() const {
        std::lock_guard<std::mutex> lock(mu_);
        return failed_;
    }

    std::string error() const {
        std::lock_guard<std::mutex> lock(mu_);
        return error_;
    }

    void flush_and_stop(int timeout_ms) {
        {
            std::unique_lock<std::mutex> lock(mu_);
            cv_.wait_for(lock, std::chrono::milliseconds(timeout_ms),
                         [&] { return failed_ || (queue_.empty() && !writing_); });
            stop_ = true;
        }
        cv_.notify_all();
        if (thread_.joinable()) {
            thread_.join();
            thread_ = std::thread();
        }
    }

    void stop_now() {
        {
            std::lock_guard<std::mutex> lock(mu_);
            stop_ = true;
            queue_.clear();
        }
        cv_.notify_all();
        if (thread_.joinable()) {
            thread_.join();
            thread_ = std::thread();
        }
    }

private:
    void loop() {
        std::unique_lock<std::mutex> lock(mu_);
        for (;;) {
            cv_.wait(lock, [&] { return stop_ || !queue_.empty(); });
            if (queue_.empty()) {
                if (stop_) {
                    break;
                }
                continue;
            }
            std::string json = std::move(queue_.front());
            queue_.pop_front();
            writing_ = true;
            lock.unlock();
            std::string err;
            bool ok = false;
            if (pipe_ != nullptr) {
                const std::string frame = pack_control_frame(json);
                ok = pipe_->write_all(reinterpret_cast<const uint8_t *>(frame.data()), frame.size(), 3000, err);
            } else {
                err = "control pipe is not connected";
            }
            lock.lock();
            writing_ = false;
            if (!ok) {
                failed_ = true;
                stop_ = true;
                error_ = err;
                queue_.clear();
                log_error("control writer failed: " + err);
                cv_.notify_all();
                break;
            }
            cv_.notify_all();
        }
    }

    PipeStream *            pipe_ = nullptr;
    mutable std::mutex      mu_;
    std::condition_variable cv_;
    std::deque<std::string> queue_;
    bool                    stop_ = false;
    bool                    failed_ = false;
    bool                    writing_ = false;
    std::string             error_;
    std::thread             thread_;
};

bool read_control_message(PipeStream & pipe, int chunk_timeout_ms, int overall_timeout_ms,
                          const std::function<bool()> & should_stop, std::string & json_out, std::string & error) {
    uint8_t len_bytes[4];
    bool stopped = false;
    if (!pipe.read_exact(len_bytes, sizeof(len_bytes), chunk_timeout_ms, overall_timeout_ms, should_stop, error, stopped)) {
        return false;
    }
    uint32_t len = 0;
    if (!unpack_control_length(len_bytes, len)) {
        error = "invalid control frame length";
        return false;
    }
    std::string payload(len, '\0');
    if (!pipe.read_exact(reinterpret_cast<uint8_t *>(payload.data()), len, chunk_timeout_ms, overall_timeout_ms,
                         should_stop, error, stopped)) {
        return false;
    }
    json_out = std::move(payload);
    return true;
}

bool send_direct(PipeStream & pipe, const std::string & json, std::string & error) {
    const std::string frame = pack_control_frame(json);
    return pipe.write_all(reinterpret_cast<const uint8_t *>(frame.data()), frame.size(), 2000, error);
}

bool path_exists_file(const std::string & utf8_path) {
    if (utf8_path.empty()) {
        return false;
    }
    const int need = MultiByteToWideChar(CP_UTF8, 0, utf8_path.data(), (int) utf8_path.size(), nullptr, 0);
    if (need <= 0) {
        return false;
    }
    std::wstring wide((size_t) need, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, utf8_path.data(), (int) utf8_path.size(), wide.data(), need);
    const DWORD attrs = GetFileAttributesW(wide.c_str());
    return attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

std::string make_error_json(uint64_t id, const std::string & code, const std::string & message) {
    JsonOut j;
    j.integer("v", 1).str("type", "ERROR").str("code", code).str("message", message);
    if (id != 0) {
        j.u64("id", id);
    }
    j.boolean("fatal", false);
    return j.dump();
}

bool validate_token(const std::string & token) {
    if (token.size() < 16 || token.size() > 256) {
        return false;
    }
    for (unsigned char c : token) {
        const bool hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
        if (!hex) {
            return false;
        }
    }
    return true;
}

}  // namespace

int run_serve(const ServeOptions & options) {
    if (!validate_token(options.token)) {
        log_error("serve: --token must be 16..256 hex characters");
        return 2;
    }
    if (options.talker_path.empty() || options.tokenizer_path.empty()) {
        log_error("serve: --talker and --tokenizer are required");
        return 2;
    }
    if (!path_exists_file(options.talker_path)) {
        log_error("serve: talker model not found: " + options.talker_path);
        return 2;
    }
    if (!path_exists_file(options.tokenizer_path)) {
        log_error("serve: tokenizer model not found: " + options.tokenizer_path);
        return 2;
    }
    if (options.max_audio_queue_mb < 1 || options.max_audio_queue_mb > 256) {
        log_error("serve: --max-audio-queue-mb must be in 1..256");
        return 2;
    }

    PipeStream ctl_pipe;
    PipeStream audio_pipe;
    std::string err;
    if (!ctl_pipe.create_server(options.pipe_ctl, err)) {
        log_error("serve: control pipe: " + err);
        return 2;
    }
    if (!audio_pipe.create_server(options.pipe_audio, err)) {
        log_error("serve: audio pipe: " + err);
        return 2;
    }
    log_info("host ready: waiting for client on pipes '" + options.pipe_ctl + "' and '" + options.pipe_audio +
             "' (timeout " + std::to_string(options.accept_timeout_ms) + " ms)");

    const std::function<bool()> no_stop = [] { return false; };
    if (!ctl_pipe.connect("control", options.accept_timeout_ms, no_stop, err)) {
        log_error("serve: " + err);
        return 2;
    }
    log_info("client connected to control pipe");
    if (!audio_pipe.connect("audio", options.accept_timeout_ms, no_stop, err)) {
        log_error("serve: " + err);
        return 2;
    }
    log_info("client connected to audio pipe");

    // Handshake: protocol version + session token before any engine work.
    std::string hello_json;
    if (!read_control_message(ctl_pipe, 250, options.accept_timeout_ms, no_stop, hello_json, err)) {
        log_error("serve: failed to read HELLO: " + err);
        return 3;
    }
    JsonDoc hello;
    std::string parse_err;
    if (!hello.parse(hello_json, parse_err)) {
        send_direct(ctl_pipe, make_error_json(0, "INVALID_JSON", parse_err), err);
        log_error("serve: HELLO parse error: " + parse_err);
        return 3;
    }
    yyjson_val * hroot = hello.root();
    int64_t hver = 0;
    if (!json_i64(hroot, "v", hver) || hver != (int64_t) kProtocolVersion) {
        send_direct(ctl_pipe, make_error_json(0, "PROTOCOL_UNSUPPORTED", "Unsupported protocol version; host speaks v1."), err);
        log_error("serve: unsupported protocol version in HELLO");
        return 3;
    }
    int64_t hproto = (int64_t) kProtocolVersion;
    if (json_i64(hroot, "protocol", hproto) && hproto != (int64_t) kProtocolVersion) {
        send_direct(ctl_pipe, make_error_json(0, "PROTOCOL_UNSUPPORTED", "Client and host protocol versions differ."), err);
        log_error("serve: client protocol version mismatch");
        return 3;
    }
    const std::string htype = json_string(hroot, "type");
    if (htype != "HELLO") {
        send_direct(ctl_pipe, make_error_json(0, "INVALID_HELLO", "First message must be HELLO."), err);
        log_error("serve: first message was not HELLO");
        return 3;
    }
    bool token_present = false;
    const std::string token = json_string(hroot, "token", "", &token_present);
    if (!token_present || !constant_time_equal(token, options.token)) {
        send_direct(ctl_pipe, make_error_json(0, "AUTH_FAILED", "Session token mismatch."), err);
        log_error("serve: session token mismatch");
        return 3;
    }
    log_info("HELLO accepted (client=" + json_string(hroot, "client", "unknown") + ")");

    ControlWriter control;
    control.start(&ctl_pipe);

    AudioSender audio;
    audio.start(&audio_pipe, (size_t) options.max_audio_queue_mb * 1024 * 1024);

    VoiceRegistry registry;
    EngineConfig cfg;
    cfg.talker_path = options.talker_path;
    cfg.tokenizer_path = options.tokenizer_path;
    cfg.device = options.device.empty() ? "auto" : options.device;
    cfg.default_lang = options.lang.empty() ? "russian" : options.lang;
    cfg.warmup_text = options.warmup_text.empty() ? "Привет! Как дела?" : options.warmup_text;
    cfg.max_audio_queue_mb = options.max_audio_queue_mb;
    cfg.accent_dir = options.accent_dir;
    cfg.build_backend = options.build_backend.empty() ? "cpu" : options.build_backend;
    cfg.warmup_voice_wait_ms = options.warmup_wait_voice_ms;

    HostEngine engine(cfg, &registry, &audio, [&control](const std::string & json) { return control.send(json); });

    {
        JsonOut j;
        j.integer("v", 1).str("type", "HOST_READY").str("hostVersion", CHATVOICE_HOST_VERSION)
            .integer("protocol", (int) kProtocolVersion).str("buildBackend", cfg.build_backend).str("device", cfg.device);
        control.send(j.dump());
    }
    engine.start();

    std::atomic<bool> heartbeat_stop{false};
    std::mutex hb_mu;
    std::condition_variable hb_cv;
    std::thread heartbeat([&] {
        std::unique_lock<std::mutex> lock(hb_mu);
        for (;;) {
            if (hb_cv.wait_for(lock, std::chrono::seconds(2), [&] { return heartbeat_stop.load(); })) {
                break;
            }
            lock.unlock();
            JsonOut j;
            j.integer("v", 1).str("type", "HEARTBEAT").str("state", engine_state_name(engine.state())).i64("ts", epoch_ms());
            control.send(j.dump());
            lock.lock();
        }
    });

    const std::function<bool()> read_should_stop = [&] {
        return control.failed() || audio.failed();
    };

    bool shutdown_requested = false;
    bool abrupt = false;
    while (!shutdown_requested) {
        if (read_should_stop()) {
            abrupt = true;
            break;
        }
        std::string payload;
        std::string read_err;
        if (!read_control_message(ctl_pipe, 250, 0, read_should_stop, payload, read_err)) {
            if (control.failed() || audio.failed()) {
                log_error("connection failed: " + (control.failed() ? control.error() : audio.last_error()));
            } else {
                log_error("control read failed: " + read_err);
            }
            abrupt = true;
            break;
        }
        JsonDoc doc;
        std::string p_err;
        if (!doc.parse(payload, p_err)) {
            control.send(make_error_json(0, "INVALID_JSON", p_err));
            continue;
        }
        yyjson_val * root = doc.root();
        const std::string type = json_string(root, "type");
        if (type == "SHUTDOWN") {
            shutdown_requested = true;
            continue;
        }
        if (type == "PING") {
            uint64_t id = 0;
            json_u64(root, "id", id);
            JsonOut j;
            j.integer("v", 1).str("type", "PONG");
            if (id != 0) {
                j.u64("id", id);
            }
            j.i64("ts", epoch_ms());
            control.send(j.dump());
            continue;
        }
        int64_t ver = 0;
        if (!json_i64(root, "v", ver) || ver != (int64_t) kProtocolVersion) {
            control.send(make_error_json(0, "PROTOCOL_UNSUPPORTED", "Unsupported protocol version."));
            continue;
        }
        uint64_t id = 0;
        if (!json_u64(root, "id", id) || id == 0) {
            control.send(make_error_json(0, "INVALID_REQUEST", "Field 'id' must be a non-zero unsigned integer."));
            continue;
        }
        if (type == "SYNTHESIZE") {
            bool text_present = false;
            const std::string text = json_string(root, "text", "", &text_present);
            if (!text_present) {
                control.send(make_error_json(id, "INVALID_REQUEST", "Field 'text' is required."));
                continue;
            }
            SynthRequest req;
            req.id = id;
            req.text = text;
            req.voice_id = json_string(root, "voice", "");
            req.lang = json_string(root, "lang", "");
            req.buffer = false;
            if (json_bool(root, "buffer", req.buffer)) {
                // parsed
            }
            int64_t seed = 0;
            if (json_i64(root, "seed", seed)) {
                req.seed = seed;
                req.has_seed = true;
            }
            const SubmitOutcome outcome = engine.submit_synth(req);
            if (!outcome.ok) {
                control.send(make_error_json(id, outcome.code, outcome.message));
            }
            continue;
        }
        if (type == "CANCEL_REQUEST") {
            uint64_t target = 0;
            if (!json_u64(root, "target", target) || target == 0) {
                control.send(make_error_json(id, "INVALID_REQUEST", "Field 'target' must be a non-zero request id."));
                continue;
            }
            std::string code;
            std::string msg;
            if (!engine.cancel_request(target, code, msg)) {
                control.send(make_error_json(id, code, msg));
            }
            continue;
        }
        if (type == "VOICE_REGISTER") {
            bool spk_present = false, rvq_present = false, txt_present = false;
            const std::string voice_id = json_string(root, "voiceId", "");
            const std::string spk_b64 = json_string(root, "spkBase64", "", &spk_present);
            const std::string rvq_b64 = json_string(root, "rvqBase64", "", &rvq_present);
            const std::string ref_text = json_string(root, "refText", "", &txt_present);
            if (voice_id.empty() || !spk_present || !rvq_present || !txt_present) {
                control.send(make_error_json(id, "INVALID_REQUEST", "Fields voiceId, spkBase64, rvqBase64 and refText are required."));
                continue;
            }
            const int codebooks = engine.codebook_count();
            if (codebooks <= 0) {
                control.send(make_error_json(id, "ENGINE_NOT_READY", "Model is not loaded yet."));
                continue;
            }
            int64_t declared_frames = 0;
            if (!json_i64(root, "frames", declared_frames)) {
                declared_frames = 0;
            }
            const std::string display_name = json_string(root, "displayName", "");
            VoiceRegisterOutcome outcome = registry.register_voice(
                voice_id, spk_b64, rvq_b64, (int) declared_frames, ref_text, display_name, codebooks);
            if (!outcome.ok) {
                control.send(make_error_json(id, outcome.error_code, outcome.error_message));
                continue;
            }
            JsonOut j;
            j.integer("v", 1).str("type", "VOICE_REGISTERED").u64("id", id).str("voiceId", voice_id)
                .integer("frames", outcome.frames).integer("numCodebooks", outcome.num_codebooks)
                .boolean("becameDefault", outcome.became_default);
            control.send(j.dump());
            log_info("voice registered: " + voice_id + " frames=" + std::to_string(outcome.frames) +
                     (outcome.became_default ? " (default)" : ""));
            continue;
        }
        if (type == "SET_VOICE") {
            const std::string voice_id = json_string(root, "voice", "");
            std::string code;
            std::string msg;
            if (!registry.set_default(voice_id, code, msg)) {
                control.send(make_error_json(id, code, msg));
                continue;
            }
            JsonOut j;
            j.integer("v", 1).str("type", "VOICE_SET_RESULT").u64("id", id);
            const std::string def = registry.default_id();
            if (def.empty()) {
                j.null("defaultVoice");
            } else {
                j.str("defaultVoice", def);
            }
            control.send(j.dump());
            continue;
        }
        if (type == "VOICE_LIST") {
            JsonOut j;
            j.integer("v", 1).str("type", "VOICE_LIST_RESULT").u64("id", id);
            const std::string def = registry.default_id();
            if (def.empty()) {
                j.null("defaultVoice");
            } else {
                j.str("defaultVoice", def);
            }
            yyjson_mut_val * arr = j.add_array("voices");
            yyjson_mut_doc * jdoc = j.doc();
            for (const auto & profile : registry.list()) {
                yyjson_mut_val * obj = j.add_object_to(arr);
                JsonOut::add_string_field(jdoc, obj, "voiceId", profile->id);
                JsonOut::add_string_field(jdoc, obj, "displayName", profile->display_name);
                JsonOut::add_i64_field(jdoc, obj, "frames", profile->ref_T);
                JsonOut::add_i64_field(jdoc, obj, "numCodebooks", profile->num_codebooks);
                JsonOut::add_i64_field(jdoc, obj, "refChars", (int64_t) profile->ref_text.size());
            }
            control.send(j.dump());
            continue;
        }
        if (type == "VOICE_UNREGISTER") {
            const std::string voice_id = json_string(root, "voice", "");
            if (voice_id.empty()) {
                control.send(make_error_json(id, "INVALID_REQUEST", "Field 'voice' is required."));
                continue;
            }
            bool was_default = false;
            std::string code;
            std::string msg;
            if (!registry.remove(voice_id, was_default, code, msg)) {
                control.send(make_error_json(id, code, msg));
                continue;
            }
            JsonOut j;
            j.integer("v", 1).str("type", "VOICE_UNREGISTERED").u64("id", id).str("voiceId", voice_id)
                .boolean("wasDefault", was_default);
            control.send(j.dump());
            continue;
        }
        if (type == "EXTRACT_VOICE") {
            bool path_present = false, text_present = false;
            const std::string voice_id = json_string(root, "voiceId", "");
            const std::string audio_path = json_string(root, "audioPath", "", &path_present);
            const std::string ref_text = json_string(root, "refText", "", &text_present);
            if (!path_present || !text_present) {
                control.send(make_error_json(id, "INVALID_REQUEST", "Fields voiceId, audioPath and refText are required."));
                continue;
            }
            const SubmitOutcome outcome = engine.submit_extract(id, voice_id, audio_path, ref_text);
            if (!outcome.ok) {
                control.send(make_error_json(id, outcome.code, outcome.message));
            }
            continue;
        }
        if (type == "VALIDATE_AUDIO") {
            bool path_present = false;
            const std::string audio_path = json_string(root, "audioPath", "", &path_present);
            if (!path_present) {
                control.send(make_error_json(id, "INVALID_REQUEST", "Field 'audioPath' is required."));
                continue;
            }
            const SubmitOutcome outcome = engine.submit_validate(id, audio_path);
            if (!outcome.ok) {
                control.send(make_error_json(id, outcome.code, outcome.message));
            }
            continue;
        }
        if (type == "GET_ENGINE_STATUS") {
            control.send(engine.status_json(id));
            continue;
        }
        if (type == "GET_BACKEND_INFO") {
            control.send(engine.backend_info_json(id));
            continue;
        }
        control.send(make_error_json(id, "UNKNOWN_MESSAGE", "Unknown message type: " + type));
    }

    if (abrupt) {
        log_warn("client disconnected or connection failed; shutting down");
        heartbeat_stop.store(true);
        hb_cv.notify_all();
        engine.request_stop();
        audio.cancel_all();
        // Do not wait for a possibly blocking qt_init/qt_synthesize here;
        // the OS reclaims all resources on process exit.
        std::fflush(stderr);
        log_info("host exiting after client disconnect");
        ExitProcess(0);
    }

    // Orderly shutdown: stop heartbeat, cancel and join the engine, drain the
    // audio writer, then report SHUTDOWN_COMPLETE and close the pipes.
    heartbeat_stop.store(true);
    hb_cv.notify_all();
    if (heartbeat.joinable()) {
        heartbeat.join();
    }

    engine.request_stop();
    audio.cancel_all();
    const bool stopped = engine.wait_stopped(3000);
    if (stopped) {
        audio.shutdown();
        JsonOut j;
        j.integer("v", 1).str("type", "SHUTDOWN_COMPLETE");
        control.send(j.dump());
        control.flush_and_stop(2000);
        ctl_pipe.close();
        audio_pipe.close();
        return 0;
    }

    log_warn("engine did not stop within 3 s (likely model load/warmup); replying and exiting");
    JsonOut j;
    j.integer("v", 1).str("type", "SHUTDOWN_COMPLETE").boolean("forced", true);
    control.send(j.dump());
    control.flush_and_stop(1500);
    ctl_pipe.close();
    audio_pipe.close();
    std::fflush(stderr);
    ExitProcess(0);
}

}  // namespace chv
