#include "early_eos.h"

#include "protocol.h"

namespace chv {

namespace {
// Long prompts are auto-buffered and use a conservative speech-rate model.
// Measured complete 32-word and 36-word Russian/mixed phrases run at ~2.3-2.8 words/s;
// 2.8 words/s previously allowed an 11.84 s rendering (missing a whole 9-word final
// sentence) past the 0.90 threshold. 2.5 words/s puts the threshold above such cuts
// while complete outputs still clear it.
constexpr int    kAutoBufferedMinWords = 30;
constexpr double kWordsPerSec          = 2.5;
constexpr double kBaseSec              = 0.25;
constexpr double kLongThresholdFrac    = 0.90;
constexpr int    kMaxLongAttempts      = 2;

// Short chat lines use a character-based model: 0.35 s base + 0.06 s per
// non-space codepoint, retrying with alternate seeds when the result is
// suspiciously short (e.g. a 6-char word like "Амогус" must not stop at 0.2 s).
// 0.85: complete outputs measured at >= 0.75 of the estimate (the shortest
// ASR-complete cases were still suspect), the flag fires on ~2% of normal
// lines and on clipped endings (e.g. "завтра ... на горе" cut at 0.83).
constexpr double kShortBaseSec         = 0.35;
constexpr double kShortSecPerChar      = 0.06;
constexpr double kShortThresholdFrac   = 0.85;
constexpr int    kMaxShortAttempts     = 4;

int count_nonspace_codepoints(const std::string & text) {
    int count = 0;
    for (unsigned char c : text) {
        if ((c & 0xC0) == 0x80) {
            continue;  // UTF-8 continuation byte
        }
        if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
            continue;
        }
        count++;
    }
    return count;
}
}  // namespace

EarlyEosPolicy evaluate_early_eos_policy(const std::string & normalized_text) {
    EarlyEosPolicy p;
    p.words = count_words_utf8(normalized_text);
    p.chars = count_nonspace_codepoints(normalized_text);
    p.guarded = p.words >= 1;
    p.auto_buffered = p.words >= kAutoBufferedMinWords;
    if (p.words >= kAutoBufferedMinWords) {
        p.expected_sec = (double) p.words / kWordsPerSec + kBaseSec;
        p.threshold_sec = kLongThresholdFrac * p.expected_sec;
        p.max_attempts = kMaxLongAttempts;
    } else {
        p.expected_sec = kShortBaseSec + (double) p.chars * kShortSecPerChar;
        p.threshold_sec = kShortThresholdFrac * p.expected_sec;
        p.max_attempts = kMaxShortAttempts;
    }
    return p;
}

bool audio_is_suspiciously_short(const EarlyEosPolicy & policy, double audio_sec) {
    if (!policy.guarded) {
        return false;
    }
    return audio_sec < policy.threshold_sec;
}

}  // namespace chv
