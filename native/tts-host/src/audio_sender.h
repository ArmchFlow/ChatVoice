#pragma once

#include "win_pipe.h"

#include <atomic>
#include <condition_variable>
#include <cstddef>
#include <cstdint>
#include <deque>
#include <mutex>
#include <string>
#include <thread>
#include <unordered_set>
#include <vector>

namespace chv {

// Bounded audio-frame sender. The Qwen streaming callback must never block:
// it calls try_push_chunk(), which copies samples into the bounded queue and
// returns false when the client is not draining fast enough. The dedicated
// writer thread performs all pipe I/O with timeouts and skips frames belonging
// to cancelled requests.
class AudioSender {
public:
    enum class PushResult { Ok, FullTimeout, Cancelled, ConnectionError, Stopped };

    AudioSender() = default;
    ~AudioSender();
    AudioSender(const AudioSender &) = delete;
    AudioSender & operator=(const AudioSender &) = delete;

    void start(PipeStream * pipe, size_t max_queued_bytes = 8 * 1024 * 1024);

    bool try_push_chunk(uint64_t request_id, uint32_t seq, const float * samples, int n_samples);

    PushResult push_chunk_blocking(uint64_t request_id, uint32_t seq, const float * samples, int n_samples,
                                   int timeout_ms, const std::atomic<bool> * cancel_flag);

    bool enqueue_eos(uint64_t request_id, uint32_t seq);

    void cancel_request(uint64_t request_id);
    void forget_request(uint64_t request_id);
    void cancel_all();

    bool wait_drained(uint64_t request_id, int timeout_ms);
    bool failed() const;
    std::string last_error() const;
    size_t queued_bytes() const;

    // Stops the writer thread. Queued frames are dropped (mark requests
    // cancelled via cancel_all first when a graceful finish is not needed).
    void shutdown();

private:
    struct Item {
        uint64_t           request_id = 0;
        uint32_t           seq        = 0;
        bool               eos        = false;
        std::vector<float> samples;
    };

    void writer_loop();
    bool send_item(const Item & item, std::string & error);
    bool has_queued_for_locked(uint64_t request_id) const;

    PipeStream * pipe_ = nullptr;
    size_t       max_bytes_ = 8 * 1024 * 1024;
    static constexpr size_t kMaxItems = 4096;

    mutable std::mutex      mu_;
    std::condition_variable cv_;
    std::deque<Item>        queue_;
    size_t                  queued_bytes_ = 0;
    std::unordered_set<uint64_t> cancelled_;
    bool                    stop_ = false;
    bool                    failed_ = false;
    std::string             error_;
    bool                    current_active_ = false;
    uint64_t                current_request_ = 0;

    std::thread writer_;
};

}  // namespace chv
