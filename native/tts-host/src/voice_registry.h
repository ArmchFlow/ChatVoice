#pragma once

#include <cstdint>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace chv {

constexpr int kVoiceEmbeddingDim = 2048;
constexpr int kVoiceMaxFrames    = 4096;

struct VoiceProfile {
    std::string          id;
    std::string          display_name;
    std::string          ref_text;
    std::vector<float>   spk_emb;  // kVoiceEmbeddingDim floats
    std::vector<int32_t> codes;    // [K, T] row-major, k*T + t
    int                  ref_T         = 0;
    int                  num_codebooks = 0;
};

struct VoiceRegisterOutcome {
    bool        ok = false;
    std::string error_code;
    std::string error_message;
    int         frames         = 0;
    int         num_codebooks = 0;
    bool        became_default = false;
};

bool pack_rvq_codes(const std::vector<int32_t> & codes, int num_codebooks, int frames, std::vector<uint8_t> & out,
                    std::string & error);
bool unpack_rvq_codes(const std::vector<uint8_t> & bytes, int num_codebooks, std::vector<int32_t> & out, int & frames,
                      std::string & error);

class VoiceRegistry {
public:
    VoiceRegisterOutcome register_voice(const std::string & id, const std::string & spk_base64,
                                        const std::string & rvq_base64, int declared_frames, const std::string & ref_text,
                                        const std::string & display_name, int num_codebooks);

    bool set_default(const std::string & id, std::string & error_code, std::string & error_message);
    bool remove(const std::string & id, bool & was_default, std::string & error_code, std::string & error_message);

    std::shared_ptr<const VoiceProfile> get(const std::string & id) const;
    std::shared_ptr<const VoiceProfile> get_default() const;
    std::vector<std::shared_ptr<const VoiceProfile>> list() const;
    std::string default_id() const;

private:
    mutable std::mutex mutex_;
    std::map<std::string, std::shared_ptr<const VoiceProfile>> voices_;
    std::string default_id_;
};

}  // namespace chv
