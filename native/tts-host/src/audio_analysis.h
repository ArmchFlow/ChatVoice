#pragma once

#include <string>
#include <vector>

namespace chv {

struct AudioIssue {
    std::string code;
    std::string severity;  // "error" | "warning"
    std::string message;
};

struct AudioMetrics {
    double      duration_sec      = 0.0;  // decoded 24 kHz mono length
    double      source_duration_sec = 0.0;
    int         source_sample_rate = 0;
    int         source_channels    = 0;
    int         source_bits        = 0;
    std::string source_format;            // "PCM16", "PCM24", "F32"
    double      peak               = 0.0;
    double      rms                = 0.0;
    double      clipping_ratio     = 0.0;
    double      silence_ratio      = 0.0;
    double      active_ratio       = 0.0;
    double      dc_offset          = 0.0;
    bool        finite             = true;
};

struct AudioValidation {
    bool                     ok = false;
    std::string              code;     // primary blocking code (empty when ok)
    std::string              message;  // technical English message
    std::vector<AudioIssue>  issues;
    AudioMetrics             metrics;
};

struct DecodedAudio {
    std::vector<float> pcm;  // 24 kHz mono float32
    AudioValidation    validation;
};

// Decodes a WAV file (PCM16 / PCM24 / float32, mono or stereo, any rate) to
// 24 kHz mono float32 and runs validation heuristics. Returns false on decode
// or format failure; validation is still populated with an error issue.
bool decode_wav_file(const std::string & utf8_path, DecodedAudio & out);

// Runs metrics + heuristic rules on arbitrary 24 kHz mono PCM.
AudioValidation analyze_pcm(const std::vector<float> & pcm, int sample_rate, const AudioMetrics & source_info);

// Reference-conditioning summary for voice cloning.
struct ReferenceNormalization {
    bool   applied            = false;
    double input_peak         = 0.0;
    double input_active_rms   = 0.0;
    double gain_db            = 0.0;
    double output_peak        = 0.0;
    double output_active_rms  = 0.0;
};

// Normalizes a 24 kHz mono reference before speaker-embedding / RVQ extraction:
// removes DC offset, lifts active speech RMS to about -20 dBFS and caps peaks at
// -1 dBFS (attenuates loud/hot recordings, never clips). Gain is bounded to
// +30 dB for extremely quiet inputs.
ReferenceNormalization normalize_reference_pcm(std::vector<float> & pcm);

// Safety boost for unusually quiet synthesis output (e.g. legacy clones made
// from unnormalized references): no-op for normal levels, lifts only very quiet
// speech up to about -24 dBFS active RMS with a -1 dBFS peak ceiling.
struct SynthesisLevelNormalization {
    bool   applied           = false;
    double gain_db           = 0.0;
    double input_active_rms  = 0.0;
    double output_active_rms = 0.0;
    double output_peak       = 0.0;
};

SynthesisLevelNormalization boost_quiet_synthesis_pcm(float * samples, size_t n);

}  // namespace chv
