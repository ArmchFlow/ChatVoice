#include "protocol.h"

#include <algorithm>
#include <cstring>

namespace chv {

void pack_audio_header(const AudioFrameHeader & h, uint8_t out[kAudioHeaderSize]) {
    for (size_t i = 0; i < kAudioHeaderSize; i++) {
        out[i] = 0;
    }
    // bytes 0..3: magic 'C','V','A','1'
    out[0] = 'C';
    out[1] = 'V';
    out[2] = 'A';
    out[3] = '1';
    out[4] = h.version;
    out[5] = h.flags;
    out[6] = h.sample_format;
    out[7] = h.channels;

    auto put_u32 = [&](size_t off, uint32_t v) {
        out[off + 0] = (uint8_t) (v & 0xFFu);
        out[off + 1] = (uint8_t) ((v >> 8) & 0xFFu);
        out[off + 2] = (uint8_t) ((v >> 16) & 0xFFu);
        out[off + 3] = (uint8_t) ((v >> 24) & 0xFFu);
    };
    auto put_u64 = [&](size_t off, uint64_t v) {
        for (int i = 0; i < 8; i++) {
            out[off + (size_t) i] = (uint8_t) ((v >> (8 * i)) & 0xFFu);
        }
    };
    put_u64(8, h.request_id);
    put_u32(16, h.sequence);
    put_u32(20, h.sample_rate);
    put_u32(24, h.n_samples);
    // 28..31 reserved (already zero)
}

bool unpack_audio_header(const uint8_t in[kAudioHeaderSize], AudioFrameHeader & h) {
    if (in[0] != 'C' || in[1] != 'V' || in[2] != 'A' || in[3] != '1') {
        return false;
    }
    auto get_u32 = [&](size_t off) -> uint32_t {
        return (uint32_t) in[off] | ((uint32_t) in[off + 1] << 8) | ((uint32_t) in[off + 2] << 16) |
               ((uint32_t) in[off + 3] << 24);
    };
    auto get_u64 = [&](size_t off) -> uint64_t {
        uint64_t v = 0;
        for (int i = 0; i < 8; i++) {
            v |= ((uint64_t) in[off + (size_t) i]) << (8 * i);
        }
        return v;
    };
    h.version = in[4];
    h.flags = in[5];
    h.sample_format = in[6];
    h.channels = in[7];
    h.request_id = get_u64(8);
    h.sequence = get_u32(16);
    h.sample_rate = get_u32(20);
    h.n_samples = get_u32(24);
    return true;
}

std::string pack_control_frame(const std::string & json) {
    uint32_t len = (uint32_t) json.size();
    std::string out;
    out.resize(4 + json.size());
    out[0] = (char) (len & 0xFFu);
    out[1] = (char) ((len >> 8) & 0xFFu);
    out[2] = (char) ((len >> 16) & 0xFFu);
    out[3] = (char) ((len >> 24) & 0xFFu);
    if (!json.empty()) {
        std::memcpy(&out[4], json.data(), json.size());
    }
    return out;
}

bool unpack_control_length(const uint8_t len_bytes[4], uint32_t & out_len) {
    uint32_t len = (uint32_t) len_bytes[0] | ((uint32_t) len_bytes[1] << 8) |
                   ((uint32_t) len_bytes[2] << 16) | ((uint32_t) len_bytes[3] << 24);
    if (len == 0 || len > kControlMaxJsonBytes) {
        return false;
    }
    out_len = len;
    return true;
}

static const char kB64Alphabet[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

std::string base64_encode(const uint8_t * data, size_t size) {
    std::string out;
    out.reserve(((size + 2) / 3) * 4);
    size_t i = 0;
    while (i + 3 <= size) {
        uint32_t v = ((uint32_t) data[i] << 16) | ((uint32_t) data[i + 1] << 8) | (uint32_t) data[i + 2];
        out.push_back(kB64Alphabet[(v >> 18) & 0x3F]);
        out.push_back(kB64Alphabet[(v >> 12) & 0x3F]);
        out.push_back(kB64Alphabet[(v >> 6) & 0x3F]);
        out.push_back(kB64Alphabet[v & 0x3F]);
        i += 3;
    }
    if (i < size) {
        uint32_t v = (uint32_t) data[i] << 16;
        if (i + 1 < size) {
            v |= (uint32_t) data[i + 1] << 8;
        }
        out.push_back(kB64Alphabet[(v >> 18) & 0x3F]);
        out.push_back(kB64Alphabet[(v >> 12) & 0x3F]);
        out.push_back(i + 1 < size ? kB64Alphabet[(v >> 6) & 0x3F] : '=');
        out.push_back('=');
    }
    return out;
}

std::string base64_encode(const std::vector<uint8_t> & data) {
    return base64_encode(data.data(), data.size());
}

static int b64_value(unsigned char c) {
    if (c >= 'A' && c <= 'Z') return c - 'A';
    if (c >= 'a' && c <= 'z') return c - 'a' + 26;
    if (c >= '0' && c <= '9') return c - '0' + 52;
    if (c == '+') return 62;
    if (c == '/') return 63;
    return -1;
}

bool base64_decode(const std::string & text, std::vector<uint8_t> & out, std::string & error) {
    out.clear();
    if (text.empty()) {
        error = "empty base64 payload";
        return false;
    }
    size_t len = text.size();
    // Strip surrounding ASCII whitespace (some encoders wrap lines).
    size_t begin = 0;
    size_t end = len;
    while (begin < end && (text[begin] == ' ' || text[begin] == '\r' || text[begin] == '\n' || text[begin] == '\t')) {
        begin++;
    }
    while (end > begin && (text[end - 1] == ' ' || text[end - 1] == '\r' || text[end - 1] == '\n' || text[end - 1] == '\t')) {
        end--;
    }
    if (begin == end) {
        error = "empty base64 payload";
        return false;
    }
    size_t n = end - begin;
    size_t pad = 0;
    if (text[end - 1] == '=') {
        pad++;
        if (n >= 2 && text[end - 2] == '=') {
            pad++;
        }
    }
    if (pad > 0 && n % 4 != 0) {
        error = "invalid base64 padding";
        return false;
    }
    if (n % 4 == 1) {
        error = "invalid base64 length";
        return false;
    }
    out.reserve((n / 4) * 3 + 3);
    uint32_t acc = 0;
    int bits = 0;
    for (size_t i = begin; i < end; i++) {
        unsigned char c = (unsigned char) text[i];
        if (c == '=') {
            if (i < end - pad) {
                error = "unexpected '=' in base64 payload";
                return false;
            }
            continue;
        }
        int v = b64_value(c);
        if (v < 0) {
            error = "invalid character in base64 payload";
            return false;
        }
        // Whitespace inside base64 is tolerated.
        acc = (acc << 6) | (uint32_t) v;
        bits += 6;
        if (bits >= 8) {
            bits -= 8;
            out.push_back((uint8_t) ((acc >> bits) & 0xFFu));
        }
    }
    if (bits > 0) {
        // Remaining low bits must be zero for canonical encoding.
        if ((acc & ((1u << bits) - 1u)) != 0) {
            error = "non-zero base64 trailing bits";
            out.clear();
            return false;
        }
    }
    return true;
}

bool constant_time_equal(const std::string & a, const std::string & b) {
    if (a.size() != b.size()) {
        return false;
    }
    unsigned char diff = 0;
    for (size_t i = 0; i < a.size(); i++) {
        diff |= (unsigned char) (a[i] ^ b[i]);
    }
    return diff == 0;
}

bool is_valid_utf8(const std::string & text) {
    const unsigned char * s = (const unsigned char *) text.data();
    size_t i = 0;
    size_t n = text.size();
    while (i < n) {
        unsigned char c = s[i];
        if (c < 0x80) {
            i += 1;
        } else if ((c & 0xE0) == 0xC0) {
            if (i + 1 >= n || (s[i + 1] & 0xC0) != 0x80) return false;
            uint32_t cp = ((uint32_t) (c & 0x1F) << 6) | (s[i + 1] & 0x3F);
            if (cp < 0x80) return false;
            i += 2;
        } else if ((c & 0xF0) == 0xE0) {
            if (i + 2 >= n || (s[i + 1] & 0xC0) != 0x80 || (s[i + 2] & 0xC0) != 0x80) return false;
            uint32_t cp = ((uint32_t) (c & 0x0F) << 12) | ((uint32_t) (s[i + 1] & 0x3F) << 6) | (s[i + 2] & 0x3F);
            if (cp < 0x800 || (cp >= 0xD800 && cp <= 0xDFFF)) return false;
            i += 3;
        } else if ((c & 0xF8) == 0xF0) {
            if (i + 3 >= n || (s[i + 1] & 0xC0) != 0x80 || (s[i + 2] & 0xC0) != 0x80 || (s[i + 3] & 0xC0) != 0x80) {
                return false;
            }
            uint32_t cp = ((uint32_t) (c & 0x07) << 18) | ((uint32_t) (s[i + 1] & 0x3F) << 12) |
                          ((uint32_t) (s[i + 2] & 0x3F) << 6) | (s[i + 3] & 0x3F);
            if (cp < 0x10000 || cp > 0x10FFFF) return false;
            i += 4;
        } else {
            return false;
        }
    }
    return true;
}

std::string trim_ascii(const std::string & text) {
    size_t begin = 0;
    size_t end = text.size();
    while (begin < end && (text[begin] == ' ' || text[begin] == '\t' || text[begin] == '\r' || text[begin] == '\n')) {
        begin++;
    }
    while (end > begin && (text[end - 1] == ' ' || text[end - 1] == '\t' || text[end - 1] == '\r' || text[end - 1] == '\n')) {
        end--;
    }
    return text.substr(begin, end - begin);
}

bool is_valid_voice_id(const std::string & id) {
    if (id.empty() || id.size() > 64) {
        return false;
    }
    for (unsigned char c : id) {
        const bool ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
                        c == '_' || c == '-' || c == '.';
        if (!ok) {
            return false;
        }
    }
    return true;
}

// Decode one UTF-8 codepoint at s[i]; advances i. Returns 0xFFFD on invalid input.
static uint32_t next_codepoint(const std::string & text, size_t & i) {
    const unsigned char * s = (const unsigned char *) text.data();
    const size_t n = text.size();
    if (i >= n) {
        return 0;
    }
    unsigned char c = s[i];
    if (c < 0x80) {
        i += 1;
        return c;
    }
    auto cont = [&](size_t k) { return i + k < n && (s[i + k] & 0xC0) == 0x80; };
    if ((c & 0xE0) == 0xC0 && cont(1)) {
        uint32_t cp = ((uint32_t) (c & 0x1F) << 6) | (s[i + 1] & 0x3F);
        i += 2;
        return cp >= 0x80 ? cp : 0xFFFD;
    }
    if ((c & 0xF0) == 0xE0 && cont(1) && cont(2)) {
        uint32_t cp = ((uint32_t) (c & 0x0F) << 12) | ((uint32_t) (s[i + 1] & 0x3F) << 6) | (s[i + 2] & 0x3F);
        i += 3;
        return (cp >= 0x800 && !(cp >= 0xD800 && cp <= 0xDFFF)) ? cp : 0xFFFD;
    }
    if ((c & 0xF8) == 0xF0 && cont(1) && cont(2) && cont(3)) {
        uint32_t cp = ((uint32_t) (c & 0x07) << 18) | ((uint32_t) (s[i + 1] & 0x3F) << 12) |
                      ((uint32_t) (s[i + 2] & 0x3F) << 6) | (s[i + 3] & 0x3F);
        i += 4;
        return (cp >= 0x10000 && cp <= 0x10FFFF) ? cp : 0xFFFD;
    }
    i += 1;
    return 0xFFFD;
}

static void append_utf8(std::string & out, uint32_t cp) {
    if (cp < 0x80) {
        out.push_back((char) cp);
    } else if (cp < 0x800) {
        out.push_back((char) (0xC0 | (cp >> 6)));
        out.push_back((char) (0x80 | (cp & 0x3F)));
    } else if (cp < 0x10000) {
        out.push_back((char) (0xE0 | (cp >> 12)));
        out.push_back((char) (0x80 | ((cp >> 6) & 0x3F)));
        out.push_back((char) (0x80 | (cp & 0x3F)));
    } else {
        out.push_back((char) (0xF0 | (cp >> 18)));
        out.push_back((char) (0x80 | ((cp >> 12) & 0x3F)));
        out.push_back((char) (0x80 | ((cp >> 6) & 0x3F)));
        out.push_back((char) (0x80 | (cp & 0x3F)));
    }
}

static bool is_unicode_space(uint32_t cp) {
    if (cp == 0x20 || cp == 0x09 || cp == 0x0A || cp == 0x0D) {
        return true;
    }
    if (cp >= 0x2000 && cp <= 0x200A) {
        return true;
    }
    switch (cp) {
        case 0x0085:
        case 0x00A0:
        case 0x1680:
        case 0x2028:
        case 0x2029:
        case 0x202F:
        case 0x205F:
        case 0x3000:
            return true;
        default:
            return false;
    }
}

std::string normalize_for_tts(const std::string & text) {
    std::string out;
    out.reserve(text.size());
    size_t i = 0;
    bool pending_space = false;
    bool emitted_any = false;
    while (i < text.size()) {
        uint32_t cp = next_codepoint(text, i);
        if (cp == 0x200B) {
            continue;  // zero width space: drop entirely
        }
        if (is_unicode_space(cp)) {
            if (emitted_any) {
                pending_space = true;
            }
            continue;
        }
        if (pending_space) {
            out.push_back(' ');
            pending_space = false;
        }
        append_utf8(out, cp);
        emitted_any = true;
    }
    return out;
}

static bool is_terminal_punctuation(uint32_t cp) {
    switch (cp) {
        case '.':        // FULL STOP
        case '!':        // EXCLAMATION MARK
        case '?':        // QUESTION MARK
        case 0x2026:     // HORIZONTAL ELLIPSIS
        case 0x3002:     // IDEOGRAPHIC FULL STOP
        case 0xFF01:     // FULLWIDTH EXCLAMATION MARK
        case 0xFF1F:     // FULLWIDTH QUESTION MARK
            return true;
        default:
            return false;
    }
}

static bool is_closing_quote_or_bracket(uint32_t cp) {
    switch (cp) {
        case '"':
        case '\'':
        case ')':
        case ']':
        case '}':
        case 0x00BB:     // »
        case 0x2019:     // ’
        case 0x201D:     // ”
        case 0x300D:     // 」
        case 0x300F:     // 』
        case 0xFF09:     // ）
            return true;
        default:
            return false;
    }
}

static bool is_weak_trailing_punctuation(uint32_t cp) {
    switch (cp) {
        case ',':
        case ';':
        case ':':
        case '-':
        case 0x2013:     // –
        case 0x2014:     // —
            return true;
        default:
            return false;
    }
}

std::string prepare_model_text(const std::string & normalized) {
    if (normalized.empty()) {
        return normalized;
    }
    std::vector<uint32_t> cps;
    cps.reserve(normalized.size());
    size_t i = 0;
    while (i < normalized.size()) {
        cps.push_back(next_codepoint(normalized, i));
    }
    size_t k = cps.size();
    while (k > 0 && is_closing_quote_or_bracket(cps[k - 1])) {
        k--;
    }
    if (k == 0 || is_terminal_punctuation(cps[k - 1])) {
        return normalized;
    }
    size_t w = k;
    while (w > 0 && is_weak_trailing_punctuation(cps[w - 1])) {
        w--;
    }
    if (w == 0) {
        return normalized;
    }
    std::string out;
    out.reserve(normalized.size() + 1);
    for (size_t j = 0; j < w; j++) {
        append_utf8(out, cps[j]);
    }
    out.push_back('.');
    for (size_t j = k; j < cps.size(); j++) {
        append_utf8(out, cps[j]);
    }
    return out;
}

int count_words_utf8(const std::string & text) {
    int words = 0;
    bool in_word = false;
    size_t i = 0;
    while (i < text.size()) {
        uint32_t cp = next_codepoint(text, i);
        bool space = is_unicode_space(cp);
        if (!space && !in_word) {
            words++;
            in_word = true;
        } else if (space) {
            in_word = false;
        }
    }
    return words;
}

}  // namespace chv
