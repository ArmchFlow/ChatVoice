#include "host_engine.h"

#include "json_writer.h"
#include "logger.h"
#include "probe.h"
#include "protocol.h"

#include <algorithm>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstring>
#include <limits>
#include <utility>

namespace chv {

namespace {

using Clock = std::chrono::steady_clock;

// ICL references are conditioned on the last reference frames. A reference
// recording that ends right after its final syllable makes ICL voice clones
// drop or clip the utterance ending (sglang-omni #5076/#5097, faster-qwen3-tts
// "ICL phoneme artifact"). Appending 0.5 s of silence before extraction gives
// the reference a clean silent tail.
constexpr int kRefTailSilenceMs = 500;
constexpr int kRefTailSilenceSamples = kAudioSampleRate * kRefTailSilenceMs / 1000;

double ms_between(Clock::time_point a, Clock::time_point b) {
    return std::chrono::duration<double, std::milli>(b - a).count();
}

double ms_since(Clock::time_point start) { return ms_between(start, Clock::now()); }

int64_t epoch_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(std::chrono::system_clock::now().time_since_epoch())
        .count();
}

std::string ascii_lower(std::string s) {
    for (char & c : s) {
        c = (char) std::tolower((unsigned char) c);
    }
    return s;
}

std::string qt_error_text() {
    const char * e = qt_last_error();
    return (e != nullptr && e[0] != '\0') ? std::string(e) : std::string("unknown qwen error");
}

std::string qt_status_code(qt_status st) {
    switch (st) {
        case QT_STATUS_INVALID_PARAMS: return "INVALID_PARAMS";
        case QT_STATUS_MODE_INVALID: return "MODE_INVALID";
        case QT_STATUS_GENERATE_FAILED: return "GENERATE_FAILED";
        case QT_STATUS_OOM: return "OUT_OF_MEMORY";
        case QT_STATUS_CANCELLED: return "CANCELLED";
        case QT_STATUS_OK: return "OK";
    }
    return "UNKNOWN";
}

void append_issues(JsonOut & j, const std::vector<AudioIssue> & issues) {
    yyjson_mut_val * arr = j.add_array("issues");
    yyjson_mut_doc * doc = j.doc();
    for (const AudioIssue & issue : issues) {
        yyjson_mut_val * obj = j.add_object_to(arr);
        JsonOut::add_string_field(doc, obj, "code", issue.code);
        JsonOut::add_string_field(doc, obj, "severity", issue.severity);
        JsonOut::add_string_field(doc, obj, "message", issue.message);
    }
}

void append_metrics(JsonOut & j, const AudioMetrics & m) {
    yyjson_mut_doc * doc = j.doc();
    yyjson_mut_val * obj = j.add_object("metrics");
    JsonOut::add_double_field(doc, obj, "durationSec", m.duration_sec);
    JsonOut::add_double_field(doc, obj, "sourceDurationSec", m.source_duration_sec);
    JsonOut::add_i64_field(doc, obj, "sourceSampleRate", m.source_sample_rate);
    JsonOut::add_i64_field(doc, obj, "sourceChannels", m.source_channels);
    JsonOut::add_i64_field(doc, obj, "sourceBits", m.source_bits);
    JsonOut::add_string_field(doc, obj, "sourceFormat", m.source_format);
    JsonOut::add_double_field(doc, obj, "peak", m.peak);
    JsonOut::add_double_field(doc, obj, "rms", m.rms);
    JsonOut::add_double_field(doc, obj, "clippingRatio", m.clipping_ratio);
    JsonOut::add_double_field(doc, obj, "silenceRatio", m.silence_ratio);
    JsonOut::add_double_field(doc, obj, "activeRatio", m.active_ratio);
    JsonOut::add_double_field(doc, obj, "dcOffset", m.dc_offset);
    JsonOut::add_bool_field(doc, obj, "finite", m.finite);
}

std::string snapshot_text(const std::string & text, size_t limit = 90) {
    std::string out;
    out.reserve(std::min<size_t>(limit, text.size()) + 3);
    for (char c : text) {
        if (out.size() >= limit) {
            out += "...";
            break;
        }
        out.push_back((c == '\n' || c == '\r' || c == '\t') ? ' ' : c);
    }
    return out;
}

}  // namespace

struct WarmCtx {
    std::atomic<bool> * stop = nullptr;
    int64_t             samples = 0;
};

struct ChunkCtx {
    HostEngine *              self = nullptr;
    uint64_t                  request_id = 0;
    const std::atomic<bool> * cancel_flag = nullptr;
    uint32_t                  seq = 0;
    uint64_t                  samples = 0;
    Clock::time_point         attempt_start;
    double                    attempt_offset_ms = 0.0;
    bool                      first = true;
    double                    ttfa_ms = 0.0;
    bool                      backpressure = false;
    bool                      audio_fail = false;
};

const char * engine_state_name(EngineState state) {
    switch (state) {
        case EngineState::Starting: return "STARTING";
        case EngineState::Initializing: return "INITIALIZING";
        case EngineState::LoadingModel: return "LOADING_MODEL";
        case EngineState::WarmingUp: return "WARMING_UP";
        case EngineState::Ready: return "READY";
        case EngineState::Error: return "ERROR";
        case EngineState::Stopping: return "STOPPING";
        case EngineState::Stopped: return "STOPPED";
    }
    return "UNKNOWN";
}

HostEngine::HostEngine(EngineConfig config, VoiceRegistry * registry, AudioSender * audio, EmitFn emit)
    : cfg_(std::move(config)), requested_device_(cfg_.device), registry_(registry), audio_(audio),
      emit_(std::move(emit)) {}

HostEngine::~HostEngine() {
    request_stop();
    if (thread_.joinable()) {
        wait_stopped(5000);
        thread_.join();
    }
}

void HostEngine::set_state(EngineState state) {
    state_.store(state);
    log_info(std::string("engine state -> ") + engine_state_name(state));
}

void HostEngine::emit_event(JsonOut & json) {
    if (!emit_) {
        return;
    }
    if (!emit_(json.dump())) {
        log_warn("control event queue is full; dropping engine event");
    }
}

void HostEngine::start() {
    if (thread_.joinable()) {
        return;
    }
    stop_.store(false);
    state_.store(EngineState::Starting);
    started_at_ = Clock::now();
    thread_ = std::thread(&HostEngine::engine_thread_main, this);
}

void HostEngine::request_stop() {
    const bool was_stopped = stop_.exchange(true);
    std::vector<uint64_t> ids;
    {
        std::lock_guard<std::mutex> lock(mu_);
        for (auto & kv : synth_jobs_) {
            kv.second->cancel.store(true);
            ids.push_back(kv.first);
        }
    }
    if (!was_stopped && audio_ != nullptr) {
        for (uint64_t id : ids) {
            audio_->cancel_request(id);
        }
    }
    cv_.notify_all();
}

bool HostEngine::wait_stopped(int timeout_ms) {
    std::unique_lock<std::mutex> lock(mu_);
    return stopped_cv_.wait_for(lock, std::chrono::milliseconds(timeout_ms), [&] { return stopped_; });
}

bool HostEngine::is_stop_requested(const SynthJob & job) const {
    return stop_.load() || job.cancel.load();
}

int64_t HostEngine::alternate_seed(int64_t primary) {
    return primary == 43 ? 1 : 43;
}

static int64_t retry_seed_for(int64_t primary, int attempt) {
    if (attempt <= 0) {
        return primary;
    }
    if (attempt == 1) {
        return primary == 43 ? 1 : 43;
    }
    static const int64_t kAlternates[] = {2, 3, 5, 7, 11, 13, 17, 19};
    const int count = (int) (sizeof(kAlternates) / sizeof(kAlternates[0]));
    for (int i = 0; i < count; i++) {
        const int64_t seed = kAlternates[(attempt - 2 + i) % count];
        if (seed != primary) {
            return seed;
        }
    }
    return primary + attempt;
}

bool HostEngine::language_supported(const std::string & lang) const {
    if (lang == "auto") {
        return true;
    }
    std::lock_guard<std::mutex> lock(info_mu_);
    return std::find(languages_.begin(), languages_.end(), lang) != languages_.end();
}

void HostEngine::ensureAccent() {
    if (cfg_.accent_dir.empty() || accent_.ready() || accentPermanentFail_) {
        return;
    }
    if (accent_.init(cfg_.accent_dir, 2)) {
        log_info("accent: Russian stress marking enabled");
        return;
    }
    const std::string & err = accent_.lastError();
    const bool missing = err.find("not installed") != std::string::npos || err.find("is empty") != std::string::npos;
    if (missing) {
        if (!accentWarned_) {
            log_info("accent: optional stress package not installed; using plain text");
            accentWarned_ = true;
        }
        return;
    }
    accentPermanentFail_ = true;
    log_warn("accent: disabled (" + err + ")");
}

void HostEngine::applyAccent(SynthJob & job) {
    if (cfg_.accent_dir.empty()) {
        return;
    }
    if (job.lang != "russian" && job.lang != "auto") {
        return;
    }
    ensureAccent();
    if (!accent_.ready()) {
        return;
    }
    bool applied = false;
    bool changed = false;
    const Clock::time_point t0 = Clock::now();
    std::string marked = accent_.accentText(job.model_text, applied, changed);
    if (changed) {
        job.model_text = std::move(marked);
        job.accented = true;
        log_info("accent: marked id=" + std::to_string((unsigned long long) job.id) + " in " +
                 std::to_string((long long) ms_since(t0)) + " ms");
    }
}

int HostEngine::codebook_count() const {
    std::lock_guard<std::mutex> lock(info_mu_);
    return codebooks_;
}

void HostEngine::fill_params(const SynthJob & job, int64_t seed, qt_tts_params & params) const {
    qt_tts_default_params(&params);
    params.text = job.model_text.c_str();
    params.lang = job.lang.c_str();
    params.seed = seed;
    if (job.voice) {
        params.ref_spk_emb = job.voice->spk_emb.data();
        params.ref_spk_dim = (int) job.voice->spk_emb.size();
        if (job.use_icl) {
            params.ref_codes = job.voice->codes.data();
            params.ref_T = job.voice->ref_T;
            params.ref_text = job.voice->ref_text.c_str();
        }
    }
}

bool HostEngine::warmup_cancel_cb(void * user_data) {
    WarmCtx * ctx = static_cast<WarmCtx *>(user_data);
    return ctx != nullptr && ctx->stop != nullptr && ctx->stop->load();
}

bool HostEngine::warmup_chunk_cb(const float * /*samples*/, int n_samples, void * user_data) {
    WarmCtx * ctx = static_cast<WarmCtx *>(user_data);
    if (ctx == nullptr) {
        return false;
    }
    if (n_samples > 0) {
        ctx->samples += n_samples;
    }
    return ctx->stop == nullptr || !ctx->stop->load();
}

bool HostEngine::chunk_cancel_cb(void * user_data) {
    ChunkCtx * ctx = static_cast<ChunkCtx *>(user_data);
    if (ctx == nullptr) {
        return true;
    }
    return ctx->self->stop_.load() || (ctx->cancel_flag != nullptr && ctx->cancel_flag->load()) || ctx->audio_fail;
}

bool HostEngine::chunk_emit_cb(const float * samples, int n_samples, void * user_data) {
    ChunkCtx * ctx = static_cast<ChunkCtx *>(user_data);
    if (ctx == nullptr) {
        return false;
    }
    if (ctx->self->stop_.load() || (ctx->cancel_flag != nullptr && ctx->cancel_flag->load())) {
        return false;
    }
    if (n_samples <= 0 || samples == nullptr) {
        return true;
    }
    if (!ctx->self->audio_->try_push_chunk(ctx->request_id, ctx->seq, samples, n_samples)) {
        ctx->backpressure = true;
        return false;
    }
    if (ctx->first) {
        ctx->first = false;
        ctx->ttfa_ms = ctx->attempt_offset_ms + ms_since(ctx->attempt_start);
    }
    ctx->seq++;
    ctx->samples += (uint64_t) n_samples;
    if (ctx->self->audio_->failed()) {
        ctx->audio_fail = true;
        return false;
    }
    return true;
}

void HostEngine::run_initialization() {
    // Resolve aliases (auto/cuda/vulkan/cpu) to a concrete ggml device name
    // such as CUDA0 / Vulkan0 / CPU and verify backend init before loading
    // weights. qt_init accepts only concrete device names.
    std::string resolved;
    std::string resolve_error;
    if (!resolve_device_name(cfg_.device, true, resolved, resolve_error)) {
        log_error("device selection failed: " + resolve_error);
        return;
    }
    backend_is_cpu_.store(ascii_lower(resolved) == "cpu");
    {
        std::lock_guard<std::mutex> lock(info_mu_);
        resolved_device_ = resolved;
    }
    set_state(EngineState::LoadingModel);
    {
        JsonOut j;
        j.integer("v", 1).str("type", "MODEL_LOADING").str("device", resolved).str("requestedDevice", cfg_.device);
        emit_event(j);
    }

    qt_init_params ip;
    qt_init_default_params(&ip);
    ip.talker_path = cfg_.talker_path.c_str();
    ip.codec_path = cfg_.tokenizer_path.c_str();
    ip.device = resolved.c_str();

    log_info("loading model (device=" + resolved + ", requested=" + cfg_.device + ")");
    const Clock::time_point t0 = Clock::now();
    qt_context * q = qt_init(&ip);
    if (q == nullptr) {
        log_error("qt_init failed: " + qt_error_text());
        return;
    }
    ctx_ = q;
    const double load_ms = ms_since(t0);

    const int cb = qt_num_codebooks(ctx_);
    const char * mt = qt_model_type(ctx_);
    const int nspk = qt_n_speakers(ctx_);
    std::vector<std::string> langs;
    const int nlang = qt_n_languages(ctx_);
    for (int i = 0; i < nlang; i++) {
        const char * name = qt_language_name(ctx_, i);
        if (name != nullptr) {
            langs.push_back(ascii_lower(name));
        }
    }
    {
        std::lock_guard<std::mutex> lock(info_mu_);
        model_type_ = mt ? mt : "";
        codebooks_ = cb;
        speakers_ = nspk;
        languages_ = langs;
    }
    log_info("model loaded in " + std::to_string((long long) load_ms) + " ms (modelType=" + model_type_ +
             ", codebooks=" + std::to_string(cb) + ", languages=" + std::to_string((int) langs.size()) + ")");

    JsonOut j;
    j.integer("v", 1).str("type", "MODEL_READY").str("modelType", model_type_).integer("codebooks", cb);
    j.integer("speakers", nspk).real("loadMs", load_ms).str("device", resolved);
    yyjson_mut_val * arr = j.add_array("languages");
    for (const std::string & l : langs) {
        j.add_string_to(arr, l);
    }
    emit_event(j);
}

bool HostEngine::run_warmup(double & elapsed_ms, double & audio_sec, int64_t & samples) {
    const std::string text = normalize_for_tts(cfg_.warmup_text).empty() ? std::string("Привет! Как дела?")
                                                                        : normalize_for_tts(cfg_.warmup_text);
    qt_tts_params p;
    qt_tts_default_params(&p);
    p.text = text.c_str();
    p.lang = "russian";
    p.seed = cfg_.default_seed;
    std::shared_ptr<const VoiceProfile> voice = registry_ ? registry_->get_default() : nullptr;
    if (voice) {
        p.ref_spk_emb = voice->spk_emb.data();
        p.ref_spk_dim = (int) voice->spk_emb.size();
        p.ref_codes = voice->codes.data();
        p.ref_T = voice->ref_T;
        p.ref_text = voice->ref_text.c_str();
    }
    WarmCtx ctx;
    ctx.stop = &stop_;
    ctx.samples = 0;
    p.cancel = &HostEngine::warmup_cancel_cb;
    p.cancel_user_data = &ctx;
    // Match the mod client path: chat requests use buffer=true, so warmup must
    // exercise buffered codec decode and ICL conditioning instead of streaming.
    p.on_chunk = nullptr;
    p.on_chunk_user_data = nullptr;

    qt_audio audio{};
    const Clock::time_point t0 = Clock::now();
    const qt_status st = qt_synthesize(ctx_, &p, &audio);
    elapsed_ms = ms_since(t0);
    samples = audio.n_samples;
    audio_sec = (double) samples / (double) kAudioSampleRate;
    qt_audio_free(&audio);
    log_info("warmup path=buffered voice=" + (voice ? voice->id : std::string("none")) +
             " refFrames=" + std::to_string(voice ? voice->ref_T : 0));
    if (st != QT_STATUS_OK) {
        if (!stop_.load()) {
            log_error("warmup synthesis failed (" + qt_status_code(st) + "): " + qt_error_text());
        }
        return false;
    }
    if (samples <= 0) {
        if (!stop_.load()) {
            log_error("warmup produced no audio samples");
        }
        return false;
    }
    return true;
}

void HostEngine::engine_thread_main() {
    log_info("engine thread started (host " CHATVOICE_HOST_VERSION ")");
    set_state(EngineState::Initializing);
    {
        JsonOut j;
        j.integer("v", 1).str("type", "ENGINE_INITIALIZING");
        emit_event(j);
    }
    if (stop_.load()) {
        set_state(EngineState::Stopped);
        {
            std::lock_guard<std::mutex> lock(mu_);
            stopped_ = true;
        }
        stopped_cv_.notify_all();
        return;
    }

    run_initialization();
    if (ctx_ == nullptr) {
        set_state(EngineState::Error);
        {
            JsonOut j;
            j.integer("v", 1).str("type", "ENGINE_ERROR").str("phase", "init").str("code", "MODEL_LOAD_FAILED");
            j.str("message", "Failed to initialize the Qwen engine. Check model files, backend and logs.").boolean("fatal", true);
            emit_event(j);
        }
        std::unique_lock<std::mutex> lock(mu_);
        cv_.wait(lock, [&] { return stop_.load(); });
        lock.unlock();
        {
            std::lock_guard<std::mutex> done_lock(mu_);
            stopped_ = true;
        }
        stopped_cv_.notify_all();
        log_info("engine thread stopped (init error)");
        return;
    }

    if (stop_.load()) {
        qt_free(ctx_);
        ctx_ = nullptr;
        set_state(EngineState::Stopped);
        {
            std::lock_guard<std::mutex> lock(mu_);
            stopped_ = true;
        }
        stopped_cv_.notify_all();
        return;
    }

    if (cfg_.warmup_voice_wait_ms > 0 && registry_ != nullptr) {
        const Clock::time_point deadline = Clock::now() + std::chrono::milliseconds(cfg_.warmup_voice_wait_ms);
        while (!stop_.load() && !registry_->get_default() && Clock::now() < deadline) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        std::shared_ptr<const VoiceProfile> v = registry_->get_default();
        if (v) {
            log_info("warmup voice ready: " + v->id);
        } else {
            log_warn("warmup voice not registered within " + std::to_string(cfg_.warmup_voice_wait_ms) +
                     " ms; using unvoiced warmup");
        }
    }
    set_state(EngineState::WarmingUp);
    {
        JsonOut j;
        j.integer("v", 1).str("type", "WARMUP_STARTED").i64("seed", cfg_.default_seed).integer("words", count_words_utf8(cfg_.warmup_text));
        emit_event(j);
    }
    double warm_ms = 0.0;
    double warm_sec = 0.0;
    int64_t warm_samples = 0;
    const bool warm_ok = run_warmup(warm_ms, warm_sec, warm_samples);
    if (!warm_ok) {
        if (stop_.load()) {
            qt_free(ctx_);
            ctx_ = nullptr;
            set_state(EngineState::Stopped);
            {
                std::lock_guard<std::mutex> lock(mu_);
                stopped_ = true;
            }
            stopped_cv_.notify_all();
            return;
        }
        set_state(EngineState::Error);
        {
            JsonOut j;
            j.integer("v", 1).str("type", "ENGINE_ERROR").str("phase", "warmup").str("code", "WARMUP_FAILED");
            j.str("message", "The engine loaded the model but warmup synthesis failed. See logs for details.").boolean("fatal", true);
            emit_event(j);
        }
        std::unique_lock<std::mutex> lock(mu_);
        cv_.wait(lock, [&] { return stop_.load(); });
        lock.unlock();
        qt_free(ctx_);
        ctx_ = nullptr;
        {
            std::lock_guard<std::mutex> done_lock(mu_);
            stopped_ = true;
        }
        stopped_cv_.notify_all();
        log_info("engine thread stopped (warmup error)");
        return;
    }

    set_state(EngineState::Ready);
    ensureAccent();
    std::shared_ptr<const VoiceProfile> warm_voice = registry_ ? registry_->get_default() : nullptr;
    {
        JsonOut j;
        j.integer("v", 1).str("type", "WARMUP_COMPLETE").real("elapsedMs", warm_ms).real("audioSec", warm_sec);
        j.i64("samples", warm_samples).i64("seed", cfg_.default_seed)
            .str("voice", warm_voice ? warm_voice->id : "none").boolean("buffered", true);
        emit_event(j);
    }
    log_info("warmup complete in " + std::to_string((long long) warm_ms) + " ms (" + std::to_string(warm_sec) +
             " s audio, voice=" + (warm_voice ? warm_voice->id : std::string("none")) + ", buffered=1)");

    for (;;) {
        Task task;
        {
            std::unique_lock<std::mutex> lock(mu_);
            cv_.wait(lock, [&] { return stop_.load() || !queue_.empty(); });
            if (queue_.empty()) {
                if (stop_.load()) {
                    break;
                }
                continue;
            }
            task = std::move(queue_.front());
            queue_.pop_front();
            active_request_ = task.id;
        }
        if (stop_.load()) {
            if (task.type == Task::Type::Synth && task.synth) {
                audio_->cancel_request(task.id);
                audio_->wait_drained(task.id, 1000);
                emit_synth_cancelled(*task.synth, "shutdown");
                erase_synth_job(task.id);
            }
            {
                std::lock_guard<std::mutex> lock(mu_);
                active_request_ = 0;
            }
            continue;
        }
        run_task(task);
        {
            std::lock_guard<std::mutex> lock(mu_);
            active_request_ = 0;
        }
    }

    qt_free(ctx_);
    ctx_ = nullptr;
    set_state(EngineState::Stopped);
    {
        std::lock_guard<std::mutex> lock(mu_);
        stopped_ = true;
        active_request_ = 0;
        queue_.clear();
        synth_jobs_.clear();
    }
    stopped_cv_.notify_all();
    log_info("engine thread stopped");
}

void HostEngine::run_task(Task & task) {
    switch (task.type) {
        case Task::Type::Synth:
            if (task.synth) {
                process_synth(task.synth);
            }
            break;
        case Task::Type::Extract:
            if (task.aux) {
                process_extract(task.aux);
            }
            break;
        case Task::Type::Validate:
            if (task.aux) {
                process_validate(task.aux);
            }
            break;
    }
}

SubmitOutcome HostEngine::submit_synth(const SynthRequest & request) {
    SubmitOutcome out;
    if (state_.load() != EngineState::Ready || stop_.load()) {
        out.code = "ENGINE_NOT_READY";
        out.message = "Engine is not ready yet.";
        return out;
    }
    if (request.id == 0) {
        out.code = "INVALID_REQUEST";
        out.message = "Request id must be non-zero.";
        return out;
    }
    if (!is_valid_utf8(request.text)) {
        out.code = "INVALID_TEXT";
        out.message = "Text is not valid UTF-8.";
        return out;
    }
    std::string normalized = normalize_for_tts(request.text);
    if (normalized.empty()) {
        out.code = "EMPTY_TEXT";
        out.message = "Text is empty after normalization.";
        return out;
    }
    if (normalized.size() > 8192) {
        out.code = "TEXT_TOO_LONG";
        out.message = "Text is too long (max 8192 UTF-8 bytes).";
        return out;
    }
    std::string lang = request.lang.empty() ? cfg_.default_lang : request.lang;
    lang = ascii_lower(trim_ascii(lang));
    if (lang.empty()) {
        lang = "auto";
    }
    if (!language_supported(lang)) {
        out.code = "UNSUPPORTED_LANGUAGE";
        out.message = "Language '" + lang + "' is not supported by the loaded model.";
        return out;
    }
    int64_t seed = request.has_seed ? request.seed : cfg_.default_seed;
    if (seed < 0 || seed > (int64_t) 9007199254740991LL) {
        out.code = "INVALID_SEED";
        out.message = "Seed must be a non-negative integer.";
        return out;
    }

    std::shared_ptr<const VoiceProfile> profile;
    if (request.voice_id.empty()) {
        profile = registry_->get_default();
        if (!profile) {
            out.code = "NO_VOICE";
            out.message = "No default voice is registered. Register a voice profile first.";
            return out;
        }
    } else {
        profile = registry_->get(request.voice_id);
        if (!profile) {
            out.code = "VOICE_NOT_FOUND";
            out.message = "Voice '" + request.voice_id + "' is not registered.";
            return out;
        }
    }

    auto job = std::make_shared<SynthJob>();
    job->id = request.id;
    job->model_text = prepare_model_text(normalized);
    job->text = std::move(normalized);
    job->lang = lang;
    job->voice_id = profile->id;
    job->voice = profile;
    job->seed = seed;
    job->policy = evaluate_early_eos_policy(job->text);
    job->buffered = request.buffer || job->policy.auto_buffered || backend_is_cpu_.load();

    int queue_position = 0;
    {
        std::lock_guard<std::mutex> lock(mu_);
        if (stop_.load() || state_.load() != EngineState::Ready) {
            out.code = "ENGINE_NOT_READY";
            out.message = "Engine is shutting down or not ready.";
            return out;
        }
        if (synth_jobs_.find(request.id) != synth_jobs_.end()) {
            out.code = "DUPLICATE_REQUEST";
            out.message = "A request with this id is already active.";
            return out;
        }
        queue_position = (int) queue_.size();
        synth_jobs_[request.id] = job;
        Task task;
        task.type = Task::Type::Synth;
        task.id = request.id;
        task.synth = job;
        queue_.push_back(std::move(task));
    }

    out.ok = true;
    out.voice_id = profile->id;
    out.queue_position = queue_position;
    out.buffered = job->buffered;
    out.seed = seed;
    out.words = job->policy.words;

    JsonOut j;
    j.integer("v", 1).str("type", "SYNTHESIS_ACCEPTED").u64("id", request.id);
    j.integer("queuePosition", queue_position).str("voiceId", profile->id).i64("seed", seed)
        .boolean("buffered", job->buffered).integer("textChars", (int) job->text.size()).integer("words", job->policy.words);
    emit_event(j);
    log_info("synth accepted id=" + std::to_string((unsigned long long) request.id) + " voice=" + profile->id +
             " buffered=" + (job->buffered ? "1" : "0") + " words=" + std::to_string(job->policy.words) + " seed=" +
             std::to_string((long long) seed) +
             (job->model_text != job->text ? " terminalPunctuation=added" : ""));
    // Notify only after SYNTHESIS_ACCEPTED is queued so the worker cannot emit
    // SYNTHESIS_STARTED before the client sees acceptance.
    cv_.notify_all();
    return out;
}

SubmitOutcome HostEngine::submit_extract(uint64_t id, const std::string & voice_id, const std::string & audio_path,
                                         const std::string & ref_text) {
    SubmitOutcome out;
    if (state_.load() != EngineState::Ready || stop_.load()) {
        out.code = "ENGINE_NOT_READY";
        out.message = "Engine is not ready yet.";
        return out;
    }
    if (id == 0) {
        out.code = "INVALID_REQUEST";
        out.message = "Request id must be non-zero.";
        return out;
    }
    if (!is_valid_voice_id(voice_id)) {
        out.code = "INVALID_VOICE_ID";
        out.message = "Voice id must be 1..64 chars of [A-Za-z0-9_.-].";
        return out;
    }
    if (audio_path.empty() || audio_path.size() > 32767 ||
        !((audio_path.size() >= 3 && std::isalpha((unsigned char) audio_path[0]) && audio_path[1] == ':') ||
          (audio_path.size() >= 2 && audio_path[0] == '\\' && audio_path[1] == '\\'))) {
        out.code = "INVALID_PATH";
        out.message = "Audio path must be an absolute local path.";
        return out;
    }
    if (ref_text.empty() || trim_ascii(ref_text).empty()) {
        out.code = "INVALID_TRANSCRIPT";
        out.message = "Reference transcript must not be empty.";
        return out;
    }
    if (ref_text.size() > 8192 || ref_text.find('\0') != std::string::npos || !is_valid_utf8(ref_text)) {
        out.code = "INVALID_TRANSCRIPT";
        out.message = "Reference transcript is invalid or too long (max 8192 UTF-8 bytes).";
        return out;
    }
    auto aux = std::make_shared<AuxJob>();
    aux->id = id;
    aux->voice_id = voice_id;
    aux->audio_path = audio_path;
    aux->ref_text = ref_text;
    int queue_position = 0;
    {
        std::lock_guard<std::mutex> lock(mu_);
        if (stop_.load() || state_.load() != EngineState::Ready) {
            out.code = "ENGINE_NOT_READY";
            out.message = "Engine is shutting down or not ready.";
            return out;
        }
        queue_position = (int) queue_.size();
        Task task;
        task.type = Task::Type::Extract;
        task.id = id;
        task.aux = aux;
        queue_.push_back(std::move(task));
    }
    out.ok = true;
    out.voice_id = voice_id;
    out.queue_position = queue_position;
    JsonOut j;
    j.integer("v", 1).str("type", "EXTRACT_VOICE_ACCEPTED").u64("id", id).integer("queuePosition", queue_position)
        .str("voiceId", voice_id);
    emit_event(j);
    log_info("extract accepted id=" + std::to_string((unsigned long long) id) + " voice=" + voice_id);
    cv_.notify_all();
    return out;
}

SubmitOutcome HostEngine::submit_validate(uint64_t id, const std::string & audio_path) {
    SubmitOutcome out;
    if (state_.load() != EngineState::Ready || stop_.load()) {
        out.code = "ENGINE_NOT_READY";
        out.message = "Engine is not ready yet.";
        return out;
    }
    if (id == 0) {
        out.code = "INVALID_REQUEST";
        out.message = "Request id must be non-zero.";
        return out;
    }
    if (audio_path.empty() || audio_path.size() > 32767 ||
        !((audio_path.size() >= 3 && std::isalpha((unsigned char) audio_path[0]) && audio_path[1] == ':') ||
          (audio_path.size() >= 2 && audio_path[0] == '\\' && audio_path[1] == '\\'))) {
        out.code = "INVALID_PATH";
        out.message = "Audio path must be an absolute local path.";
        return out;
    }
    auto aux = std::make_shared<AuxJob>();
    aux->id = id;
    aux->audio_path = audio_path;
    int queue_position = 0;
    {
        std::lock_guard<std::mutex> lock(mu_);
        if (stop_.load() || state_.load() != EngineState::Ready) {
            out.code = "ENGINE_NOT_READY";
            out.message = "Engine is shutting down or not ready.";
            return out;
        }
        queue_position = (int) queue_.size();
        Task task;
        task.type = Task::Type::Validate;
        task.id = id;
        task.aux = aux;
        queue_.push_back(std::move(task));
    }
    out.ok = true;
    out.queue_position = queue_position;
    JsonOut j;
    j.integer("v", 1).str("type", "VALIDATE_AUDIO_ACCEPTED").u64("id", id).integer("queuePosition", queue_position);
    emit_event(j);
    cv_.notify_all();
    return out;
}

bool HostEngine::cancel_request(uint64_t target_id, std::string & error_code, std::string & error_message) {
    std::shared_ptr<SynthJob> job;
    bool was_active = false;
    {
        std::lock_guard<std::mutex> lock(mu_);
        auto it = synth_jobs_.find(target_id);
        if (it == synth_jobs_.end()) {
            error_code = "REQUEST_NOT_FOUND";
            error_message = "No active synthesis request with this id.";
            return false;
        }
        job = it->second;
        job->cancel.store(true);
        was_active = (active_request_ == target_id);
        if (!was_active) {
            // Still waiting in the queue: remove it here and report
            // cancellation immediately without disturbing the active request.
            for (auto qit = queue_.begin(); qit != queue_.end(); ++qit) {
                if (qit->type == Task::Type::Synth && qit->id == target_id) {
                    queue_.erase(qit);
                    break;
                }
            }
            synth_jobs_.erase(it);
        }
    }
    if (audio_ != nullptr) {
        audio_->cancel_request(target_id);
        if (!was_active) {
            audio_->forget_request(target_id);
        }
    }
    cv_.notify_all();
    if (!was_active) {
        emit_synth_cancelled(*job, "client_cancel");
    }
    log_info("cancel requested for id=" + std::to_string((unsigned long long) target_id) +
             (was_active ? " (active)" : " (queued)"));
    return true;
}

void HostEngine::erase_synth_job(uint64_t id) {
    {
        std::lock_guard<std::mutex> lock(mu_);
        synth_jobs_.erase(id);
    }
    if (audio_ != nullptr) {
        audio_->forget_request(id);
    }
}

void HostEngine::emit_synth_failed(const SynthJob & job, const std::string & code, const std::string & message,
                                   bool retried, int attempts) {
    JsonOut j;
    j.integer("v", 1).str("type", "SYNTHESIS_FAILED").u64("id", job.id).str("code", code).str("message", message)
        .str("voiceId", job.voice_id).boolean("retried", retried).integer("attempts", attempts);
    emit_event(j);
    failed_count_.fetch_add(1);
    log_error("synth failed id=" + std::to_string((unsigned long long) job.id) + " code=" + code + " message=" + message);
}

void HostEngine::emit_synth_cancelled(const SynthJob & job, const std::string & reason) {
    JsonOut j;
    j.integer("v", 1).str("type", "SYNTHESIS_CANCELLED").u64("id", job.id).str("reason", reason)
        .str("voiceId", job.voice_id);
    emit_event(j);
    cancelled_count_.fetch_add(1);
    log_info("synth cancelled id=" + std::to_string((unsigned long long) job.id) + " reason=" + reason);
}

void HostEngine::process_synth(const std::shared_ptr<SynthJob> & job) {
    const Clock::time_point job_start = Clock::now();
    if (is_stop_requested(*job)) {
        audio_->cancel_request(job->id);
        audio_->wait_drained(job->id, 1000);
        emit_synth_cancelled(*job, stop_.load() ? "shutdown" : "client_cancel");
        erase_synth_job(job->id);
        return;
    }
    applyAccent(*job);
    {
        JsonOut j;
        j.integer("v", 1).str("type", "SYNTHESIS_STARTED").u64("id", job->id).i64("seed", job->seed)
            .str("voiceId", job->voice_id).boolean("buffered", job->buffered).str("lang", job->lang)
            .boolean("accented", job->accented);
        emit_event(j);
    }
    log_info("synth started id=" + std::to_string((unsigned long long) job->id) + " text=\"" +
             snapshot_text(job->text) + "\"" + (job->accented ? " (accented)" : ""));

    if (job->buffered) {
        qt_audio best{};
        bool have_best = false;
        int64_t best_samples = 0;
        double best_sec = 0.0;
        int64_t seed_used = job->seed;
        int attempts = 0;
        bool retried = false;
        bool first_suspicious = false;
        bool cancelled_during = false;
        bool have_error = false;
        std::string fail_code;
        std::string fail_message;
        double synth_ms = 0.0;
        struct BufCancelCtx {
            HostEngine * self;
            const std::atomic<bool> * flag;
        };
        const auto buf_cancel = [](void * ud) -> bool {
            BufCancelCtx * c = static_cast<BufCancelCtx *>(ud);
            return c->self->stop_.load() || c->flag->load();
        };

        auto run_phase = [&](bool use_icl, int phase_max_attempts, const char * phase) -> bool {
            job->use_icl = use_icl;
            for (int attempt = 0; attempt < phase_max_attempts; attempt++) {
                if (is_stop_requested(*job)) {
                    cancelled_during = true;
                    return false;
                }
                const int64_t attempt_seed = retry_seed_for(job->seed, attempt);
                qt_tts_params p;
                fill_params(*job, attempt_seed, p);
                BufCancelCtx cctx{this, &job->cancel};
                p.cancel = buf_cancel;
                p.cancel_user_data = &cctx;
                p.on_chunk = nullptr;
                p.on_chunk_user_data = nullptr;
                qt_audio out{};
                const Clock::time_point t0 = Clock::now();
                const qt_status st = qt_synthesize(ctx_, &p, &out);
                const double one_ms = ms_since(t0);
                synth_ms += one_ms;
                attempts++;
                if (st != QT_STATUS_OK) {
                    const std::string err = qt_error_text();
                    if (st == QT_STATUS_CANCELLED && is_stop_requested(*job)) {
                        cancelled_during = true;
                        qt_audio_free(&out);
                        return false;
                    }
                    if (out.samples != nullptr) {
                        qt_audio_free(&out);
                    }
                    fail_code = qt_status_code(st);
                    fail_message = err;
                    have_error = true;
                    log_warn(std::string("buffered ") + phase + " attempt " + std::to_string(attempt + 1) +
                             " failed: " + fail_code + " (" + err + ")");
                    if (have_best) {
                        log_warn("keeping earlier buffered attempt after later failure");
                    }
                    return false;
                }
                const int64_t n = out.n_samples;
                const double sec = n > 0 ? (double) n / (double) kAudioSampleRate : 0.0;
                if (n > 0 && (!have_best || n > best_samples)) {
                    if (have_best) {
                        qt_audio_free(&best);
                    }
                    best = out;
                    out.samples = nullptr;
                    out.n_samples = 0;
                    out.sample_rate = 0;
                    out.channels = 0;
                    have_best = true;
                    best_samples = n;
                    best_sec = sec;
                    seed_used = attempt_seed;
                }
                qt_audio_free(&out);
                const bool suspicious = audio_is_suspiciously_short(job->policy, sec);
                log_info(std::string("buffered ") + phase + " attempt " + std::to_string(attempt + 1) +
                         " seed=" + std::to_string((long long) attempt_seed) + " audioSec=" + std::to_string(sec) +
                         " suspicious=" + (suspicious ? "1" : "0"));
                const bool bad_audio = n <= 0 || suspicious;
                if (!bad_audio) {
                    return true;
                }
                if (use_icl && attempt >= 1 && n <= 0) {
                    retried = true;
                    return false;
                }
                if (attempt + 1 < phase_max_attempts) {
                    retried = true;
                    if (use_icl && attempt == 0 && suspicious) {
                        first_suspicious = true;
                    }
                    log_warn(std::string("buffered synth retry (") +
                             (n <= 0 ? "empty audio" : "suspiciously short audio") + ") with seed " +
                             std::to_string((long long) retry_seed_for(job->seed, attempt + 1)));
                    continue;
                }
                return false;
            }
            return false;
        };

        const int max_attempts = job->policy.max_attempts > 0 ? job->policy.max_attempts : 1;
        run_phase(true, max_attempts, "icl");
        const bool need_fallback = !have_best || best_samples <= 0 ||
                                   audio_is_suspiciously_short(job->policy, best_sec);
        if (!cancelled_during && need_fallback && job->voice && !job->voice->spk_emb.empty()) {
            if (is_stop_requested(*job)) {
                cancelled_during = true;
            } else {
                log_warn("buffered ICL empty/short; retrying with speaker embedding only (no ICL codes)");
                retried = true;
                run_phase(false, std::max(1, std::min(2, max_attempts)), "spk");
            }
        }
        job->use_icl = true;

        if (cancelled_during) {
            if (have_best) {
                qt_audio_free(&best);
            }
            audio_->cancel_request(job->id);
            audio_->wait_drained(job->id, 1000);
            emit_synth_cancelled(*job, stop_.load() ? "shutdown" : "client_cancel");
            erase_synth_job(job->id);
            return;
        }
        if (have_error && !have_best) {
            if (have_best) {
                qt_audio_free(&best);
            }
            audio_->cancel_request(job->id);
            audio_->wait_drained(job->id, 1000);
            emit_synth_failed(*job, fail_code, fail_message, retried, attempts);
            erase_synth_job(job->id);
            return;
        }
        if (!have_best || best_samples <= 0) {
            emit_synth_failed(*job, "EMPTY_AUDIO", "Synthesis returned no audio samples.", retried, attempts);
            erase_synth_job(job->id);
            return;
        }
        if (is_stop_requested(*job)) {
            qt_audio_free(&best);
            audio_->cancel_request(job->id);
            audio_->wait_drained(job->id, 1000);
            emit_synth_cancelled(*job, stop_.load() ? "shutdown" : "client_cancel");
            erase_synth_job(job->id);
            return;
        }

        const SynthesisLevelNormalization out_norm = boost_quiet_synthesis_pcm(best.samples, (size_t) best_samples);
        if (out_norm.applied) {
            log_info("buffered output level boosted id=" + std::to_string((unsigned long long) job->id) +
                     " gainDb=" + std::to_string(out_norm.gain_db) + " inputActiveRms=" +
                     std::to_string(out_norm.input_active_rms) + " outputActiveRms=" +
                     std::to_string(out_norm.output_active_rms) + " outputPeak=" +
                     std::to_string(out_norm.output_peak));
        }
        const bool early_suspected = job->policy.guarded && audio_is_suspiciously_short(job->policy, best_sec);
        const double ttfa_ms = ms_since(job_start);
        {
            JsonOut j;
            j.integer("v", 1).str("type", "AUDIO_STREAM_STARTED").u64("id", job->id).integer("sampleRate", (int) kAudioSampleRate)
                .integer("channels", 1).str("format", "f32le").boolean("buffered", true);
            emit_event(j);
        }

        uint32_t seq = 0;
        bool push_cancelled = false;
        bool push_failed = false;
        std::string push_code;
        std::string push_msg;
        const int64_t kBufferedChunkSamples = 4096;
        for (int64_t off = 0; off < best_samples; off += kBufferedChunkSamples) {
            if (is_stop_requested(*job)) {
                push_cancelled = true;
                break;
            }
            const int n = (int) std::min<int64_t>(kBufferedChunkSamples, best_samples - off);
            const AudioSender::PushResult r =
                audio_->push_chunk_blocking(job->id, seq, best.samples + off, n, 5000, &job->cancel);
            if (r == AudioSender::PushResult::Ok) {
                seq++;
                continue;
            }
            if (r == AudioSender::PushResult::Cancelled || r == AudioSender::PushResult::Stopped) {
                push_cancelled = true;
            } else if (r == AudioSender::PushResult::ConnectionError) {
                push_failed = true;
                push_code = "CONNECTION_LOST";
                push_msg = audio_->last_error();
            } else {
                push_failed = true;
                push_code = "BACKPRESSURE";
                push_msg = "Audio queue did not drain within 5 seconds.";
            }
            break;
        }
        qt_audio_free(&best);

        if (!push_cancelled && !push_failed) {
            if (!audio_->enqueue_eos(job->id, seq)) {
                push_failed = true;
                push_code = "CONNECTION_LOST";
                push_msg = audio_->last_error();
            } else if (!audio_->wait_drained(job->id, 15000)) {
                push_failed = true;
                if (audio_->failed()) {
                    push_code = "CONNECTION_LOST";
                    push_msg = audio_->last_error();
                } else {
                    push_code = "AUDIO_FLUSH_TIMEOUT";
                    push_msg = "Timed out flushing audio to the client.";
                }
            } else if (audio_->failed()) {
                push_failed = true;
                push_code = "CONNECTION_LOST";
                push_msg = audio_->last_error();
            }
        }
        if (push_failed) {
            audio_->cancel_request(job->id);
            audio_->wait_drained(job->id, 1000);
            emit_synth_failed(*job, push_code.empty() ? "CONNECTION_LOST" : push_code,
                              push_msg.empty() ? "Failed to deliver audio." : push_msg, retried, attempts);
            erase_synth_job(job->id);
            return;
        }
        if (push_cancelled || is_stop_requested(*job)) {
            audio_->cancel_request(job->id);
            audio_->wait_drained(job->id, 1000);
            emit_synth_cancelled(*job, stop_.load() ? "shutdown" : "client_cancel");
            erase_synth_job(job->id);
            return;
        }

        JsonOut j;
        j.integer("v", 1).str("type", "SYNTHESIS_COMPLETED").u64("id", job->id).str("voiceId", job->voice_id)
            .boolean("buffered", true).i64("samples", best_samples).real("audioSec", best_sec)
            .real("synthMs", synth_ms).real("ttfaMs", ttfa_ms).i64("seed", seed_used).integer("attempts", attempts)
            .boolean("retried", retried).boolean("earlyEosSuspected", early_suspected)
            .real("outputGainDb", out_norm.gain_db)
            .integer("textChars", (int) job->text.size()).integer("words", job->policy.words);
        emit_event(j);
        completed_count_.fetch_add(1);
        if (retried) {
            retried_count_.fetch_add(1);
        }
        log_info("synth completed id=" + std::to_string((unsigned long long) job->id) + " audioSec=" +
                 std::to_string(best_sec) + " synthMs=" + std::to_string((long long) synth_ms) + " seed=" +
                 std::to_string((long long) seed_used) + " attempts=" + std::to_string(attempts) + " retried=" +
                 (retried ? "1" : "0") + (first_suspicious ? " (first suspicious)" : "") +
                 (out_norm.applied ? " outputBoostDb=" + std::to_string(out_norm.gain_db) : ""));
        erase_synth_job(job->id);
        return;
    }

    // Streaming mode (short non-CPU requests). Long texts were forced into
    // buffered mode at submit time by the early-EOS policy.
    {
        JsonOut j;
        j.integer("v", 1).str("type", "AUDIO_STREAM_STARTED").u64("id", job->id).integer("sampleRate", (int) kAudioSampleRate)
            .integer("channels", 1).str("format", "f32le").boolean("buffered", false);
        emit_event(j);
    }
    uint32_t next_seq = 0;
    uint64_t total_samples = 0;
    int attempts = 0;
    bool retried = false;
    bool cancelled = false;
    bool failed = false;
    bool early_suspected = false;
    std::string fail_code;
    std::string fail_message;
    int64_t seed_used = job->seed;
    double synth_ms = 0.0;
    double ttfa_ms = -1.0;

    for (int attempt = 0; attempt < 2; attempt++) {
        if (is_stop_requested(*job)) {
            cancelled = true;
            break;
        }
        const int64_t attempt_seed = attempt == 0 ? job->seed : alternate_seed(job->seed);
        qt_tts_params p;
        fill_params(*job, attempt_seed, p);
        ChunkCtx ctx;
        ctx.self = this;
        ctx.request_id = job->id;
        ctx.cancel_flag = &job->cancel;
        ctx.seq = next_seq;
        ctx.samples = 0;
        ctx.attempt_start = Clock::now();
        ctx.attempt_offset_ms = ms_since(job_start);
        ctx.first = true;
        ctx.ttfa_ms = 0.0;
        ctx.backpressure = false;
        ctx.audio_fail = false;
        p.cancel = &HostEngine::chunk_cancel_cb;
        p.cancel_user_data = &ctx;
        p.on_chunk = &HostEngine::chunk_emit_cb;
        p.on_chunk_user_data = &ctx;

        qt_audio out{};
        const Clock::time_point t0 = Clock::now();
        const qt_status st = qt_synthesize(ctx_, &p, &out);
        const double one_ms = ms_since(t0);
        synth_ms += one_ms;
        attempts++;
        qt_audio_free(&out);
        next_seq = ctx.seq;
        total_samples += ctx.samples;
        if (!ctx.first && ttfa_ms < 0.0) {
            ttfa_ms = ctx.attempt_offset_ms + ctx.ttfa_ms;
        }

        if (st == QT_STATUS_OK && ctx.samples > 0) {
            seed_used = attempt_seed;
            break;
        }
        if (st == QT_STATUS_OK && ctx.samples == 0) {
            if (attempt == 0 && !is_stop_requested(*job)) {
                retried = true;
                log_warn("streaming synth returned no audio; retrying once with alternate seed");
                continue;
            }
            failed = true;
            fail_code = "EMPTY_AUDIO";
            fail_message = "Synthesis returned no audio samples.";
            break;
        }
        if (st == QT_STATUS_CANCELLED) {
            if (ctx.backpressure) {
                failed = true;
                fail_code = "BACKPRESSURE";
                fail_message = "Audio queue is full: the client is not reading audio fast enough.";
            } else if (ctx.audio_fail || (audio_ != nullptr && audio_->failed())) {
                failed = true;
                fail_code = "CONNECTION_LOST";
                fail_message = audio_ != nullptr ? audio_->last_error() : "audio pipe failed";
            } else if (is_stop_requested(*job)) {
                cancelled = true;
            } else {
                cancelled = true;
            }
            break;
        }
        // Any other failure, possibly after partial audio was already pushed.
        failed = true;
        fail_code = qt_status_code(st);
        fail_message = qt_error_text();
        break;
    }

    if (!cancelled && !failed) {
        if (is_stop_requested(*job)) {
            cancelled = true;
        } else if (!audio_->enqueue_eos(job->id, next_seq)) {
            failed = true;
            fail_code = "CONNECTION_LOST";
            fail_message = audio_->last_error();
        } else if (!audio_->wait_drained(job->id, 15000)) {
            failed = true;
            if (audio_->failed()) {
                fail_code = "CONNECTION_LOST";
                fail_message = audio_->last_error();
            } else {
                fail_code = "AUDIO_FLUSH_TIMEOUT";
                fail_message = "Timed out flushing audio to the client.";
            }
        } else if (audio_->failed()) {
            failed = true;
            fail_code = "CONNECTION_LOST";
            fail_message = audio_->last_error();
        } else if (is_stop_requested(*job)) {
            cancelled = true;
        }
    }

    if (failed) {
        audio_->cancel_request(job->id);
        audio_->wait_drained(job->id, 1000);
        emit_synth_failed(*job, fail_code.empty() ? "GENERATE_FAILED" : fail_code,
                          fail_message.empty() ? "Synthesis failed." : fail_message, retried, attempts);
        erase_synth_job(job->id);
        return;
    }
    if (cancelled) {
        audio_->cancel_request(job->id);
        audio_->wait_drained(job->id, 1000);
        emit_synth_cancelled(*job, stop_.load() ? "shutdown" : "client_cancel");
        erase_synth_job(job->id);
        return;
    }
    if (total_samples == 0) {
        emit_synth_failed(*job, "EMPTY_AUDIO", "Synthesis returned no audio samples.", retried, attempts);
        erase_synth_job(job->id);
        return;
    }
    const double audio_sec = (double) total_samples / (double) kAudioSampleRate;
    // Streaming never runs the early-EOS guard (only long texts are guarded,
    // and those are forced into buffered mode).
    early_suspected = false;

    JsonOut j;
    j.integer("v", 1).str("type", "SYNTHESIS_COMPLETED").u64("id", job->id).str("voiceId", job->voice_id)
        .boolean("buffered", false).i64("samples", (int64_t) total_samples).real("audioSec", audio_sec)
        .real("synthMs", synth_ms).real("ttfaMs", ttfa_ms >= 0.0 ? ttfa_ms : synth_ms).i64("seed", seed_used)
        .integer("attempts", attempts).boolean("retried", retried).boolean("earlyEosSuspected", early_suspected)
        .integer("textChars", (int) job->text.size()).integer("words", job->policy.words);
    emit_event(j);
    completed_count_.fetch_add(1);
    if (retried) {
        retried_count_.fetch_add(1);
    }
    log_info("synth completed id=" + std::to_string((unsigned long long) job->id) + " audioSec=" +
             std::to_string(audio_sec) + " synthMs=" + std::to_string((long long) synth_ms) + " ttfaMs=" +
             std::to_string((long long) (ttfa_ms >= 0.0 ? ttfa_ms : synth_ms)) + " seed=" +
             std::to_string((long long) seed_used) + " attempts=" + std::to_string(attempts) + " buffered=0");
    erase_synth_job(job->id);
}

void HostEngine::process_validate(const std::shared_ptr<AuxJob> & job) {
    const Clock::time_point t0 = Clock::now();
    DecodedAudio decoded;
    const bool ok_decode = decode_wav_file(job->audio_path, decoded);
    AudioValidation & v = decoded.validation;
    const bool ok = ok_decode && v.ok;

    JsonOut j;
    j.integer("v", 1).str("type", "AUDIO_VALIDATION_RESULT").u64("id", job->id).boolean("ok", ok);
    std::string code = v.code;
    std::string message = v.message;
    if (!ok && code.empty()) {
        code = ok_decode ? "AUDIO_VALIDATION_FAILED" : "DECODE_FAILED";
        message = ok_decode ? "Audio did not pass validation." : "Failed to decode the audio file.";
    }
    if (!code.empty()) {
        j.str("code", code).str("message", message);
    }
    j.real("elapsedMs", ms_since(t0));
    append_issues(j, v.issues);
    append_metrics(j, v.metrics);
    emit_event(j);
    log_info("audio validation id=" + std::to_string((unsigned long long) job->id) + " ok=" + (ok ? "1" : "0") +
             (code.empty() ? "" : " code=" + code));
}

void HostEngine::process_extract(const std::shared_ptr<AuxJob> & job) {
    const Clock::time_point t0 = Clock::now();
    {
        JsonOut j;
        j.integer("v", 1).str("type", "EXTRACT_VOICE_STARTED").u64("id", job->id).str("voiceId", job->voice_id);
        emit_event(j);
    }

    DecodedAudio decoded;
    const bool decoded_ok = decode_wav_file(job->audio_path, decoded);
    AudioValidation & v = decoded.validation;

    const auto emit_failed = [&](const std::string & code, const std::string & message) {
        JsonOut j;
        j.integer("v", 1).str("type", "EXTRACT_VOICE_FAILED").u64("id", job->id).str("voiceId", job->voice_id)
            .str("code", code).str("message", message).real("elapsedMs", ms_since(t0));
        append_issues(j, v.issues);
        append_metrics(j, v.metrics);
        emit_event(j);
        failed_count_.fetch_add(1);
        log_warn("extract failed id=" + std::to_string((unsigned long long) job->id) + " code=" + code + ": " + message);
    };

    if (!decoded_ok) {
        emit_failed(v.code.empty() ? "DECODE_FAILED" : v.code,
                    v.message.empty() ? "Failed to decode the audio file." : v.message);
        return;
    }
    if (!v.ok) {
        emit_failed(v.code.empty() ? "AUDIO_VALIDATION_FAILED" : v.code,
                    v.message.empty() ? "Audio did not pass validation." : v.message);
        return;
    }
    if (decoded.pcm.empty()) {
        emit_failed("EMPTY_AUDIO", "Decoded audio contains no samples.");
        return;
    }
    const ReferenceNormalization ref_norm = normalize_reference_pcm(decoded.pcm);
    log_info("extract reference normalized id=" + std::to_string((unsigned long long) job->id) +
             " gainDb=" + std::to_string(ref_norm.gain_db) +
             " inputPeak=" + std::to_string(ref_norm.input_peak) +
             " inputActiveRms=" + std::to_string(ref_norm.input_active_rms) +
             " outputPeak=" + std::to_string(ref_norm.output_peak) +
             " outputActiveRms=" + std::to_string(ref_norm.output_active_rms));
    if (ctx_ == nullptr) {
        emit_failed("ENGINE_NOT_READY", "Engine context is not initialized.");
        return;
    }

    qt_voice_ref ref{};
    std::vector<float> extract_pcm = decoded.pcm;
    extract_pcm.insert(extract_pcm.end(), (size_t) kRefTailSilenceSamples, 0.0f);
    const Clock::time_point t1 = Clock::now();
    const qt_status st = qt_extract_voice_ref(ctx_, extract_pcm.data(), (int) extract_pcm.size(), &ref);
    const double extract_ms = ms_since(t1);
    if (st != QT_STATUS_OK) {
        const std::string err = qt_error_text();
        qt_voice_ref_free(&ref);
        emit_failed(qt_status_code(st), err);
        return;
    }

    std::string fail_code;
    std::string fail_message;
    std::string spk_b64;
    std::string rvq_b64;
    int frames = 0;
    int codebooks = 0;
    if (ref.ref_spk_emb == nullptr || ref.ref_spk_dim != kVoiceEmbeddingDim) {
        fail_code = "UNEXPECTED_EMBEDDING";
        fail_message = "Speaker encoder returned an unexpected embedding size.";
    } else if (ref.ref_codes == nullptr || ref.ref_T <= 0) {
        fail_code = "UNEXPECTED_RVQ";
        fail_message = "Codec encoder returned no RVQ frames.";
    } else {
        codebooks = ref.num_codebooks;
        frames = ref.ref_T;
        const int engine_cb = codebook_count();
        if (codebooks != engine_cb) {
            fail_code = "UNEXPECTED_RVQ";
            fail_message = "RVQ codebook count does not match the loaded model.";
        } else {
            std::vector<uint8_t> spk_bytes((size_t) ref.ref_spk_dim * sizeof(float));
            std::memcpy(spk_bytes.data(), ref.ref_spk_emb, spk_bytes.size());
            std::vector<int32_t> codes(ref.ref_codes, ref.ref_codes + (size_t) codebooks * (size_t) frames);
            std::vector<uint8_t> rvq_bytes;
            std::string pack_err;
            if (!pack_rvq_codes(codes, codebooks, frames, rvq_bytes, pack_err)) {
                fail_code = "RVQ_PACK_FAILED";
                fail_message = pack_err;
            } else {
                spk_b64 = base64_encode(spk_bytes);
                rvq_b64 = base64_encode(rvq_bytes);
            }
        }
    }
    qt_voice_ref_free(&ref);

    if (!fail_code.empty()) {
        emit_failed(fail_code, fail_message);
        return;
    }

    JsonOut j;
    j.integer("v", 1).str("type", "EXTRACT_VOICE_COMPLETE").u64("id", job->id).str("voiceId", job->voice_id)
        .str("refText", job->ref_text).str("spkBase64", spk_b64).str("rvqBase64", rvq_b64).integer("frames", frames)
        .integer("numCodebooks", codebooks).real("durationSec", (double) decoded.pcm.size() / (double) kAudioSampleRate)
        .real("extractMs", extract_ms).real("elapsedMs", ms_since(t0))
        .real("referenceGainDb", ref_norm.gain_db).real("referencePeak", ref_norm.output_peak)
        .real("referenceActiveRms", ref_norm.output_active_rms);
    append_issues(j, v.issues);
    append_metrics(j, v.metrics);
    emit_event(j);
    completed_count_.fetch_add(1);
    log_info("extract complete id=" + std::to_string((unsigned long long) job->id) + " voice=" + job->voice_id +
             " frames=" + std::to_string(frames) + " refTailSilenceMs=" + std::to_string(kRefTailSilenceMs) +
             " extractMs=" + std::to_string((long long) extract_ms) +
             " normGainDb=" + std::to_string(ref_norm.gain_db));
}

std::string HostEngine::status_json(uint64_t request_id) const {
    JsonOut j;
    j.integer("v", 1).str("type", "ENGINE_STATUS_RESULT").u64("id", request_id);
    j.str("state", engine_state_name(state_.load())).str("buildBackend", cfg_.build_backend);
    {
        std::lock_guard<std::mutex> lock(info_mu_);
        j.str("device", resolved_device_.empty() ? cfg_.device : resolved_device_)
            .boolean("backendIsCpu", backend_is_cpu_.load())
            .str("requestedDevice", requested_device_);
        j.str("modelType", model_type_).integer("codebooks", codebooks_).integer("speakers", speakers_);
        yyjson_mut_val * arr = j.add_array("languages");
        for (const std::string & l : languages_) {
            j.add_string_to(arr, l);
        }
    }
    const std::string def = registry_ != nullptr ? registry_->default_id() : std::string();
    if (def.empty()) {
        j.null("defaultVoice");
    } else {
        j.str("defaultVoice", def);
    }
    {
        std::lock_guard<std::mutex> lock(mu_);
        j.integer("queueSize", (int) queue_.size()).u64("activeRequest", active_request_);
    }
    if (registry_ != nullptr) {
        j.integer("voices", (int) registry_->list().size());
    }
    j.u64("completed", completed_count_.load())
        .u64("failed", failed_count_.load())
        .u64("cancelled", cancelled_count_.load())
        .u64("retried", retried_count_.load())
        .real("uptimeMs", ms_since(started_at_));
    yyjson_mut_val * audio = j.add_object("audio");
    yyjson_mut_doc * doc = j.doc();
    JsonOut::add_i64_field(doc, audio, "sampleRate", kAudioSampleRate);
    JsonOut::add_i64_field(doc, audio, "channels", kAudioChannelsMono);
    JsonOut::add_string_field(doc, audio, "format", "f32le");
    return j.dump();
}

std::string HostEngine::backend_info_json(uint64_t request_id) const {
    JsonOut j;
    j.integer("v", 1).str("type", "BACKEND_INFO_RESULT").u64("id", request_id);
    j.str("hostVersion", CHATVOICE_HOST_VERSION).str("buildBackend", cfg_.build_backend)
        .str("requestedDevice", requested_device_).integer("qwenAbi", QT_ABI_VERSION).str("qwenVersion", qt_version());
    {
        std::lock_guard<std::mutex> lock(info_mu_);
        j.str("device", resolved_device_.empty() ? cfg_.device : resolved_device_)
            .str("modelType", model_type_).integer("codebooks", codebooks_).integer("speakers", speakers_);
    }
    j.str("state", engine_state_name(state_.load())).boolean("backendIsCpu", backend_is_cpu_.load());
    return j.dump();
}

}  // namespace chv
