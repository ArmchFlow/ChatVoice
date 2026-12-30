// Upstream helpers (MIT) are included at global scope; they expect global
// linkage names and standard headers outside any namespace.
#include "audio-io.h"

#include "audio_analysis.h"

#include "logger.h"

#include <windows.h>

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace chv {

namespace {

constexpr uint64_t kMaxWavFileBytes = 200ull * 1024ull * 1024ull;

std::wstring utf8_to_wide(const std::string & text) {
    if (text.empty()) {
        return std::wstring();
    }
    const int need = MultiByteToWideChar(CP_UTF8, 0, text.data(), (int) text.size(), nullptr, 0);
    if (need <= 0) {
        return std::wstring();
    }
    std::wstring out((size_t) need, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, text.data(), (int) text.size(), out.data(), need);
    return out;
}

void add_issue(AudioValidation & v, const std::string & code, const std::string & severity,
               const std::string & message) {
    v.issues.push_back(AudioIssue{code, severity, message});
    if (severity == "error" && v.code.empty()) {
        v.code = code;
        v.message = message;
    }
}

void fail_validation(AudioValidation & v, const std::string & code, const std::string & message) {
    v.ok = false;
    v.code = code;
    v.message = message;
    v.issues.clear();
    add_issue(v, code, "error", message);
}

uint16_t rd_u16(const uint8_t * p) { return (uint16_t) (p[0] | ((uint16_t) p[1] << 8)); }
uint32_t rd_u32(const uint8_t * p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24);
}

struct WavHeaderInfo {
    bool     ok = false;
    bool     empty = false;
    uint16_t format_tag = 0;
    int      channels = 0;
    int      sample_rate = 0;
    int      bits = 0;
    uint64_t frames = 0;
    uint64_t data_bytes = 0;
    std::string format_name;
};

// Scans RIFF chunks without loading the file; validates supported PCM subset
// matching the upstream decoder (PCM16/PCM24/F32, mono or stereo).
WavHeaderInfo inspect_wav(const std::wstring & path, std::string & error_code, std::string & error_message) {
    WavHeaderInfo info;
    FILE * fp = _wfopen(path.c_str(), L"rb");
    if (fp == nullptr) {
        error_code = "FILE_NOT_FOUND";
        error_message = "Cannot open the audio file for reading.";
        return info;
    }
    if (_fseeki64(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        error_code = "READ_FAILED";
        error_message = "Cannot seek in the audio file.";
        return info;
    }
    const int64_t file_size = _ftelli64(fp);
    _fseeki64(fp, 0, SEEK_SET);
    if (file_size <= 0 || (uint64_t) file_size > kMaxWavFileBytes) {
        fclose(fp);
        error_code = "FILE_TOO_LARGE";
        error_message = "Audio file is empty or larger than the 200 MB limit.";
        return info;
    }
    uint8_t riff[12];
    if (fread(riff, 1, 12, fp) != 12 || memcmp(riff, "RIFF", 4) != 0 || memcmp(riff + 8, "WAVE", 4) != 0) {
        fclose(fp);
        error_code = "UNSUPPORTED_AUDIO_FORMAT";
        error_message = "Only RIFF/WAVE PCM16, PCM24 or float32 files are supported by this version.";
        return info;
    }

    bool have_fmt = false;
    bool have_data = false;
    uint64_t remaining_limit = (uint64_t) file_size;
    while (_ftelli64(fp) + 8 <= (int64_t) remaining_limit) {
        uint8_t chunk[8];
        if (fread(chunk, 1, 8, fp) != 8) {
            break;
        }
        uint32_t chunk_size = rd_u32(chunk + 4);
        const int64_t chunk_start = _ftelli64(fp);
        if (chunk_start + (int64_t) chunk_size > (int64_t) remaining_limit) {
            chunk_size = (uint32_t) std::max<int64_t>(0, (int64_t) remaining_limit - chunk_start);
        }
        if (memcmp(chunk, "fmt ", 4) == 0) {
            uint8_t fmt[64];
            const uint32_t to_read = std::min<uint32_t>(chunk_size, (uint32_t) sizeof(fmt));
            if (to_read < 16 || fread(fmt, 1, to_read, fp) != to_read) {
                fclose(fp);
                error_code = "INVALID_WAV";
                error_message = "WAV fmt chunk is truncated.";
                return info;
            }
            uint16_t tag = rd_u16(fmt + 0);
            info.channels = (int) rd_u16(fmt + 2);
            info.sample_rate = (int) rd_u32(fmt + 4);
            info.bits = (int) rd_u16(fmt + 14);
            if (tag == 0xFFFE && to_read >= 40) {
                const uint16_t sub = rd_u16(fmt + 24);
                if (sub == 1 || sub == 3) {
                    tag = sub;
                }
            }
            info.format_tag = tag;
            have_fmt = true;
            const int64_t consumed = (int64_t) chunk_size - (int64_t) to_read;
            if (consumed > 0) {
                _fseeki64(fp, consumed + (chunk_size & 1u), SEEK_CUR);
            } else if (chunk_size & 1u) {
                _fseeki64(fp, 1, SEEK_CUR);
            }
        } else if (memcmp(chunk, "data", 4) == 0) {
            info.data_bytes = chunk_size;
            have_data = true;
            break;
        } else {
            int64_t skip = (int64_t) chunk_size + (chunk_size & 1u);
            if (_fseeki64(fp, skip, SEEK_CUR) != 0) {
                break;
            }
        }
    }
    fclose(fp);

    if (!have_fmt || !have_data) {
        error_code = "INVALID_WAV";
        error_message = "WAV file has no fmt or data chunk.";
        return info;
    }
    if (info.channels != 1 && info.channels != 2) {
        error_code = "UNSUPPORTED_AUDIO_FORMAT";
        error_message = "Only mono or stereo WAV files are supported.";
        return info;
    }
    if (info.sample_rate < 8000 || info.sample_rate > 192000) {
        error_code = "UNSUPPORTED_AUDIO_FORMAT";
        error_message = "Unsupported WAV sample rate.";
        return info;
    }
    if (info.format_tag == 1 && info.bits == 16) {
        info.format_name = "PCM16";
    } else if (info.format_tag == 1 && info.bits == 24) {
        info.format_name = "PCM24";
    } else if (info.format_tag == 3 && info.bits == 32) {
        info.format_name = "F32";
    } else {
        error_code = "UNSUPPORTED_AUDIO_FORMAT";
        error_message = "Unsupported WAV encoding: use PCM16, PCM24 or float32.";
        return info;
    }
    const uint64_t frame_bytes = (uint64_t) info.channels * (uint64_t) (info.bits / 8);
    info.frames = frame_bytes > 0 ? info.data_bytes / frame_bytes : 0;
    info.ok = true;
    info.empty = info.frames == 0;
    return info;
}

}  // namespace

AudioValidation analyze_pcm(const std::vector<float> & pcm, int sample_rate, const AudioMetrics & source_info) {
    AudioValidation v;
    v.metrics = source_info;
    AudioMetrics & m = v.metrics;
    m.duration_sec = sample_rate > 0 ? (double) pcm.size() / (double) sample_rate : 0.0;
    if (pcm.empty()) {
        fail_validation(v, "EMPTY_AUDIO", "The audio contains no samples.");
        return v;
    }

    const size_t n = pcm.size();
    double sum = 0.0;
    double sum_sq = 0.0;
    double peak = 0.0;
    size_t clipped = 0;
    size_t non_finite = 0;
    for (float f : pcm) {
        if (!std::isfinite(f)) {
            non_finite++;
            continue;
        }
        const double x = (double) f;
        sum += x;
        sum_sq += x * x;
        const double a = std::fabs(x);
        if (a > peak) {
            peak = a;
        }
        if (a >= 0.999) {
            clipped++;
        }
    }
    if (non_finite > 0) {
        m.finite = false;
        fail_validation(v, "INVALID_AUDIO", "The audio contains non-finite samples.");
        return v;
    }
    const double mean = sum / (double) n;
    const double rms = std::sqrt(sum_sq / (double) n);
    m.peak = peak;
    m.rms = rms;
    m.dc_offset = mean;
    m.clipping_ratio = (double) clipped / (double) n;

    // 20 ms energy frames for silence/speech activity heuristics.
    const size_t frame_len = (size_t) std::max(1, sample_rate / 50);
    size_t frames = 0;
    size_t silent_frames = 0;
    size_t active_frames = 0;
    for (size_t start = 0; start < n; start += frame_len) {
        const size_t end = std::min(n, start + frame_len);
        double fsq = 0.0;
        size_t cnt = 0;
        for (size_t i = start; i < end; i++) {
            const double x = (double) pcm[i];
            fsq += x * x;
            cnt++;
        }
        const double frms = std::sqrt(fsq / (double) std::max<size_t>(1, cnt));
        frames++;
        if (frms < 0.0015) {
            silent_frames++;
        }
        if (frms >= 0.006) {
            active_frames++;
        }
    }
    m.silence_ratio = frames > 0 ? (double) silent_frames / (double) frames : 0.0;
    m.active_ratio = frames > 0 ? (double) active_frames / (double) frames : 0.0;

    char buf[256];
    if (m.duration_sec < 2.0) {
        std::snprintf(buf, sizeof(buf), "Recording is too short (%.2f s). Use 5-15 s of clean speech.", m.duration_sec);
        add_issue(v, "TOO_SHORT", "error", buf);
    } else if (m.duration_sec < 4.0) {
        std::snprintf(buf, sizeof(buf), "Recording is short (%.2f s); 5-15 s gives better speaker detail.",
                      m.duration_sec);
        add_issue(v, "SHORT", "warning", buf);
    }
    if (m.duration_sec > 60.0) {
        add_issue(v, "TOO_LONG", "error", "Recording is longer than 60 s; trim it to 5-15 s.");
    } else if (m.duration_sec > 30.0) {
        add_issue(v, "LONG", "warning", "Recording is longer than 30 s; 5-15 s is recommended.");
    }
    if (m.peak < 0.0005 || m.rms < 0.0002) {
        add_issue(v, "SILENT", "error", "Audio is effectively silent.");
    } else if (m.rms < 0.00316) {
        add_issue(v, "TOO_QUIET", "error",
                  "Audio is too quiet (below about -50 dBFS RMS). Move closer to the microphone or raise input gain.");
    } else if (m.rms < 0.012) {
        add_issue(v, "LOW_VOLUME", "warning", "Volume is low; a louder recording improves speaker detail.");
    }
    if (m.clipping_ratio > 0.30) {
        add_issue(v, "HEAVY_CLIPPING", "error",
                  "A large part of the recording is clipped. Reduce input gain and re-record.");
    } else if (m.clipping_ratio > 0.005) {
        add_issue(v, "CLIPPING", "warning",
                  "Parts of the recording may be clipped. Reduce input gain to avoid distortion.");
    }
    if (m.silence_ratio > 0.90) {
        add_issue(v, "MOSTLY_SILENCE", "error", "Most of the recording is silence. Trim pauses or re-record.");
    } else if (m.silence_ratio > 0.65) {
        add_issue(v, "EXCESSIVE_SILENCE", "warning",
                  "Much of the recording is silence. Trim leading and trailing pauses.");
    }
    if (frames > 0 && m.active_ratio < 0.03) {
        add_issue(v, "NO_SPEECH", "error",
                  "No clear speech activity detected. Use a recording with one person speaking clearly.");
    } else if (frames > 0 && m.active_ratio < 0.10) {
        add_issue(v, "LITTLE_SPEECH", "warning", "Only a small part of the recording contains speech.");
    }
    if (std::fabs(m.dc_offset) > 0.02) {
        add_issue(v, "DC_OFFSET", "warning", "Recording has a noticeable DC offset; it may reduce quality.");
    }

    bool has_error = false;
    for (const auto & issue : v.issues) {
        if (issue.severity == "error") {
            has_error = true;
            if (v.code.empty()) {
                v.code = issue.code;
                v.message = issue.message;
            }
        }
    }
    v.ok = !has_error;
    return v;
}

bool decode_wav_file(const std::string & utf8_path, DecodedAudio & out) {
    out.pcm.clear();
    out.validation = AudioValidation{};
    if (utf8_path.empty()) {
        fail_validation(out.validation, "INVALID_PATH", "Audio path is empty.");
        return false;
    }
    const std::wstring wpath = utf8_to_wide(utf8_path);
    if (wpath.empty()) {
        fail_validation(out.validation, "INVALID_PATH", "Audio path is not valid UTF-8.");
        return false;
    }
    WIN32_FILE_ATTRIBUTE_DATA attrs{};
    if (!GetFileAttributesExW(wpath.c_str(), GetFileExInfoStandard, &attrs)) {
        fail_validation(out.validation, "FILE_NOT_FOUND", "Cannot access the audio file.");
        return false;
    }
    if (attrs.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) {
        fail_validation(out.validation, "FILE_NOT_FOUND", "Audio path points to a directory.");
        return false;
    }

    std::string hdr_code;
    std::string hdr_msg;
    WavHeaderInfo info = inspect_wav(wpath, hdr_code, hdr_msg);
    if (!info.ok) {
        fail_validation(out.validation, hdr_code, hdr_msg);
        return false;
    }
    AudioMetrics source;
    source.source_format = "WAV " + info.format_name;
    source.source_sample_rate = info.sample_rate;
    source.source_channels = info.channels;
    source.source_bits = info.bits;
    source.source_duration_sec =
        info.sample_rate > 0 ? (double) info.frames / (double) info.sample_rate : 0.0;

    if (info.empty) {
        fail_validation(out.validation, "EMPTY_AUDIO", "The WAV file contains no audio frames.");
        out.validation.metrics = source;
        out.validation.metrics.duration_sec = 0.0;
        return false;
    }

    // Upstream WAV reader + Kaiser resampler + mono downmix (24 kHz target).
    int T = 0;
    float * mono = audio_read_mono(utf8_path.c_str(), 24000, &T);
    if (mono == nullptr || T <= 0) {
        if (mono != nullptr) {
            std::free(mono);
        }
        fail_validation(out.validation, "DECODE_FAILED", "Failed to decode the WAV file.");
        return false;
    }
    out.pcm.assign(mono, mono + T);
    std::free(mono);

    out.validation = analyze_pcm(out.pcm, 24000, source);
    return true;
}

ReferenceNormalization normalize_reference_pcm(std::vector<float> & pcm) {
    ReferenceNormalization r;
    if (pcm.empty()) {
        return r;
    }
    const size_t n = pcm.size();
    double mean = 0.0;
    for (float v : pcm) {
        if (std::isfinite(v)) {
            mean += (double) v;
        }
    }
    mean /= (double) n;

    const size_t frame_len = 480;  // 20 ms at 24 kHz
    auto measure = [&](double & peak, double & active_rms) {
        peak = 0.0;
        double active_sq = 0.0;
        double all_sq = 0.0;
        size_t active_n = 0;
        size_t pos = 0;
        while (pos < n) {
            const size_t take = std::min(frame_len, n - pos);
            double fsq = 0.0;
            for (size_t i = 0; i < take; i++) {
                const double x = (double) pcm[pos + i];
                const double a = std::abs(x);
                if (a > peak) {
                    peak = a;
                }
                fsq += x * x;
                all_sq += x * x;
            }
            if (take > 0) {
                const double frms = std::sqrt(fsq / (double) take);
                if (frms >= 0.006) {
                    active_sq += fsq;
                    active_n += take;
                }
            }
            pos += take;
        }
        if (active_n > 0) {
            active_rms = std::sqrt(active_sq / (double) active_n);
        } else {
            active_rms = std::sqrt(all_sq / (double) n);
        }
    };

    for (size_t i = 0; i < n; i++) {
        pcm[i] = (float) (((double) pcm[i]) - mean);
    }
    measure(r.input_peak, r.input_active_rms);
    r.applied = true;
    if (r.input_peak < 1e-9 || !std::isfinite(r.input_peak)) {
        return r;
    }

    const double kTargetActiveRms = 0.1;       // -20 dBFS
    const double kPeakCeiling = 0.89125094;    // -1 dBFS
    const double kMaxBoost = 31.6227766;       // +30 dB
    double gain = r.input_active_rms > 1e-9 ? (kTargetActiveRms / r.input_active_rms) : 1.0;
    const double peak_gain = kPeakCeiling / r.input_peak;
    if (gain > peak_gain) {
        gain = peak_gain;
    }
    if (gain > kMaxBoost) {
        gain = kMaxBoost;
    }
    if (gain < 0.0 || !std::isfinite(gain)) {
        gain = 1.0;
    }
    if (std::abs(gain - 1.0) > 1e-4) {
        for (float & v : pcm) {
            v = (float) ((double) v * gain);
        }
    }
    r.gain_db = 20.0 * std::log10(std::max(gain, 1e-9));
    measure(r.output_peak, r.output_active_rms);
    return r;
}

SynthesisLevelNormalization boost_quiet_synthesis_pcm(float * samples, size_t n) {
    SynthesisLevelNormalization r;
    if (samples == nullptr || n == 0) {
        return r;
    }
    const size_t frame_len = 480;
    auto measure = [&](double & peak, double & active_rms) {
        peak = 0.0;
        double active_sq = 0.0;
        size_t active_n = 0;
        size_t pos = 0;
        while (pos < n) {
            const size_t take = std::min(frame_len, n - pos);
            double fsq = 0.0;
            for (size_t i = 0; i < take; i++) {
                const double x = (double) samples[pos + i];
                const double a = std::abs(x);
                if (a > peak) {
                    peak = a;
                }
                fsq += x * x;
            }
            if (take > 0) {
                const double frms = std::sqrt(fsq / (double) take);
                if (frms >= 0.006) {
                    active_sq += fsq;
                    active_n += take;
                }
            }
            pos += take;
        }
        active_rms = active_n > 0 ? std::sqrt(active_sq / (double) active_n) : 0.0;
    };

    double peak = 0.0;
    double active_rms = 0.0;
    measure(peak, active_rms);
    r.input_active_rms = active_rms;
    const double kQuietThreshold = 0.045;   // about -27 dBFS active RMS
    const double kMinSpeech = 0.004;        // do not amplify near-silence/noise
    if (active_rms < kMinSpeech || active_rms >= kQuietThreshold || peak < 1e-6) {
        return r;
    }
    const double kTargetActiveRms = 0.0630957;  // -24 dBFS
    const double kPeakCeiling = 0.89125094;     // -1 dBFS
    double gain = kTargetActiveRms / active_rms;
    const double peak_gain = kPeakCeiling / peak;
    if (gain > peak_gain) {
        gain = peak_gain;
    }
    if (gain > 4.0) {
        gain = 4.0;
    }
    if (gain <= 1.02 || !std::isfinite(gain)) {
        return r;
    }
    for (size_t i = 0; i < n; i++) {
        samples[i] = (float) ((double) samples[i] * gain);
    }
    r.applied = true;
    r.gain_db = 20.0 * std::log10(gain);
    measure(r.output_peak, r.output_active_rms);
    return r;
}

}  // namespace chv
