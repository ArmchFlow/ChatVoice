#include "voice_registry.h"

#include "protocol.h"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace chv {

namespace {

uint32_t read_bit(const std::vector<uint8_t> & bytes, size_t bit_index) {
    return (bytes[bit_index / 8] >> (bit_index % 8)) & 1u;
}

void write_bit(std::vector<uint8_t> & bytes, size_t bit_index, uint32_t value) {
    if (value & 1u) {
        bytes[bit_index / 8] |= (uint8_t) (1u << (bit_index % 8));
    }
}

}  // namespace

bool pack_rvq_codes(const std::vector<int32_t> & codes, int num_codebooks, int frames, std::vector<uint8_t> & out,
                    std::string & error) {
    out.clear();
    if (num_codebooks <= 0 || frames <= 0) {
        error = "invalid RVQ dimensions";
        return false;
    }
    const size_t expected = (size_t) num_codebooks * (size_t) frames;
    if (codes.size() != expected) {
        error = "RVQ code count does not match [K, T]";
        return false;
    }
    const size_t total_bits = expected * 11;
    out.assign((total_bits + 7) / 8, 0);
    size_t bit = 0;
    for (int32_t code : codes) {
        if (code < 0 || code > 2047) {
            error = "RVQ code out of 11-bit range";
            out.clear();
            return false;
        }
        const uint32_t v = (uint32_t) code;
        for (int b = 0; b < 11; b++, bit++) {
            write_bit(out, bit, (v >> b) & 1u);
        }
    }
    return true;
}

bool unpack_rvq_codes(const std::vector<uint8_t> & bytes, int num_codebooks, std::vector<int32_t> & out, int & frames,
                      std::string & error) {
    out.clear();
    frames = 0;
    if (num_codebooks <= 0 || bytes.empty()) {
        error = "empty RVQ payload";
        return false;
    }
    const size_t total_bits = bytes.size() * 8;
    const size_t max_codes  = total_bits / 11;
    if (max_codes == 0 || (max_codes % (size_t) num_codebooks) != 0) {
        error = "RVQ payload length is not a whole number of [K, T] frames";
        return false;
    }
    const size_t T = max_codes / (size_t) num_codebooks;
    if (T == 0 || T > (size_t) kVoiceMaxFrames) {
        error = "RVQ frame count out of range (1.." + std::to_string(kVoiceMaxFrames) + ")";
        return false;
    }
    const size_t expected_bytes = (max_codes * 11 + 7) / 8;
    if (bytes.size() != expected_bytes) {
        error = "RVQ payload has inconsistent byte length";
        return false;
    }
    std::vector<int32_t> codes(max_codes, 0);
    size_t bit = 0;
    for (size_t i = 0; i < max_codes; i++) {
        uint32_t v = 0;
        for (int b = 0; b < 11; b++, bit++) {
            v |= read_bit(bytes, bit) << b;
        }
        codes[i] = (int32_t) v;
    }
    // Padding bits after the last code must be zero for a canonical payload.
    for (; bit < total_bits; bit++) {
        if (read_bit(bytes, bit) != 0) {
            error = "RVQ payload has non-zero padding bits";
            return false;
        }
    }
    out = std::move(codes);
    frames = (int) T;
    return true;
}

VoiceRegisterOutcome VoiceRegistry::register_voice(const std::string & id, const std::string & spk_base64,
                                                   const std::string & rvq_base64, int declared_frames,
                                                   const std::string & ref_text, const std::string & display_name,
                                                   int num_codebooks) {
    VoiceRegisterOutcome result;
    auto fail = [&](const std::string & code, const std::string & msg) {
        result.ok = false;
        result.error_code = code;
        result.error_message = msg;
        return result;
    };
    if (!is_valid_voice_id(id)) {
        return fail("INVALID_VOICE_ID", "Voice id must be 1..64 chars of [A-Za-z0-9_.-].");
    }
    if (num_codebooks <= 0 || num_codebooks > 64) {
        return fail("INVALID_MODEL", "Engine codebook count is not available yet.");
    }
    if (ref_text.empty()) {
        return fail("INVALID_TRANSCRIPT", "Reference transcript must not be empty.");
    }
    if (ref_text.size() > 8192) {
        return fail("INVALID_TRANSCRIPT", "Reference transcript is too long (max 8192 bytes).");
    }
    if (ref_text.find('\0') != std::string::npos) {
        return fail("INVALID_TRANSCRIPT", "Reference transcript contains NUL bytes.");
    }
    if (!is_valid_utf8(ref_text)) {
        return fail("INVALID_TRANSCRIPT", "Reference transcript is not valid UTF-8.");
    }

    std::string b64_err;
    std::vector<uint8_t> spk_bytes;
    if (!base64_decode(spk_base64, spk_bytes, b64_err)) {
        return fail("INVALID_BASE64", "spk payload: " + b64_err);
    }
    if (spk_bytes.size() != (size_t) kVoiceEmbeddingDim * sizeof(float)) {
        return fail("INVALID_SPK", "Speaker embedding must be exactly 2048 little-endian float32 values (8192 bytes).");
    }
    std::vector<float> spk(kVoiceEmbeddingDim);
    std::memcpy(spk.data(), spk_bytes.data(), spk_bytes.size());
    for (float v : spk) {
        if (!std::isfinite(v)) {
            return fail("INVALID_SPK", "Speaker embedding contains non-finite values.");
        }
    }

    std::vector<uint8_t> rvq_bytes;
    if (!base64_decode(rvq_base64, rvq_bytes, b64_err)) {
        return fail("INVALID_BASE64", "rvq payload: " + b64_err);
    }
    std::vector<int32_t> codes;
    int frames = 0;
    std::string rvq_err;
    if (!unpack_rvq_codes(rvq_bytes, num_codebooks, codes, frames, rvq_err)) {
        return fail("INVALID_RVQ", rvq_err);
    }
    if (declared_frames > 0 && declared_frames != frames) {
        return fail("INVALID_RVQ", "Declared frame count does not match the RVQ payload.");
    }

    auto profile = std::make_shared<VoiceProfile>();
    profile->id = id;
    profile->display_name = display_name.empty() ? id : display_name.substr(0, 128);
    profile->ref_text = ref_text;
    profile->spk_emb = std::move(spk);
    profile->codes = std::move(codes);
    profile->ref_T = frames;
    profile->num_codebooks = num_codebooks;

    std::lock_guard<std::mutex> lock(mutex_);
    voices_[id] = profile;
    if (default_id_.empty() || voices_.find(default_id_) == voices_.end()) {
        default_id_ = id;
        result.became_default = true;
    }
    result.ok = true;
    result.frames = frames;
    result.num_codebooks = num_codebooks;
    return result;
}

bool VoiceRegistry::set_default(const std::string & id, std::string & error_code, std::string & error_message) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (id.empty()) {
        default_id_.clear();
        return true;
    }
    auto it = voices_.find(id);
    if (it == voices_.end()) {
        error_code = "VOICE_NOT_FOUND";
        error_message = "Voice '" + id + "' is not registered.";
        return false;
    }
    default_id_ = id;
    return true;
}

bool VoiceRegistry::remove(const std::string & id, bool & was_default, std::string & error_code,
                           std::string & error_message) {
    std::lock_guard<std::mutex> lock(mutex_);
    auto it = voices_.find(id);
    if (it == voices_.end()) {
        error_code = "VOICE_NOT_FOUND";
        error_message = "Voice '" + id + "' is not registered.";
        return false;
    }
    was_default = (default_id_ == id);
    voices_.erase(it);
    if (was_default) {
        default_id_.clear();
    }
    return true;
}

std::shared_ptr<const VoiceProfile> VoiceRegistry::get(const std::string & id) const {
    std::lock_guard<std::mutex> lock(mutex_);
    auto it = voices_.find(id);
    if (it == voices_.end()) {
        return nullptr;
    }
    return it->second;
}

std::shared_ptr<const VoiceProfile> VoiceRegistry::get_default() const {
    std::lock_guard<std::mutex> lock(mutex_);
    if (default_id_.empty()) {
        return nullptr;
    }
    auto it = voices_.find(default_id_);
    return it == voices_.end() ? nullptr : it->second;
}

std::vector<std::shared_ptr<const VoiceProfile>> VoiceRegistry::list() const {
    std::lock_guard<std::mutex> lock(mutex_);
    std::vector<std::shared_ptr<const VoiceProfile>> out;
    out.reserve(voices_.size());
    for (const auto & kv : voices_) {
        out.push_back(kv.second);
    }
    return out;
}

std::string VoiceRegistry::default_id() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return default_id_;
}

}  // namespace chv
