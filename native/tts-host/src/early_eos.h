#pragma once

#include <string>

namespace chv {

// Plausibility guard for Q8_0 talker early EOS.
// - guarded: every non-empty message is eligible for duration checks/retries.
// - auto_buffered: long messages are forced into buffered mode automatically.
//   Short messages keep streaming by default for low latency; callers that need
//   the retry guard (e.g. the Minecraft client) request buffer=true explicitly.
struct EarlyEosPolicy {
    bool   guarded          = false;
    bool   auto_buffered    = false;
    int    words            = 0;
    int    chars            = 0;
    double expected_sec     = 0.0;
    double threshold_sec    = 0.0;
    int    max_attempts     = 1;
};

EarlyEosPolicy evaluate_early_eos_policy(const std::string & normalized_text);
bool           audio_is_suspiciously_short(const EarlyEosPolicy & policy, double audio_sec);

}  // namespace chv
