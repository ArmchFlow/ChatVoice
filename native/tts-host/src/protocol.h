#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace chv {

constexpr uint32_t kControlMaxJsonBytes = 1024 * 1024;  // 1 MiB
constexpr uint16_t kProtocolVersion     = 1;
constexpr uint32_t kAudioSampleRate     = 24000;
constexpr uint8_t  kAudioFormatF32LE    = 1;
constexpr uint8_t  kAudioChannelsMono   = 1;
constexpr size_t   kAudioHeaderSize     = 32;
constexpr uint32_t kAudioMagic          = 0x31415643u;  // bytes 'C','V','A','1' little endian

struct AudioFrameHeader {
    uint8_t  version      = 1;
    uint8_t  flags        = 0;  // bit 0: EOS
    uint8_t  sample_format = kAudioFormatF32LE;
    uint8_t  channels     = kAudioChannelsMono;
    uint64_t request_id   = 0;
    uint32_t sequence     = 0;
    uint32_t sample_rate  = kAudioSampleRate;
    uint32_t n_samples    = 0;
};

constexpr uint8_t kAudioFlagEos = 0x01;

void pack_audio_header(const AudioFrameHeader & header, uint8_t out[kAudioHeaderSize]);
bool unpack_audio_header(const uint8_t in[kAudioHeaderSize], AudioFrameHeader & out);

std::string pack_control_frame(const std::string & json);
bool unpack_control_length(const uint8_t len_bytes[4], uint32_t & out_len);

// Strict standard base64 (RFC 4648 alphabet, padding optional on decode).
std::string base64_encode(const uint8_t * data, size_t size);
std::string base64_encode(const std::vector<uint8_t> & data);
bool base64_decode(const std::string & text, std::vector<uint8_t> & out, std::string & error);

bool constant_time_equal(const std::string & a, const std::string & b);

// UTF-8 text helpers used by synthesis normalization and validation.
bool is_valid_utf8(const std::string & text);
// Required by the model metadata: Unicode Zs, U+2028, U+2029 -> U+0020; remove U+200B.
// Also maps CR/LF/TAB to space and collapses runs of ASCII spaces (word order preserved).
std::string normalize_for_tts(const std::string & text);
// Model-facing text: the normalized utterance with ensured terminal
// punctuation. Chat lines without a final . ! ? ... made Qwen3-TTS end
// early at the last word (more often on ICL clones); a final period keeps the
// text/speech alignment through the last syllable.
std::string prepare_model_text(const std::string & normalized);
std::string trim_ascii(const std::string & text);
bool is_valid_voice_id(const std::string & id);
int count_words_utf8(const std::string & text);

}  // namespace chv
