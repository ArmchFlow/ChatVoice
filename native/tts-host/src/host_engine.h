#pragma once

#include "audio_analysis.h"
#include "audio_sender.h"
#include "accent_engine.h"
#include "early_eos.h"
#include "voice_registry.h"

#include <qwen.h>

#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdint>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

namespace chv {

enum class EngineState {
    Starting,
    Initializing,
    LoadingModel,
    WarmingUp,
    Ready,
    Error,
    Stopping,
    Stopped,
};

const char * engine_state_name(EngineState state);

struct EngineConfig {
    std::string talker_path;
    std::string tokenizer_path;
    std::string device      = "auto";
    std::string default_lang = "russian";
    std::string warmup_text = "Привет! Как дела?";
    std::string build_backend = "cpu";
    std::string accent_dir;
    int64_t     default_seed = 43;
    int         max_audio_queue_mb = 8;
    int         warmup_voice_wait_ms = 0;
};

struct SynthRequest {
    uint64_t    id = 0;
    std::string text;
    std::string lang;
    std::string voice_id;
    int64_t     seed = 43;
    bool        has_seed = false;
    bool        buffer = false;
};

struct SubmitOutcome {
    bool        ok = false;
    std::string code;
    std::string message;
    std::string voice_id;
    int         queue_position = 0;
    bool        buffered = false;
    int64_t     seed = 0;
    int         words = 0;
};

// Owns the single qt_context and the serialized engine worker thread.
// Lifecycle: init backend + model -> warmup -> READY -> FIFO task queue
// (synthesis, voice extraction, audio validation). Synthesis and extraction
// share one worker by design: the qwen worker serializes them anyway, and
// extraction never interrupts an active synthesis.
class HostEngine {
public:
    using EmitFn = std::function<bool(const std::string &)>;

    HostEngine(EngineConfig config, VoiceRegistry * registry, AudioSender * audio, EmitFn emit);
    ~HostEngine();
    HostEngine(const HostEngine &) = delete;
    HostEngine & operator=(const HostEngine &) = delete;

    void start();
    void request_stop();
    bool wait_stopped(int timeout_ms);
    EngineState state() const { return state_.load(); }

    SubmitOutcome submit_synth(const SynthRequest & request);
    SubmitOutcome submit_extract(uint64_t id, const std::string & voice_id, const std::string & audio_path,
                                 const std::string & ref_text);
    SubmitOutcome submit_validate(uint64_t id, const std::string & audio_path);
    bool cancel_request(uint64_t target_id, std::string & error_code, std::string & error_message);

    std::string status_json(uint64_t request_id) const;
    std::string backend_info_json(uint64_t request_id) const;
    int codebook_count() const;

private:
    struct SynthJob {
        uint64_t    id = 0;
        std::string text;        // normalized client text: policy, logs, counters
        std::string model_text;  // text actually sent to qt_synthesize (terminal punctuation ensured)
        std::string lang;
        std::string voice_id;
        std::shared_ptr<const VoiceProfile> voice;
        int64_t     seed = 43;
        bool        buffered = false;
        bool        use_icl = true;  // false during speaker-only fallback for failed/empty ICL clones
        bool        accented = false; // pre-synthesis Russian stress marking applied to model_text
        EarlyEosPolicy policy;
        std::atomic<bool> cancel{false};
    };

    struct AuxJob {
        uint64_t    id = 0;
        std::string voice_id;
        std::string audio_path;
        std::string ref_text;
    };

    struct Task {
        enum class Type { Synth, Extract, Validate };
        Type                     type = Type::Synth;
        uint64_t                 id = 0;
        std::shared_ptr<SynthJob> synth;
        std::shared_ptr<AuxJob>   aux;
    };

    void engine_thread_main();
    void run_initialization();
    bool run_warmup(double & elapsed_ms, double & audio_sec, int64_t & samples);
    void run_task(Task & task);
    void process_synth(const std::shared_ptr<SynthJob> & job);
    void process_extract(const std::shared_ptr<AuxJob> & job);
    void process_validate(const std::shared_ptr<AuxJob> & job);
    void ensureAccent();
    void applyAccent(SynthJob & job);

    void emit_synth_failed(const SynthJob & job, const std::string & code, const std::string & message,
                           bool retried, int attempts);
    void emit_synth_cancelled(const SynthJob & job, const std::string & reason);

    void fill_params(const SynthJob & job, int64_t seed, qt_tts_params & params) const;
    void erase_synth_job(uint64_t id);
    void emit_event(class JsonOut & json);
    bool is_stop_requested(const SynthJob & job) const;
    bool language_supported(const std::string & lang) const;

    void set_state(EngineState state);

    static int64_t alternate_seed(int64_t primary);

    static bool chunk_cancel_cb(void * user_data);
    static bool chunk_emit_cb(const float * samples, int n_samples, void * user_data);
    static bool warmup_cancel_cb(void * user_data);
    static bool warmup_chunk_cb(const float * samples, int n_samples, void * user_data);

    EngineConfig            cfg_;
    std::string             requested_device_;
    VoiceRegistry *         registry_ = nullptr;
    AudioSender *           audio_ = nullptr;
    EmitFn                  emit_;

    std::thread             thread_;
    std::atomic<bool>       stop_{false};
    std::atomic<EngineState> state_{EngineState::Starting};
    std::atomic<bool>       backend_is_cpu_{false};

    mutable std::mutex      mu_;
    std::condition_variable cv_;
    std::condition_variable stopped_cv_;
    std::deque<Task>        queue_;
    std::unordered_map<uint64_t, std::shared_ptr<SynthJob>> synth_jobs_;
    bool                    stopped_ = false;
    uint64_t                active_request_ = 0;

    mutable std::mutex      info_mu_;
    std::string             model_type_;
    std::string             resolved_device_;
    std::vector<std::string> languages_;
    int                     codebooks_ = 0;
    int                     speakers_ = 0;

    std::atomic<uint64_t>   completed_count_{0};
    std::atomic<uint64_t>   failed_count_{0};
    std::atomic<uint64_t>   cancelled_count_{0};
    std::atomic<uint64_t>   retried_count_{0};
    std::chrono::steady_clock::time_point started_at_;

    qt_context *            ctx_ = nullptr;  // engine thread only
    AccentEngine            accent_;
    bool                    accentPermanentFail_ = false;
    bool                    accentWarned_ = false;
};

}  // namespace chv
