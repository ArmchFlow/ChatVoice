#include "audio_sender.h"

#include "logger.h"
#include "protocol.h"

#include <algorithm>
#include <chrono>

namespace chv {

AudioSender::~AudioSender() { shutdown(); }

void AudioSender::start(PipeStream * pipe, size_t max_queued_bytes) {
    shutdown();
    {
        std::lock_guard<std::mutex> lock(mu_);
        pipe_ = pipe;
        max_bytes_ = max_queued_bytes;
        queue_.clear();
        queued_bytes_ = 0;
        cancelled_.clear();
        stop_ = false;
        failed_ = false;
        error_.clear();
        current_active_ = false;
        current_request_ = 0;
    }
    writer_ = std::thread(&AudioSender::writer_loop, this);
}

bool AudioSender::try_push_chunk(uint64_t request_id, uint32_t seq, const float * samples, int n_samples) {
    if (n_samples <= 0 || samples == nullptr) {
        return true;
    }
    const size_t bytes = (size_t) n_samples * sizeof(float);
    std::lock_guard<std::mutex> lock(mu_);
    if (stop_ || failed_) {
        return false;
    }
    if (cancelled_.count(request_id) != 0) {
        // Cancellation is already in progress; dropping the chunk is fine.
        return true;
    }
    if (bytes > max_bytes_ || queued_bytes_ + bytes > max_bytes_ || queue_.size() >= kMaxItems) {
        return false;
    }
    Item item;
    item.request_id = request_id;
    item.seq = seq;
    item.eos = false;
    item.samples.assign(samples, samples + n_samples);
    queue_.push_back(std::move(item));
    queued_bytes_ += bytes;
    cv_.notify_all();
    return true;
}

AudioSender::PushResult AudioSender::push_chunk_blocking(uint64_t request_id, uint32_t seq, const float * samples,
                                                         int n_samples, int timeout_ms,
                                                         const std::atomic<bool> * cancel_flag) {
    if (n_samples <= 0 || samples == nullptr) {
        return PushResult::Ok;
    }
    const size_t bytes = (size_t) n_samples * sizeof(float);
    if (bytes > max_bytes_) {
        return PushResult::FullTimeout;
    }
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
    std::unique_lock<std::mutex> lock(mu_);
    for (;;) {
        if (stop_) {
            return PushResult::Stopped;
        }
        if (failed_) {
            return PushResult::ConnectionError;
        }
        if (cancelled_.count(request_id) != 0 || (cancel_flag != nullptr && cancel_flag->load())) {
            return PushResult::Cancelled;
        }
        const bool space = queued_bytes_ + bytes <= max_bytes_ && queue_.size() < kMaxItems;
        if (space) {
            Item item;
            item.request_id = request_id;
            item.seq = seq;
            item.eos = false;
            item.samples.assign(samples, samples + n_samples);
            queue_.push_back(std::move(item));
            queued_bytes_ += bytes;
            cv_.notify_all();
            return PushResult::Ok;
        }
        if (cv_.wait_until(lock, deadline) == std::cv_status::timeout) {
            if (cancelled_.count(request_id) != 0 || (cancel_flag != nullptr && cancel_flag->load())) {
                return PushResult::Cancelled;
            }
            return PushResult::FullTimeout;
        }
    }
}

bool AudioSender::enqueue_eos(uint64_t request_id, uint32_t seq) {
    std::lock_guard<std::mutex> lock(mu_);
    if (stop_ || failed_) {
        return false;
    }
    if (cancelled_.count(request_id) != 0) {
        return true;  // request cancelled; EOS is not needed
    }
    if (queue_.size() >= kMaxItems) {
        return false;
    }
    Item item;
    item.request_id = request_id;
    item.seq = seq;
    item.eos = true;
    queue_.push_back(std::move(item));
    cv_.notify_all();
    return true;
}

void AudioSender::cancel_request(uint64_t request_id) {
    std::lock_guard<std::mutex> lock(mu_);
    cancelled_.insert(request_id);
    cv_.notify_all();
}

void AudioSender::forget_request(uint64_t request_id) {
    std::lock_guard<std::mutex> lock(mu_);
    cancelled_.erase(request_id);
}

void AudioSender::cancel_all() {
    std::lock_guard<std::mutex> lock(mu_);
    for (const Item & item : queue_) {
        cancelled_.insert(item.request_id);
    }
    cv_.notify_all();
}

bool AudioSender::has_queued_for_locked(uint64_t request_id) const {
    for (const Item & item : queue_) {
        if (item.request_id == request_id) {
            return true;
        }
    }
    return false;
}

bool AudioSender::wait_drained(uint64_t request_id, int timeout_ms) {
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
    std::unique_lock<std::mutex> lock(mu_);
    for (;;) {
        const bool in_queue = has_queued_for_locked(request_id);
        const bool writing = current_active_ && current_request_ == request_id;
        if (!in_queue && !writing) {
            return true;
        }
        if (failed_ || stop_) {
            // A failed writer clears its queue; no more frames will be sent.
            return false;
        }
        if (cv_.wait_until(lock, deadline) == std::cv_status::timeout) {
            return false;
        }
    }
}

bool AudioSender::failed() const {
    std::lock_guard<std::mutex> lock(mu_);
    return failed_;
}

std::string AudioSender::last_error() const {
    std::lock_guard<std::mutex> lock(mu_);
    return error_;
}

size_t AudioSender::queued_bytes() const {
    std::lock_guard<std::mutex> lock(mu_);
    return queued_bytes_;
}

bool AudioSender::send_item(const Item & item, std::string & error) {
    if (pipe_ == nullptr) {
        error = "audio pipe is not connected";
        return false;
    }
    AudioFrameHeader header;
    header.version = 1;
    header.flags = item.eos ? kAudioFlagEos : 0;
    header.sample_format = kAudioFormatF32LE;
    header.channels = kAudioChannelsMono;
    header.request_id = item.request_id;
    header.sequence = item.seq;
    header.sample_rate = kAudioSampleRate;
    header.n_samples = item.eos ? 0 : (uint32_t) item.samples.size();
    uint8_t header_bytes[kAudioHeaderSize];
    pack_audio_header(header, header_bytes);
    if (!pipe_->write_all(header_bytes, sizeof(header_bytes), 5000, error)) {
        return false;
    }
    if (!item.samples.empty()) {
        const uint8_t * payload = reinterpret_cast<const uint8_t *>(item.samples.data());
        const size_t payload_bytes = item.samples.size() * sizeof(float);
        if (!pipe_->write_all(payload, payload_bytes, 5000, error)) {
            return false;
        }
    }
    return true;
}

void AudioSender::writer_loop() {
    std::unique_lock<std::mutex> lock(mu_);
    for (;;) {
        cv_.wait(lock, [&] { return stop_ || !queue_.empty(); });
        if (stop_ && queue_.empty()) {
            break;
        }
        if (queue_.empty()) {
            continue;
        }
        Item item = std::move(queue_.front());
        queue_.pop_front();
        const size_t bytes = item.samples.size() * sizeof(float);
        queued_bytes_ = queued_bytes_ > bytes ? queued_bytes_ - bytes : 0;

        if (cancelled_.count(item.request_id) != 0) {
            cv_.notify_all();
            continue;
        }
        current_active_ = true;
        current_request_ = item.request_id;
        lock.unlock();

        std::string err;
        const bool ok = send_item(item, err);

        lock.lock();
        current_active_ = false;
        current_request_ = 0;
        if (!ok) {
            failed_ = true;
            error_ = err;
            stop_ = true;
            queue_.clear();
            queued_bytes_ = 0;
            log_error("audio writer failed: " + err);
            cv_.notify_all();
            break;
        }
        cv_.notify_all();
    }
}

void AudioSender::shutdown() {
    {
        std::lock_guard<std::mutex> lock(mu_);
        stop_ = true;
        for (const Item & item : queue_) {
            cancelled_.insert(item.request_id);
        }
    }
    cv_.notify_all();
    if (writer_.joinable()) {
        writer_.join();
    }
    std::lock_guard<std::mutex> lock(mu_);
    queue_.clear();
    queued_bytes_ = 0;
    current_active_ = false;
    current_request_ = 0;
}

}  // namespace chv
