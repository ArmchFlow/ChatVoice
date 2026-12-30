#include "accent_engine.h"

#include "logger.h"
#include "onnxruntime_c_api.h"
#include "yyjson.h"

#include <windows.h>

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <memory>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace chv {

namespace {

using Clock = std::chrono::steady_clock;

constexpr uint32_t kAcute = 0x0301;
constexpr uint32_t kFe = 0x0451; // ё
constexpr uint32_t kYoUpper = 0x0401; // Ё

// ------------------------------------------------------------------ UTF-8 / Unicode

struct Cp {
    uint32_t cp = 0;
    size_t off = 0;
    size_t len = 0;
};

std::vector<Cp> decode_utf8(const std::string & s) {
    std::vector<Cp> out;
    out.reserve(s.size());
    size_t i = 0;
    while (i < s.size()) {
        const unsigned char c = (unsigned char) s[i];
        uint32_t cp = 0xFFFD;
        size_t len = 1;
        if (c < 0x80) {
            cp = c;
        } else if ((c & 0xE0) == 0xC0 && i + 1 < s.size()) {
            cp = ((uint32_t) (c & 0x1F) << 6) | ((unsigned char) s[i + 1] & 0x3F);
            len = 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < s.size()) {
            cp = ((uint32_t) (c & 0x0F) << 12) | (((unsigned char) s[i + 1] & 0x3F) << 6) |
                 ((unsigned char) s[i + 2] & 0x3F);
            len = 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < s.size()) {
            cp = ((uint32_t) (c & 0x07) << 18) | (((unsigned char) s[i + 1] & 0x3F) << 12) |
                 (((unsigned char) s[i + 2] & 0x3F) << 6) | ((unsigned char) s[i + 3] & 0x3F);
            len = 4;
        }
        out.push_back(Cp{cp, i, len});
        i += len;
    }
    return out;
}

void append_cp(std::string & out, uint32_t cp) {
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

std::wstring utf8_to_wide(const std::string & s) {
    if (s.empty()) return std::wstring();
    int n = MultiByteToWideChar(CP_UTF8, 0, s.data(), (int) s.size(), nullptr, 0);
    if (n <= 0) return std::wstring();
    std::wstring w((size_t) n, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, s.data(), (int) s.size(), &w[0], n);
    return w;
}

std::string wide_to_utf8(const std::wstring & w) {
    if (w.empty()) return std::string();
    int n = WideCharToMultiByte(CP_UTF8, 0, w.data(), (int) w.size(), nullptr, 0, nullptr, nullptr);
    if (n <= 0) return std::string();
    std::string s((size_t) n, '\0');
    WideCharToMultiByte(CP_UTF8, 0, w.data(), (int) w.size(), &s[0], n, nullptr, nullptr);
    return s;
}

bool is_cyr_upper(uint32_t cp) { return (cp >= 0x0410 && cp <= 0x042F) || cp == kYoUpper || (cp >= 0x0400 && cp <= 0x040F); }
bool is_cyr_lower(uint32_t cp) { return (cp >= 0x0430 && cp <= 0x044F) || cp == kFe || (cp >= 0x0450 && cp <= 0x045F); }
bool is_cyr_letter(uint32_t cp) { return is_cyr_upper(cp) || is_cyr_lower(cp); }
bool is_latin_letter(uint32_t cp) { return (cp >= 'A' && cp <= 'Z') || (cp >= 'a' && cp <= 'z'); }
bool is_digit(uint32_t cp) { return cp >= '0' && cp <= '9'; }
bool is_letter(uint32_t cp) { return is_cyr_letter(cp) || is_latin_letter(cp); }
bool is_upper(uint32_t cp) { return (cp >= 'A' && cp <= 'Z') || is_cyr_upper(cp); }

uint32_t to_lower_cp(uint32_t cp) {
    if (cp >= 'A' && cp <= 'Z') return cp + 32;
    if (cp == kYoUpper) return kFe;
    if (cp >= 0x0410 && cp <= 0x042F) return cp + 32;
    if (cp >= 0x0400 && cp <= 0x040F) return cp + 80;
    return cp;
}

uint32_t to_upper_cp(uint32_t cp) {
    if (cp >= 'a' && cp <= 'z') return cp - 32;
    if (cp == kFe) return kYoUpper;
    if (cp >= 0x0430 && cp <= 0x044F) return cp - 32;
    if (cp >= 0x0450 && cp <= 0x045F) return cp - 80;
    return cp;
}

bool is_vowel(uint32_t cp) {
    cp = to_lower_cp(cp);
    switch (cp) {
        case 0x0430: // а
        case 0x0435: // е
        case 0x0451: // ё
        case 0x0438: // и
        case 0x043E: // о
        case 0x0443: // у
        case 0x044B: // ы
        case 0x044D: // э
        case 0x044E: // ю
        case 0x044F: // я
            return true;
        default:
            return false;
    }
}

bool is_space(uint32_t cp) {
    if (cp == ' ' || cp == '\t' || cp == '\n' || cp == '\r' || cp == '\f' || cp == '\v') return true;
    return cp == 0x00A0 || cp == 0x1680 || (cp >= 0x2000 && cp <= 0x200A) || cp == 0x2028 || cp == 0x2029 ||
           cp == 0x202F || cp == 0x205F || cp == 0x3000;
}

bool is_control(uint32_t cp) {
    if (cp == '\t' || cp == '\n' || cp == '\r') return false;
    return cp < 0x20 || (cp >= 0x7F && cp <= 0x9F) || (cp >= 0x200B && cp <= 0x200F) ||
           (cp >= 0x202A && cp <= 0x202E) || (cp >= 0x2060 && cp <= 0x206F) || cp == 0xFEFF;
}

bool is_punct(uint32_t cp) {
    if ((cp >= 33 && cp <= 47) || (cp >= 58 && cp <= 64) || (cp >= 91 && cp <= 96) || (cp >= 123 && cp <= 126)) {
        return true;
    }
    if (cp == 0x00A1 || cp == 0x00AB || cp == 0x00B7 || cp == 0x00BB || cp == 0x00BF) return true;
    if (cp >= 0x2010 && cp <= 0x2027) return true;
    if (cp >= 0x2030 && cp <= 0x205E) return true;
    if (cp >= 0x3001 && cp <= 0x3003) return true;
    if (cp >= 0x3008 && cp <= 0x3011) return true;
    if (cp >= 0x3014 && cp <= 0x301F) return true;
    if (cp >= 0xFF01 && cp <= 0xFF0F) return true;
    if (cp >= 0xFF1A && cp <= 0xFF20) return true;
    if (cp >= 0xFF3B && cp <= 0xFF40) return true;
    if (cp >= 0xFF5B && cp <= 0xFF65) return true;
    return false;
}

bool is_cjk(uint32_t cp) {
    return (cp >= 0x4E00 && cp <= 0x9FFF) || (cp >= 0x3400 && cp <= 0x4DBF) ||
           (cp >= 0x20000 && cp <= 0x2A6DF) || (cp >= 0x2A700 && cp <= 0x2B73F) ||
           (cp >= 0x2B740 && cp <= 0x2B81F) || (cp >= 0x2B820 && cp <= 0x2CEAF) ||
           (cp >= 0xF900 && cp <= 0xFAFF) || (cp >= 0x2F800 && cp <= 0x2FA1F);
}

bool is_word_cp(uint32_t cp) {
    return is_letter(cp) || is_digit(cp) || cp == '_' || cp == kAcute ||
           (cp >= 0x0300 && cp <= 0x036F);
}

std::string lower_utf8(const std::string & s) {
    std::string out;
    out.reserve(s.size());
    for (const Cp & c : decode_utf8(s)) append_cp(out, to_lower_cp(c.cp));
    return out;
}

std::string fix_capital(const std::string & source, const std::string & target) {
    std::vector<Cp> sc = decode_utf8(source);
    std::vector<Cp> tc = decode_utf8(target);
    if (sc.size() != tc.size()) return target;
    std::string out;
    out.reserve(target.size());
    for (size_t i = 0; i < sc.size(); i++) {
        append_cp(out, is_upper(sc[i].cp) ? to_upper_cp(tc[i].cp) : to_lower_cp(tc[i].cp));
    }
    return out;
}

int count_vowels(const std::string & s) {
    int n = 0;
    for (const Cp & c : decode_utf8(s)) {
        if (is_vowel(c.cp)) n++;
    }
    return n;
}

bool contains_cyrillic(const std::string & s) {
    for (const Cp & c : decode_utf8(s)) {
        if (is_cyr_letter(c.cp)) return true;
    }
    return false;
}

bool contains_acute(const std::string & s) {
    for (const Cp & c : decode_utf8(s)) {
        if (c.cp == kAcute) return true;
    }
    return false;
}

bool contains_lower_yo(const std::string & s) {
    for (const Cp & c : decode_utf8(s)) {
        if (to_lower_cp(c.cp) == kFe) return true;
    }
    return false;
}

bool pure_cyrillic_word(const std::string & s) {
    bool any = false;
    for (const Cp & c : decode_utf8(s)) {
        if (c.cp == kAcute || c.cp == '\'') continue;
        if (!is_cyr_letter(c.cp)) return false;
        any = true;
    }
    return any;
}

bool skip_auto_stress_word(const std::string & lower) {
    static const char * const kSkip[] = {
        "звучит", "звучат", "звучишь", "звучим", "звучите", "звучал", "звучала",
        "звучало", "звучали", "звучать"
    };
    for (const char * word : kSkip) {
        if (lower == word) return true;
    }
    return false;
}

std::string win_error(DWORD code) {
    LPWSTR wide = nullptr;
    DWORD flags = FORMAT_MESSAGE_ALLOCATE_BUFFER | FORMAT_MESSAGE_FROM_SYSTEM | FORMAT_MESSAGE_IGNORE_INSERTS;
    DWORD n = FormatMessageW(flags, nullptr, code, MAKELANGID(LANG_ENGLISH, SUBLANG_ENGLISH_US), (LPWSTR) &wide, 0, nullptr);
    std::string msg;
    if (n > 0 && wide) {
        msg = wide_to_utf8(std::wstring(wide, n));
        LocalFree(wide);
    }
    while (!msg.empty() && (msg.back() == '\r' || msg.back() == '\n' || msg.back() == ' ')) msg.pop_back();
    char buf[32];
    std::snprintf(buf, sizeof(buf), " (win32 %lu)", (unsigned long) code);
    return (msg.empty() ? std::string("Windows error") : msg) + buf;
}

std::string path_join(const std::string & a, const std::string & b) {
    if (a.empty()) return b;
    char last = a.back();
    if (last == '\\' || last == '/') return a + b;
    return a + "\\" + b;
}

bool file_exists(const std::string & path) {
    DWORD attrs = GetFileAttributesW(utf8_to_wide(path).c_str());
    return attrs != INVALID_FILE_ATTRIBUTES && !(attrs & FILE_ATTRIBUTE_DIRECTORY);
}

bool read_file_bytes(const std::string & path, std::string & out, std::string & err) {
    HANDLE h = CreateFileW(utf8_to_wide(path).c_str(), GENERIC_READ, FILE_SHARE_READ | FILE_SHARE_WRITE,
                           nullptr, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (h == INVALID_HANDLE_VALUE) {
        err = "cannot open " + path + ": " + win_error(GetLastError());
        return false;
    }
    LARGE_INTEGER sz{};
    if (!GetFileSizeEx(h, &sz) || sz.QuadPart < 0 || sz.QuadPart > (LONGLONG) (512ll * 1024 * 1024)) {
        CloseHandle(h);
        err = "invalid size: " + path;
        return false;
    }
    out.resize((size_t) sz.QuadPart);
    size_t done = 0;
    while (done < out.size()) {
        DWORD want = (DWORD) std::min<size_t>(out.size() - done, 16 * 1024 * 1024);
        DWORD got = 0;
        if (!ReadFile(h, &out[done], want, &got, nullptr) || got == 0) {
            err = "read failed: " + path;
            CloseHandle(h);
            return false;
        }
        done += got;
    }
    CloseHandle(h);
    return true;
}

// ------------------------------------------------------------------ binary dictionaries

class MappedFile {
public:
    MappedFile() = default;
    ~MappedFile() { close(); }
    MappedFile(const MappedFile &) = delete;
    MappedFile & operator=(const MappedFile &) = delete;

    bool open(const std::string & path, std::string & err) {
        close();
        HANDLE h = CreateFileW(utf8_to_wide(path).c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr,
                               OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, nullptr);
        if (h == INVALID_HANDLE_VALUE) {
            err = "cannot open " + path + ": " + win_error(GetLastError());
            return false;
        }
        LARGE_INTEGER sz{};
        if (!GetFileSizeEx(h, &sz) || sz.QuadPart < 24 || sz.QuadPart > (LONGLONG) (2ll * 1024 * 1024 * 1024)) {
            CloseHandle(h);
            err = "invalid dictionary size: " + path;
            return false;
        }
        HANDLE m = CreateFileMappingW(h, nullptr, PAGE_READONLY, 0, 0, nullptr);
        if (!m) {
            CloseHandle(h);
            err = "cannot map " + path + ": " + win_error(GetLastError());
            return false;
        }
        void * view = MapViewOfFile(m, FILE_MAP_READ, 0, 0, 0);
        if (!view) {
            CloseHandle(m);
            CloseHandle(h);
            err = "cannot view " + path + ": " + win_error(GetLastError());
            return false;
        }
        file_ = h;
        map_ = m;
        data_ = (const uint8_t *) view;
        size_ = (size_t) sz.QuadPart;
        return true;
    }

    void close() {
        if (data_) {
            UnmapViewOfFile(data_);
            data_ = nullptr;
        }
        if (map_) {
            CloseHandle(map_);
            map_ = nullptr;
        }
        if (file_ != INVALID_HANDLE_VALUE) {
            CloseHandle(file_);
            file_ = INVALID_HANDLE_VALUE;
        }
        size_ = 0;
    }

    const uint8_t * data() const { return data_; }
    size_t size() const { return size_; }
    bool valid() const { return data_ != nullptr && size_ >= 24; }

private:
    HANDLE file_ = INVALID_HANDLE_VALUE;
    HANDLE map_ = nullptr;
    const uint8_t * data_ = nullptr;
    size_t size_ = 0;
};

inline uint16_t rd16(const uint8_t * p) { return (uint16_t) ((uint16_t) p[0] | ((uint16_t) p[1] << 8)); }
inline uint32_t rd32(const uint8_t * p) {
    return (uint32_t) p[0] | ((uint32_t) p[1] << 8) | ((uint32_t) p[2] << 16) | ((uint32_t) p[3] << 24);
}

// Sorted read-only dictionary mapped from <accent>/dict/*.bin (CVDB format).
class BinDict {
public:
    bool open(const std::string & path, std::string & err) {
        if (!map_.open(path, err)) return false;
        const uint8_t * d = map_.data();
        if (std::memcmp(d, "CVDB", 4) != 0 || d[4] != 1) {
            err = "bad dictionary header: " + path;
            return false;
        }
        multi_ = d[5] == 1;
        count_ = rd32(d + 8);
        uint32_t index_off = rd32(d + 12);
        uint32_t records_off = rd32(d + 16);
        if (index_off < 24 || records_off < index_off || (uint64_t) index_off + (uint64_t) count_ * 4ull > map_.size() ||
            records_off > map_.size()) {
            err = "corrupt dictionary index: " + path;
            return false;
        }
        index_ = d + index_off;
        records_off_ = records_off;
        return true;
    }

    bool lookup_one(const std::string & key, std::string & out) const {
        std::vector<std::string> vals;
        if (!lookup(key, vals, true)) return false;
        if (vals.empty()) return false;
        out = vals[0];
        return true;
    }

    bool lookup_multi(const std::string & key, std::vector<std::string> & out) const {
        return lookup(key, out, false);
    }

private:
    bool find_record(const std::string & key, const uint8_t *& rec, size_t & rec_size) const {
        if (!map_.valid() || !index_ || count_ == 0) return false;
        uint32_t lo = 0, hi = count_;
        const uint8_t * base = map_.data();
        while (lo < hi) {
            uint32_t mid = lo + (hi - lo) / 2;
            uint32_t off = rd32(index_ + (size_t) mid * 4);
            if ((uint64_t) off + 2 > map_.size()) return false;
            const uint8_t * p = base + off;
            uint16_t klen = rd16(p);
            if ((uint64_t) off + 2 + klen > map_.size()) return false;
            const uint8_t * k = p + 2;
            size_t minlen = std::min<size_t>(klen, key.size());
            int cmp = minlen ? std::memcmp(k, key.data(), minlen) : 0;
            if (cmp == 0) {
                if (klen < key.size()) cmp = -1;
                else if (klen > key.size()) cmp = 1;
            }
            if (cmp == 0) {
                rec = p;
                rec_size = (size_t) (map_.data() + map_.size() - p);
                return true;
            }
            if (cmp < 0) lo = mid + 1;
            else hi = mid;
        }
        return false;
    }

    bool lookup(const std::string & key, std::vector<std::string> & out, bool single_only) const {
        out.clear();
        const uint8_t * rec = nullptr;
        size_t avail = 0;
        if (!find_record(key, rec, avail)) return false;
        uint16_t klen = rd16(rec);
        size_t pos = 2 + klen;
        if (multi_) {
            if (pos + 2 > avail) return false;
            uint16_t n = rd16(rec + pos);
            pos += 2;
            if (single_only && n != 1) {
                // callers that need one value only use non-multi dictionaries
            }
            for (uint16_t i = 0; i < n; i++) {
                if (pos + 2 > avail) return false;
                uint16_t vlen = rd16(rec + pos);
                pos += 2;
                if (pos + vlen > avail) return false;
                out.emplace_back((const char *) rec + pos, vlen);
                pos += vlen;
                if (single_only) break;
            }
            return true;
        }
        if (pos + 2 > avail) return false;
        uint16_t vlen = rd16(rec + pos);
        pos += 2;
        if (pos + vlen > avail) return false;
        out.emplace_back((const char *) rec + pos, vlen);
        return true;
    }

    MappedFile map_;
    bool multi_ = false;
    uint32_t count_ = 0;
    uint32_t records_off_ = 0;
    const uint8_t * index_ = nullptr;
};

// ------------------------------------------------------------------ ONNX Runtime dynamic loader

struct OrtRuntime {
    HMODULE lib = nullptr;
    const OrtApi * api = nullptr;
    OrtEnv * env = nullptr;
    OrtMemoryInfo * mem = nullptr;

    bool load(const std::string & dir, std::string & err) {
        std::wstring shared = utf8_to_wide(path_join(dir, "onnxruntime_providers_shared.dll"));
        if (file_exists(path_join(dir, "onnxruntime_providers_shared.dll"))) {
            LoadLibraryW(shared.c_str());
        }
        std::wstring dll = utf8_to_wide(path_join(dir, "onnxruntime.dll"));
        lib = LoadLibraryExW(dll.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
        if (!lib) lib = LoadLibraryExW(dll.c_str(), nullptr, LOAD_LIBRARY_SEARCH_DLL_LOAD_DIR |
                                                               LOAD_LIBRARY_SEARCH_DEFAULT_DIRS);
        if (!lib) {
            err = "cannot load onnxruntime.dll: " + win_error(GetLastError());
            return false;
        }
        using GetApiBaseFn = const OrtApiBase * (ORT_API_CALL *) (void);
        GetApiBaseFn get_base = (GetApiBaseFn) (void *) GetProcAddress(lib, "OrtGetApiBase");
        if (!get_base) {
            err = "OrtGetApiBase not found";
            return false;
        }
        const OrtApiBase * base = get_base();
        if (!base) {
            err = "OrtGetApiBase returned null";
            return false;
        }
        api = base->GetApi(ORT_API_VERSION);
        if (!api) {
            err = "ONNX Runtime API version mismatch (need " + std::to_string(ORT_API_VERSION) + ")";
            return false;
        }
        OrtStatus * st = api->CreateEnv(ORT_LOGGING_LEVEL_WARNING, "chatvoice-accent", &env);
        if (st) {
            err = std::string("CreateEnv: ") + api->GetErrorMessage(st);
            api->ReleaseStatus(st);
            return false;
        }
        st = api->CreateCpuMemoryInfo(OrtArenaAllocator, OrtMemTypeDefault, &mem);
        if (st) {
            err = std::string("CreateCpuMemoryInfo: ") + api->GetErrorMessage(st);
            api->ReleaseStatus(st);
            return false;
        }
        return true;
    }

    void unload() {
        if (api && mem) {
            api->ReleaseMemoryInfo(mem);
            mem = nullptr;
        }
        if (api && env) {
            api->ReleaseEnv(env);
            env = nullptr;
        }
        if (lib) {
            FreeLibrary(lib);
            lib = nullptr;
        }
        api = nullptr;
    }
};

struct OrtModel {
    OrtSession * session = nullptr;

    bool load(const OrtRuntime & rt, const std::string & path, int threads, std::string & err) {
        OrtSessionOptions * opts = nullptr;
        OrtStatus * st = rt.api->CreateSessionOptions(&opts);
        if (st) {
            err = std::string("CreateSessionOptions: ") + rt.api->GetErrorMessage(st);
            rt.api->ReleaseStatus(st);
            return false;
        }
        if (threads > 0) rt.api->SetIntraOpNumThreads(opts, threads);
        rt.api->SetInterOpNumThreads(opts, 1);
        rt.api->SetSessionGraphOptimizationLevel(opts, ORT_ENABLE_ALL);
        std::wstring wpath = utf8_to_wide(path);
        st = rt.api->CreateSession(rt.env, wpath.c_str(), opts, &session);
        rt.api->ReleaseSessionOptions(opts);
        if (st) {
            err = std::string("CreateSession(") + path + "): " + rt.api->GetErrorMessage(st);
            rt.api->ReleaseStatus(st);
            session = nullptr;
            return false;
        }
        return true;
    }

    void release(const OrtRuntime & rt) {
        if (rt.api && session) {
            rt.api->ReleaseSession(session);
            session = nullptr;
        }
    }

    // Runs one ONNX model with named int64 inputs [1, seq] and copies "logits" to out.
    bool run(const OrtRuntime & rt, const std::vector<std::string> & names,
             const std::vector<std::vector<int64_t>> & data, std::vector<float> & out,
             std::vector<int64_t> & out_shape, std::string & err) const {
        if (!session) {
            err = "session not loaded";
            return false;
        }
        const OrtApi * api = rt.api;
        size_t n = names.size();
        std::vector<const char *> in_names(n);
        std::vector<OrtValue *> inputs(n, nullptr);
        for (size_t i = 0; i < n; i++) in_names[i] = names[i].c_str();
        // Keep input buffers alive for the duration of Run.
        std::vector<std::vector<int64_t>> holders = data;
        for (size_t i = 0; i < n; i++) {
            int64_t shape[2] = {1, (int64_t) holders[i].size()};
            OrtValue * v = nullptr;
            OrtStatus * st = api->CreateTensorWithDataAsOrtValue(rt.mem, holders[i].data(),
                                                                 holders[i].size() * sizeof(int64_t),
                                                                 shape, 2, ONNX_TENSOR_ELEMENT_DATA_TYPE_INT64, &v);
            if (st) {
                err = std::string("CreateTensor: ") + api->GetErrorMessage(st);
                api->ReleaseStatus(st);
                for (size_t j = 0; j < i; j++) api->ReleaseValue(inputs[j]);
                return false;
            }
            inputs[i] = v;
        }
        const char * out_name = "logits";
        OrtValue * out_val = nullptr;
        OrtStatus * st = api->Run(session, nullptr, in_names.data(), (const OrtValue * const *) inputs.data(), n,
                                  &out_name, 1, &out_val);
        if (st) {
            err = std::string("Run: ") + api->GetErrorMessage(st);
            api->ReleaseStatus(st);
            for (OrtValue * v : inputs) api->ReleaseValue(v);
            return false;
        }
        for (OrtValue * v : inputs) api->ReleaseValue(v);
        OrtTensorTypeAndShapeInfo * info = nullptr;
        st = api->GetTensorTypeAndShape(out_val, &info);
        if (st) {
            err = std::string("GetTensorTypeAndShape: ") + api->GetErrorMessage(st);
            api->ReleaseStatus(st);
            api->ReleaseValue(out_val);
            return false;
        }
        size_t dims_count = 0;
        api->GetDimensionsCount(info, &dims_count);
        out_shape.assign(dims_count, 0);
        if (dims_count > 0) api->GetDimensions(info, out_shape.data(), dims_count);
        size_t count = 1;
        for (int64_t d : out_shape) count *= (size_t) (d > 0 ? d : 0);
        void * raw = nullptr;
        st = api->GetTensorMutableData(out_val, &raw);
        if (st) {
            err = std::string("GetTensorMutableData: ") + api->GetErrorMessage(st);
            api->ReleaseStatus(st);
            api->ReleaseTensorTypeAndShapeInfo(info);
            api->ReleaseValue(out_val);
            return false;
        }
        out.resize(count);
        if (count && raw) std::memcpy(out.data(), raw, count * sizeof(float));
        api->ReleaseTensorTypeAndShapeInfo(info);
        api->ReleaseValue(out_val);
        return true;
    }
};

std::unordered_map<int, std::string> load_id2label(const std::string & config_path) {
    std::unordered_map<int, std::string> out;
    std::string text, err;
    if (!read_file_bytes(config_path, text, err)) return out;
    yyjson_doc * doc = yyjson_read(text.data(), text.size(), 0);
    if (!doc) return out;
    yyjson_val * root = yyjson_doc_get_root(doc);
    yyjson_val * labels = yyjson_obj_get(root, "id2label");
    if (labels && yyjson_is_obj(labels)) {
        size_t idx, max;
        yyjson_val * k, * v;
        yyjson_obj_foreach(labels, idx, max, k, v) {
            if (!yyjson_is_str(k) || !yyjson_is_str(v)) continue;
            const char * ks = yyjson_get_str(k);
            char * endp = nullptr;
            long id = std::strtol(ks, &endp, 10);
            if (endp && *endp == '\0') out[(int) id] = yyjson_get_str(v);
        }
    }
    yyjson_doc_free(doc);
    return out;
}

// ------------------------------------------------------------------ RoBERTa byte-level BPE (omograph model)

class ByteLevelBpe {
public:
    bool load(const std::string & tokenizer_json, std::string & err) {
        std::string text;
        if (!read_file_bytes(tokenizer_json, text, err)) return false;
        yyjson_doc * doc = yyjson_read(text.data(), text.size(), 0);
        if (!doc) {
            err = "invalid tokenizer JSON: " + tokenizer_json;
            return false;
        }
        yyjson_val * root = yyjson_doc_get_root(doc);
        yyjson_val * model = yyjson_obj_get(root, "model");
        yyjson_val * vocab = model ? yyjson_obj_get(model, "vocab") : nullptr;
        if (!vocab || !yyjson_is_obj(vocab)) {
            yyjson_doc_free(doc);
            err = "tokenizer has no vocab";
            return false;
        }
        size_t idx, max;
        yyjson_val * k, * v;
        yyjson_obj_foreach(vocab, idx, max, k, v) {
            if (yyjson_is_str(k) && yyjson_is_int(v)) {
                vocab_[std::string(yyjson_get_str(k), yyjson_get_len(k))] = (int) yyjson_get_sint(v);
            }
        }
        yyjson_val * merges = model ? yyjson_obj_get(model, "merges") : nullptr;
        if (merges && yyjson_is_arr(merges)) {
            int rank = 0;
            size_t mi, mmax;
            yyjson_val * m;
            yyjson_arr_foreach(merges, mi, mmax, m) {
                if (yyjson_is_str(m)) {
                    merges_[std::string(yyjson_get_str(m), yyjson_get_len(m))] = rank++;
                } else if (yyjson_is_arr(m) && yyjson_arr_size(m) >= 2) {
                    yyjson_val * a = yyjson_arr_get(m, 0);
                    yyjson_val * b = yyjson_arr_get(m, 1);
                    if (yyjson_is_str(a) && yyjson_is_str(b)) {
                        merges_[std::string(yyjson_get_str(a), yyjson_get_len(a)) + " " +
                                std::string(yyjson_get_str(b), yyjson_get_len(b))] = rank++;
                    }
                }
            }
        }
        yyjson_val * added = yyjson_obj_get(root, "added_tokens");
        if (added && yyjson_is_arr(added)) {
            size_t ai, amax;
            yyjson_val * a;
            yyjson_arr_foreach(added, ai, amax, a) {
                yyjson_val * content = yyjson_obj_get(a, "content");
                yyjson_val * id = yyjson_obj_get(a, "id");
                if (yyjson_is_str(content) && yyjson_is_int(id)) {
                    Added t;
                    t.content = std::string(yyjson_get_str(content), yyjson_get_len(content));
                    t.id = (int) yyjson_get_sint(id);
                    if (!t.content.empty()) added_.push_back(t);
                }
            }
        }
        yyjson_doc_free(doc);
        std::sort(added_.begin(), added_.end(), [](const Added & a, const Added & b) {
            if (a.content.size() != b.content.size()) return a.content.size() > b.content.size();
            return a.content < b.content;
        });
        for (Added & a : added_) {
            added_by_first_[(unsigned char) a.content[0]].push_back(&a);
        }
        auto find_id = [&](const char * s, int def) {
            auto it = vocab_.find(s);
            if (it != vocab_.end()) return it->second;
            for (const Added & a : added_) if (a.content == s) return a.id;
            return def;
        };
        cls_id_ = find_id("<s>", 0);
        sep_id_ = find_id("</s>", 2);
        pad_id_ = find_id("<pad>", 1);
        unk_id_ = find_id("<unk>", 3);
        bytes_to_unicode();
        return true;
    }

    std::vector<int64_t> encode_pair(const std::string & a, const std::string & b, size_t max_len) const {
        std::vector<int64_t> ta = encode_raw(a);
        std::vector<int64_t> tb = encode_raw(b);
        while (ta.size() + tb.size() + 4 > max_len) {
            if (ta.size() >= tb.size() && !ta.empty()) ta.pop_back();
            else if (!tb.empty()) tb.pop_back();
            else break;
        }
        std::vector<int64_t> out;
        out.reserve(ta.size() + tb.size() + 4);
        out.push_back(cls_id_);
        out.insert(out.end(), ta.begin(), ta.end());
        out.push_back(sep_id_);
        out.push_back(sep_id_);
        out.insert(out.end(), tb.begin(), tb.end());
        out.push_back(sep_id_);
        return out;
    }

private:
    struct Added {
        std::string content;
        int id = 0;
    };

    std::unordered_map<std::string, int> vocab_;
    std::unordered_map<std::string, int> merges_;
    std::vector<Added> added_;
    std::array<std::vector<const Added *>, 256> added_by_first_;
    std::array<std::string, 256> byte_to_str_;
    int cls_id_ = 0, sep_id_ = 2, pad_id_ = 1, unk_id_ = 3;

    static bool is_byte_printable(int b) {
        return (b >= 33 && b <= 126) || (b >= 161 && b <= 172) || (b >= 174 && b <= 255);
    }

    void bytes_to_unicode() {
        int n = 0;
        for (int b = 0; b < 256; b++) {
            int cp;
            if (is_byte_printable(b)) cp = b;
            else cp = 256 + n++;
            std::string s;
            append_cp(s, (uint32_t) cp);
            byte_to_str_[(size_t) b] = s;
        }
    }

    static bool is_letter_cp(uint32_t cp) {
        if (is_letter(cp)) return true;
        // Broad Unicode letter approximation for RoBERTa context (accented words
        // are added tokens; foreign letters are rare in Minecraft chat).
        if (cp >= 0x00C0 && cp <= 0x024F) return true;
        if (cp >= 0x0370 && cp <= 0x03FF) return true;
        if (cp >= 0x4E00 && cp <= 0x9FFF) return true;
        return false;
    }

    static bool is_digit_cp(uint32_t cp) { return is_digit(cp); }
    static bool is_space_cp(uint32_t cp) { return is_space(cp); }

    void basic_pieces(const std::string & text, std::vector<std::string> & pieces) const {
        std::vector<Cp> cps = decode_utf8(text);
        size_t i = 0;
        size_t n = cps.size();
        while (i < n) {
            size_t start = cps[i].off;
            uint32_t c = cps[i].cp;
            // Contractions ('s, 't, 're, 've, 'm, 'll, 'd) are not relevant for
            // Russian chat, but keep byte-level splitting consistent for Latin.
            if (c == '\'' && i + 1 < n) {
                std::string tail = text.substr(cps[i].off, std::min<size_t>(3, text.size() - cps[i].off));
                static const char * contractions[] = {"'re", "'ve", "'ll", "'s", "'t", "'m", "'d"};
                bool hit = false;
                for (const char * con : contractions) {
                    size_t len = std::strlen(con);
                    if (tail.compare(0, len, con) == 0) {
                        size_t end = cps[i].off + len;
                        pieces.push_back(text.substr(start, end - start));
                        size_t j = i;
                        while (j < n && cps[j].off < end) j++;
                        i = j;
                        hit = true;
                        break;
                    }
                }
                if (hit) continue;
            }
            auto next_is = [&](size_t idx, int kind) {
                if (idx >= n) return false;
                uint32_t x = cps[idx].cp;
                if (kind == 0) return is_letter_cp(x);
                if (kind == 1) return is_digit_cp(x);
                return !is_space_cp(x) && !is_letter_cp(x) && !is_digit_cp(x);
            };
            size_t j = i;
            if (c == ' ' && i + 1 < n) {
                uint32_t nx = cps[i + 1].cp;
                if (is_letter_cp(nx)) {
                    j = i + 2;
                    while (j < n && is_letter_cp(cps[j].cp)) j++;
                    pieces.push_back(text.substr(start, cps[j - 1].off + cps[j - 1].len - start));
                    i = j;
                    continue;
                }
                if (is_digit_cp(nx)) {
                    j = i + 2;
                    while (j < n && is_digit_cp(cps[j].cp)) j++;
                    pieces.push_back(text.substr(start, cps[j - 1].off + cps[j - 1].len - start));
                    i = j;
                    continue;
                }
                if (!is_space_cp(nx)) {
                    j = i + 2;
                    while (j < n && !is_space_cp(cps[j].cp) && !is_letter_cp(cps[j].cp) && !is_digit_cp(cps[j].cp)) j++;
                    pieces.push_back(text.substr(start, cps[j - 1].off + cps[j - 1].len - start));
                    i = j;
                    continue;
                }
            }
            if (is_letter_cp(c)) {
                j = i + 1;
                while (j < n && is_letter_cp(cps[j].cp)) j++;
                pieces.push_back(text.substr(start, cps[j - 1].off + cps[j - 1].len - start));
                i = j;
                continue;
            }
            if (is_digit_cp(c)) {
                j = i + 1;
                while (j < n && is_digit_cp(cps[j].cp)) j++;
                pieces.push_back(text.substr(start, cps[j - 1].off + cps[j - 1].len - start));
                i = j;
                continue;
            }
            if (!is_space_cp(c)) {
                j = i + 1;
                while (j < n && !is_space_cp(cps[j].cp) && !is_letter_cp(cps[j].cp) && !is_digit_cp(cps[j].cp)) j++;
                pieces.push_back(text.substr(start, cps[j - 1].off + cps[j - 1].len - start));
                i = j;
                continue;
            }
            // Whitespace run: leave the final whitespace character for the next
            // optional-space token when followed by a non-space.
            j = i + 1;
            while (j < n && is_space_cp(cps[j].cp)) j++;
            size_t emit_end_idx = j;
            if (j < n && !is_space_cp(cps[j].cp) && j - i > 1) emit_end_idx = j - 1;
            size_t end = cps[emit_end_idx - 1].off + cps[emit_end_idx - 1].len;
            pieces.push_back(text.substr(start, end - start));
            i = emit_end_idx;
        }
    }

    void flush_normal(const std::string & normal, std::vector<int64_t> & out) const {
        if (normal.empty()) return;
        std::vector<std::string> pieces;
        basic_pieces(normal, pieces);
        for (const std::string & piece : pieces) {
            std::vector<std::string> symbols;
            symbols.reserve(piece.size());
            for (unsigned char b : piece) symbols.push_back(byte_to_str_[(size_t) b]);
            while (symbols.size() > 1) {
                int best_rank = std::numeric_limits<int>::max();
                size_t best_pos = 0;
                for (size_t j = 0; j + 1 < symbols.size(); j++) {
                    auto it = merges_.find(symbols[j] + " " + symbols[j + 1]);
                    if (it != merges_.end() && it->second < best_rank) {
                        best_rank = it->second;
                        best_pos = j;
                    }
                }
                if (best_rank == std::numeric_limits<int>::max()) break;
                std::string merged = symbols[best_pos] + symbols[best_pos + 1];
                std::vector<std::string> next;
                next.reserve(symbols.size());
                for (size_t j = 0; j < symbols.size();) {
                    if (j + 1 < symbols.size() && symbols[j] == symbols[best_pos] &&
                        symbols[j + 1] == symbols[best_pos + 1]) {
                        next.push_back(merged);
                        j += 2;
                    } else {
                        next.push_back(symbols[j]);
                        j++;
                    }
                }
                symbols.swap(next);
            }
            for (const std::string & sym : symbols) {
                auto it = vocab_.find(sym);
                out.push_back(it == vocab_.end() ? unk_id_ : it->second);
            }
        }
    }

    std::vector<int64_t> encode_raw(const std::string & text) const {
        std::vector<int64_t> out;
        std::string normal;
        size_t pos = 0;
        while (pos < text.size()) {
            const unsigned char first = (unsigned char) text[pos];
            const Added * hit = nullptr;
            for (const Added * a : added_by_first_[first]) {
                if (text.compare(pos, a->content.size(), a->content) == 0) {
                    hit = a;
                    break;
                }
            }
            if (hit) {
                flush_normal(normal, out);
                normal.clear();
                out.push_back(hit->id);
                pos += hit->content.size();
                continue;
            }
            // Append one UTF-8 codepoint to the normal buffer.
            unsigned char c = (unsigned char) text[pos];
            size_t len = 1;
            if (c >= 0xF0) len = 4;
            else if (c >= 0xE0) len = 3;
            else if (c >= 0xC0) len = 2;
            if (pos + len > text.size()) len = text.size() - pos;
            normal.append(text, pos, len);
            pos += len;
        }
        flush_normal(normal, out);
        return out;
    }
};

// ------------------------------------------------------------------ BERT WordPiece tokenizers

class WordPieceTokenizer {
public:
    struct BasicToken {
        uint32_t start = 0;
        uint32_t end = 0;
        std::vector<int> ids;
    };
    struct Encoding {
        std::vector<int64_t> ids;
        std::vector<int> token_basic; // -1 for CLS/SEP
        std::vector<int64_t> type_ids;
        std::vector<BasicToken> basics;
    };

    bool load(const std::string & vocab_path, std::string & err, bool lowercase = false) {
        std::string text;
        if (!read_file_bytes(vocab_path, text, err)) return false;
        lowercase_ = lowercase;
        size_t pos = 0;
        int idx = 0;
        while (pos <= text.size()) {
            size_t nl = text.find('\n', pos);
            std::string line = nl == std::string::npos ? text.substr(pos) : text.substr(pos, nl - pos);
            if (!line.empty() && line.back() == '\r') line.pop_back();
            if (nl == std::string::npos && line.empty()) break;
            vocab_[line] = idx++;
            if (nl == std::string::npos) break;
            pos = nl + 1;
        }
        auto get = [&](const char * s, int def) {
            auto it = vocab_.find(s);
            return it == vocab_.end() ? def : it->second;
        };
        pad_id_ = get("[PAD]", 0);
        unk_id_ = get("[UNK]", 1);
        cls_id_ = get("[CLS]", 2);
        sep_id_ = get("[SEP]", 3);
        mask_id_ = get("[MASK]", 4);
        return !vocab_.empty();
    }

    Encoding encode(const std::string & sentence, size_t max_len = 512) const {
        Encoding enc;
        // BertNormalizer(clean_text=true, handle_chinese_chars=true, lowercase=false).
        struct MC {
            uint32_t cp;
            uint32_t ostart;
            uint32_t oend;
        };
        std::vector<MC> cleaned;
        for (const Cp & c : decode_utf8(sentence)) {
            uint32_t cp = c.cp;
            if (cp == 0 || cp == 0xFFFD || is_control(cp)) continue;
            if (is_space(cp)) {
                cleaned.push_back(MC{' ', (uint32_t) c.off, (uint32_t) (c.off + c.len)});
                continue;
            }
            if (is_cjk(cp)) {
                cleaned.push_back(MC{' ', (uint32_t) c.off, (uint32_t) c.off});
                cleaned.push_back(MC{cp, (uint32_t) c.off, (uint32_t) (c.off + c.len)});
                cleaned.push_back(MC{' ', (uint32_t) (c.off + c.len), (uint32_t) (c.off + c.len)});
                continue;
            }
            cleaned.push_back(MC{cp, (uint32_t) c.off, (uint32_t) (c.off + c.len)});
        }
        auto flush = [&](std::vector<MC> & cur) {
            if (cur.empty()) return;
            std::string tok;
            for (const MC & m : cur) append_cp(tok, m.cp);
            BasicToken bt;
            bt.start = cur.front().ostart;
            bt.end = cur.back().oend;
            if (lowercase_) tok = lower_utf8(tok);
            wordpiece(tok, bt.ids);
            enc.basics.push_back(bt);
            cur.clear();
        };
        std::vector<MC> cur;
        for (const MC & m : cleaned) {
            if (m.cp == ' ' && cur.empty()) continue;
            if (m.cp == ' ' || is_punct(m.cp) || is_cjk(m.cp)) {
                flush(cur);
                if (m.cp != ' ') {
                    BasicToken bt;
                    bt.start = m.ostart;
                    bt.end = m.oend;
                    std::string tok;
                    append_cp(tok, m.cp);
                    wordpiece(tok, bt.ids);
                    enc.basics.push_back(bt);
                }
            } else {
                if (cur.empty() && is_space(m.cp)) continue;
                cur.push_back(m);
            }
        }
        flush(cur);
        // Build input ids [CLS] + tokens + [SEP], truncating to max_len.
        size_t total = 0;
        std::vector<std::pair<int, int>> flat; // (basic_idx, id)
        for (size_t i = 0; i < enc.basics.size(); i++) {
            for (int id : enc.basics[i].ids) {
                flat.emplace_back((int) i, id);
                total++;
            }
        }
        size_t limit = max_len >= 2 ? max_len - 2 : 0;
        if (flat.size() > limit) {
            flat.resize(limit);
            size_t bi = 0;
            size_t used = 0;
            for (const auto & pr : flat) {
                bi = std::max<size_t>(bi, (size_t) pr.first + 1);
                used++;
            }
            (void) used;
        }
        enc.ids.push_back(cls_id_);
        enc.token_basic.push_back(-1);
        enc.type_ids.push_back(0);
        for (const auto & pr : flat) {
            enc.ids.push_back(pr.second);
            enc.token_basic.push_back(pr.first);
            enc.type_ids.push_back(0);
        }
        enc.ids.push_back(sep_id_);
        enc.token_basic.push_back(-1);
        enc.type_ids.push_back(0);
        return enc;
    }

private:
    std::unordered_map<std::string, int> vocab_;
    int pad_id_ = 0, unk_id_ = 1, cls_id_ = 2, sep_id_ = 3, mask_id_ = 4;
    bool lowercase_ = false;

    void wordpiece(const std::string & token, std::vector<int> & out) const {
        std::vector<Cp> cps = decode_utf8(token);
        if (cps.empty()) return;
        if (cps.size() > 100) {
            out.push_back(unk_id_);
            return;
        }
        size_t start = 0;
        while (start < cps.size()) {
            size_t end = cps.size();
            bool found = false;
            int piece_id = unk_id_;
            while (start < end) {
                std::string sub;
                if (start > 0) sub = "##";
                for (size_t k = start; k < end; k++) append_cp(sub, cps[k].cp);
                auto it = vocab_.find(sub);
                if (it != vocab_.end()) {
                    piece_id = it->second;
                    found = true;
                    break;
                }
                end--;
            }
            if (!found) {
                out.push_back(unk_id_);
                return;
            }
            out.push_back(piece_id);
            start = end;
        }
    }
};

// ------------------------------------------------------------------ character tokenizer (nn_accent)

class CharTokenizer {
public:
    bool load(const std::string & path, std::string & err) {
        std::string text;
        if (!read_file_bytes(path, text, err)) return false;
        size_t pos = 0;
        int idx = 0;
        while (pos <= text.size()) {
            size_t nl = text.find('\n', pos);
            std::string line = nl == std::string::npos ? text.substr(pos) : text.substr(pos, nl - pos);
            if (!line.empty() && line.back() == '\r') line.pop_back();
            if (nl == std::string::npos && line.empty()) break;
            std::string key = lower_utf8(line);
            vocab_[key] = idx++;
            if (nl == std::string::npos) break;
            pos = nl + 1;
        }
        auto get = [&](const char * s, int def) {
            auto it = vocab_.find(s);
            return it == vocab_.end() ? def : it->second;
        };
        pad_id_ = get("[pad]", 0);
        unk_id_ = get("[unk]", 1);
        bos_id_ = get("[bos]", 2);
        eos_id_ = get("[eos]", 3);
        return !vocab_.empty();
    }

    bool encode(const std::string & word, std::vector<int64_t> & ids) const {
        ids.clear();
        ids.push_back(bos_id_);
        for (const Cp & c : decode_utf8(lower_utf8(word))) {
            std::string ch;
            append_cp(ch, c.cp);
            auto it = vocab_.find(ch);
            ids.push_back(it == vocab_.end() ? unk_id_ : it->second);
        }
        ids.push_back(eos_id_);
        return true;
    }

private:
    std::unordered_map<std::string, int> vocab_;
    int pad_id_ = 0, unk_id_ = 1, bos_id_ = 2, eos_id_ = 3;
};

std::vector<float> softmax_row(const float * row, size_t n) {
    std::vector<float> out(n);
    float mx = -std::numeric_limits<float>::infinity();
    for (size_t i = 0; i < n; i++) mx = std::max(mx, row[i]);
    double sum = 0.0;
    for (size_t i = 0; i < n; i++) {
        out[i] = std::exp(row[i] - mx);
        sum += out[i];
    }
    if (sum <= 0.0) return std::vector<float>(n, 0.0f);
    for (size_t i = 0; i < n; i++) out[i] = (float) (out[i] / sum);
    return out;
}

// ------------------------------------------------------------------ text splitting

struct Token {
    size_t start = 0;
    size_t end = 0;
    std::string text;
    bool word = false;
    bool stress_modified = false;
};

std::vector<std::pair<size_t, size_t>> split_sentences(const std::string & text) {
    std::vector<std::pair<size_t, size_t>> out;
    std::vector<Cp> cps = decode_utf8(text);
    size_t start = 0;
    size_t i = 0;
    while (i < cps.size()) {
        uint32_t cp = cps[i].cp;
        bool terminal = cp == '!' || cp == '?' || cp == 0x2026 || cp == '\n';
        if (cp == '.') {
            // A dot ends a sentence only at end of text or before whitespace /
            // a closing quote or another terminal marker; keeps URLs and
            // decimals (example.com, 3.14) intact.
            if (i + 1 >= cps.size()) {
                terminal = true;
            } else {
                uint32_t nx = cps[i + 1].cp;
                terminal = is_space(nx) || nx == '.' || nx == '!' || nx == '?' || nx == 0x2026 ||
                           nx == ')' || nx == ']' || nx == '"' || nx == '\'' || nx == 0x00BB;
            }
        }
        if (!terminal) {
            i++;
            continue;
        }
        size_t end = cps[i].off + cps[i].len;
        size_t j = i + 1;
        while (j < cps.size()) {
            uint32_t n = cps[j].cp;
            if (n == '.' || n == '!' || n == '?' || n == 0x2026 ||
                n == '"' || n == '\'' || n == ')' || n == ']' || n == 0x00BB) {
                end = cps[j].off + cps[j].len;
                j++;
            } else {
                break;
            }
        }
        out.emplace_back(start, end);
        start = end;
        i = j;
    }
    if (start < text.size()) out.emplace_back(start, text.size());
    if (out.empty()) out.emplace_back(0, text.size());
    return out;
}

std::vector<Token> split_tokens(const std::string & sentence) {
    std::vector<Token> out;
    std::vector<Cp> cps = decode_utf8(sentence);
    size_t i = 0;
    while (i < cps.size()) {
        uint32_t cp = cps[i].cp;
        if (is_space(cp)) {
            i++;
            continue;
        }
        size_t start = cps[i].off;
        if (is_word_cp(cp)) {
            size_t j = i;
            while (j < cps.size()) {
                if (is_word_cp(cps[j].cp)) {
                    j++;
                } else if (cps[j].cp == '+' && j + 1 < cps.size() && is_word_cp(cps[j + 1].cp)) {
                    j += 2;
                } else {
                    break;
                }
            }
            size_t end = cps[j - 1].off + cps[j - 1].len;
            Token t;
            t.start = start;
            t.end = end;
            t.text = sentence.substr(start, end - start);
            t.word = true;
            out.push_back(t);
            i = j;
        } else {
            size_t j = i + 1;
            while (j < cps.size() && !is_space(cps[j].cp) && !is_word_cp(cps[j].cp)) j++;
            size_t end = cps[j - 1].off + cps[j - 1].len;
            Token t;
            t.start = start;
            t.end = end;
            t.text = sentence.substr(start, end - start);
            t.word = false;
            out.push_back(t);
            i = j;
        }
    }
    return out;
}

std::vector<std::pair<size_t, size_t>> protected_spans(const std::string & sentence) {
    std::vector<std::pair<size_t, size_t>> out;
    auto lower_ascii = [](char c) -> char {
        return (c >= 'A' && c <= 'Z') ? (char) (c + 32) : c;
    };
    auto starts_ci = [&](size_t pos, const char * pat) -> bool {
        size_t n = std::strlen(pat);
        if (pos + n > sentence.size()) return false;
        for (size_t i = 0; i < n; i++) {
            if (lower_ascii(sentence[pos + i]) != pat[i]) return false;
        }
        return true;
    };
    std::vector<Cp> cps = decode_utf8(sentence);
    for (size_t i = 0; i < cps.size(); i++) {
        size_t off = cps[i].off;
        bool is_url = starts_ci(off, "http://") || starts_ci(off, "https://") || starts_ci(off, "www.");
        if (!is_url) continue;
        // Extend to the next whitespace codepoint.
        size_t j = i;
        while (j < cps.size() && !is_space(cps[j].cp)) j++;
        size_t end = j > i ? cps[j - 1].off + cps[j - 1].len : off;
        out.emplace_back(off, end);
        while (i < j && i < cps.size()) i++;
        if (i > 0) i--;
    }
    return out;
}

std::string normalize_context_spaces(const std::string & text) {
    std::string out = text;
    static const char punc[] = "!\"#$%&'()*,./:;<=>?@[\\]^_`{|}-";
    for (char ch : std::string(punc)) {
        if (ch == '-') {
            std::string pat = std::string(1, ch) + " ";
            size_t pos = 0;
            while ((pos = out.find(pat, pos)) != std::string::npos) {
                out.replace(pos, pat.size(), std::string(1, ch));
            }
        }
        std::string pat = std::string(" ") + ch;
        size_t pos = 0;
        while ((pos = out.find(pat, pos)) != std::string::npos) {
            out.replace(pos, pat.size(), std::string(1, ch));
        }
    }
    for (char & c : out) if (c == '~') c = '-';
    return out;
}

std::string insert_plus_for_dictionary(const std::string & original, const std::string & stressed_lower) {
    std::vector<Cp> oc = decode_utf8(original);
    std::vector<Cp> vc = decode_utf8(stressed_lower);
    std::vector<int> positions;
    int idx = 0;
    for (const Cp & c : vc) {
        if (c.cp == '+') {
            positions.push_back(idx);
        } else {
            idx++;
        }
    }
    if (idx != (int) oc.size()) return std::string();
    std::string out;
    out.reserve(original.size() + positions.size());
    size_t pi = 0;
    for (size_t i = 0; i < oc.size(); i++) {
        while (pi < positions.size() && positions[pi] == (int) i) {
            out.push_back('+');
            pi++;
        }
        out.append(original, oc[i].off, oc[i].len);
    }
    while (pi < positions.size()) out.push_back('+');
    return out;
}

std::string plus_to_acute_token(const std::string & s) {
    std::vector<Cp> cps = decode_utf8(s);
    std::string out;
    out.reserve(s.size() + 8);
    size_t i = 0;
    while (i < cps.size()) {
        if (cps[i].cp == '+' && i + 1 < cps.size() && is_vowel(cps[i + 1].cp)) {
            append_cp(out, cps[i + 1].cp);
            append_cp(out, kAcute);
            i += 2;
        } else if (cps[i].cp == '+') {
            i++;
        } else {
            append_cp(out, cps[i].cp);
            i++;
        }
    }
    return out;
}

std::string apply_case_from_source(const std::string & source, const std::string & accented) {
    // Map accented (with '+' markers) onto original case pattern; lengths of
    // non-plus codepoints are expected to match.
    std::vector<Cp> sc = decode_utf8(source);
    std::vector<Cp> ac = decode_utf8(accented);
    std::vector<Cp> plain;
    std::vector<int> marks_before;
    int plain_idx = 0;
    for (const Cp & c : ac) {
        if (c.cp == '+') {
            marks_before.push_back(plain_idx);
        } else {
            plain.push_back(c);
            plain_idx++;
        }
    }
    if (plain.size() != sc.size()) return accented;
    std::string out;
    size_t mi = 0;
    for (size_t i = 0; i < sc.size(); i++) {
        while (mi < marks_before.size() && marks_before[mi] == (int) i) {
            out.push_back('+');
            mi++;
        }
        uint32_t cp = is_upper(sc[i].cp) ? to_upper_cp(plain[i].cp) : to_lower_cp(plain[i].cp);
        append_cp(out, cp);
    }
    while (mi < marks_before.size()) out.push_back('+');
    return out;
}

} // namespace

std::vector<std::string> tokens_text(const std::vector<Token> & tokens) {
    std::vector<std::string> out;
    out.reserve(tokens.size());
    for (const Token & t : tokens) out.push_back(t.text);
    return out;
}

std::string join_spaces(const std::vector<std::string> & parts) {
    std::string out;
    for (size_t i = 0; i < parts.size(); i++) {
        if (i) out.push_back(' ');
        out += parts[i];
    }
    return out;
}

// ------------------------------------------------------------------ implementation

struct AccentEngine::Impl {
    std::string dir;
    std::string error;
    bool ready = false;
    bool tried = false;
    bool reentrantGuard = false;

    OrtRuntime ort;
    OrtModel omographModel;
    OrtModel stressModel;
    OrtModel yoModel;
    OrtModel accentModel;
    ByteLevelBpe omographTok;
    WordPieceTokenizer stressTok;
    WordPieceTokenizer yoTok;
    CharTokenizer accentTok;
    BinDict accentsDict;
    BinDict omographsDict;
    BinDict yoWordsDict;
    BinDict yoHomographsDict;
    std::unordered_map<int, std::string> stressLabels;
    std::unordered_map<int, std::string> yoLabels;
    std::unordered_map<int, std::string> accentLabels;
    int threads = 2;

    bool init(const std::string & accentDir, int threads_);
    void cleanup();
    std::string process(const std::string & text, bool & changed);
    bool runStress(const WordPieceTokenizer::Encoding & enc, std::vector<std::string> & labels);
    bool runYo(const WordPieceTokenizer::Encoding & enc, std::vector<std::string> & labels);
    bool runOmograph(const std::string & context, const std::string & hypothesis, double & score);
    bool runAccentModel(const std::string & word, std::string & out);
    bool modelInputs(const std::string & modelPath, const std::string & vocabPath, const std::string & configPath,
                     WordPieceTokenizer & tok, OrtModel & model, std::unordered_map<int, std::string> & labels,
                     bool needsTypes);
};

void AccentEngine::Impl::cleanup() {
    omographModel.release(ort);
    stressModel.release(ort);
    yoModel.release(ort);
    accentModel.release(ort);
    ort.unload();
    ready = false;
}

bool AccentEngine::Impl::init(const std::string & accentDir, int threads_) {
    cleanup();
    dir = accentDir;
    if (dir.empty()) {
        error = "accent directory is empty";
        return false;
    }
    threads = threads_ > 0 ? threads_ : 2;
    if (!file_exists(path_join(dir, "onnxruntime.dll"))) {
        error = "accent package not installed (onnxruntime.dll missing)";
        return false;
    }
    if (!ort.load(dir, error)) return false;
    auto fail = [&]() { cleanup(); return false; };
    if (!omographTok.load(path_join(dir, "nn\\omograph\\tokenizer.json"), error)) return fail();
    if (!stressTok.load(path_join(dir, "nn\\stress_usage\\vocab.txt"), error, false)) return fail();
    if (!yoTok.load(path_join(dir, "nn\\yo_homograph\\vocab.txt"), error, false)) return fail();
    if (!accentTok.load(path_join(dir, "nn\\accent\\vocab.txt"), error)) return fail();
    if (!accentsDict.open(path_join(dir, "dict\\accents.bin"), error)) return fail();
    if (!omographsDict.open(path_join(dir, "dict\\omographs.bin"), error)) return fail();
    if (!yoWordsDict.open(path_join(dir, "dict\\yo_words.bin"), error)) return fail();
    if (!yoHomographsDict.open(path_join(dir, "dict\\yo_homographs.bin"), error)) return fail();
    stressLabels = load_id2label(path_join(dir, "nn\\stress_usage\\config.json"));
    yoLabels = load_id2label(path_join(dir, "nn\\yo_homograph\\config.json"));
    accentLabels = load_id2label(path_join(dir, "nn\\accent\\config.json"));
    if (stressLabels.empty()) {
        stressLabels[0] = "NO_STRESS";
        stressLabels[1] = "PUNCT";
        stressLabels[2] = "STRESS";
    }
    if (yoLabels.empty()) {
        yoLabels[0] = "NO_YO";
        yoLabels[1] = "PUNCT";
        yoLabels[2] = "YO";
    }
    if (accentLabels.empty()) {
        accentLabels[0] = "NO";
        accentLabels[1] = "STRESS_PRIMARY";
        accentLabels[2] = "STRESS_SECONDARY";
    }
    if (!omographModel.load(ort, path_join(dir, "nn\\omograph\\model.onnx"), threads, error)) {
        cleanup();
        return false;
    }
    if (!stressModel.load(ort, path_join(dir, "nn\\stress_usage\\model.onnx"), threads, error)) {
        cleanup();
        return false;
    }
    if (!yoModel.load(ort, path_join(dir, "nn\\yo_homograph\\model.onnx"), threads, error)) {
        cleanup();
        return false;
    }
    if (!accentModel.load(ort, path_join(dir, "nn\\accent\\model.onnx"), 1, error)) {
        cleanup();
        return false;
    }
    ready = true;
    log_info("accent: RUAccent native engine loaded from " + dir);
    return true;
}

static bool run_wordpiece_model(const OrtRuntime & ort, const OrtModel & model,
                                const WordPieceTokenizer::Encoding & enc,
                                bool withTypes, std::vector<float> & logits, std::vector<int64_t> & shape,
                                std::string & err) {
    std::vector<std::vector<int64_t>> data;
    std::vector<std::string> names;
    data.push_back(enc.ids);
    names.push_back("input_ids");
    data.push_back(std::vector<int64_t>(enc.ids.size(), 1));
    names.push_back("attention_mask");
    if (withTypes) {
        data.push_back(enc.type_ids);
        names.push_back("token_type_ids");
    }
    return model.run(ort, names, data, logits, shape, err);
}

bool AccentEngine::Impl::runStress(const WordPieceTokenizer::Encoding & enc,
                                   std::vector<std::string> & labels) {
    labels.clear();
    std::vector<float> logits;
    std::vector<int64_t> shape;
    std::string err;
    if (!run_wordpiece_model(ort, stressModel, enc, true, logits, shape, err)) {
        log_warn("accent: stress usage inference failed: " + err);
        return false;
    }
    if (shape.size() != 3 || shape[2] < 1) return false;
    size_t seq = (size_t) shape[1];
    size_t cls = (size_t) shape[2];
    std::vector<std::vector<double>> sums(enc.basics.size(), std::vector<double>(cls, 0.0));
    std::vector<int> counts(enc.basics.size(), 0);
    for (size_t t = 0; t < enc.ids.size() && t < seq; t++) {
        int bi = enc.token_basic[t];
        if (bi < 0 || (size_t) bi >= enc.basics.size()) continue;
        std::vector<float> probs = softmax_row(&logits[t * cls], cls);
        for (size_t c = 0; c < cls; c++) sums[(size_t) bi][c] += probs[c];
        counts[(size_t) bi]++;
    }
    for (size_t i = 0; i < enc.basics.size(); i++) {
        int best = 0;
        double bestv = -1.0;
        for (size_t c = 0; c < cls; c++) {
            double v = counts[i] ? sums[i][c] / counts[i] : 0.0;
            if (v > bestv) {
                bestv = v;
                best = (int) c;
            }
        }
        auto it = stressLabels.find(best);
        labels.push_back(it == stressLabels.end() ? "NO_STRESS" : it->second);
    }
    return true;
}

bool AccentEngine::Impl::runYo(const WordPieceTokenizer::Encoding & enc, std::vector<std::string> & labels) {
    labels.clear();
    std::vector<float> logits;
    std::vector<int64_t> shape;
    std::string err;
    if (!run_wordpiece_model(ort, yoModel, enc, false, logits, shape, err)) {
        log_warn("accent: yo resolver inference failed: " + err);
        return false;
    }
    if (shape.size() != 3 || shape[2] < 1) return false;
    size_t seq = (size_t) shape[1];
    size_t cls = (size_t) shape[2];
    std::vector<std::vector<double>> sums(enc.basics.size(), std::vector<double>(cls, 0.0));
    std::vector<int> counts(enc.basics.size(), 0);
    for (size_t t = 0; t < enc.ids.size() && t < seq; t++) {
        int bi = enc.token_basic[t];
        if (bi < 0 || (size_t) bi >= enc.basics.size()) continue;
        std::vector<float> probs = softmax_row(&logits[t * cls], cls);
        for (size_t c = 0; c < cls; c++) sums[(size_t) bi][c] += probs[c];
        counts[(size_t) bi]++;
    }
    for (size_t i = 0; i < enc.basics.size(); i++) {
        int best = 0;
        double bestv = -1.0;
        for (size_t c = 0; c < cls; c++) {
            double v = counts[i] ? sums[i][c] / counts[i] : 0.0;
            if (v > bestv) {
                bestv = v;
                best = (int) c;
            }
        }
        auto it = yoLabels.find(best);
        labels.push_back(it == yoLabels.end() ? "NO_YO" : it->second);
    }
    return true;
}

bool AccentEngine::Impl::runOmograph(const std::string & context, const std::string & hypothesis,
                                     double & score) {
    std::vector<int64_t> ids = omographTok.encode_pair(context, hypothesis, 512);
    std::vector<int64_t> mask(ids.size(), 1);
    std::vector<std::vector<int64_t>> data;
    data.push_back(ids);
    data.push_back(mask);
    std::vector<std::string> names = {"input_ids", "attention_mask"};
    std::vector<float> logits;
    std::vector<int64_t> shape;
    std::string err;
    if (!omographModel.run(ort, names, data, logits, shape, err)) {
        log_warn("accent: omograph inference failed: " + err);
        return false;
    }
    if (logits.size() < 2) return false;
    std::vector<float> p = softmax_row(logits.data(), 2);
    score = p[1];
    return true;
}

bool AccentEngine::Impl::runAccentModel(const std::string & word, std::string & out) {
    std::vector<int64_t> ids;
    if (!accentTok.encode(word, ids)) return false;
    std::vector<int64_t> mask(ids.size(), 1);
    std::vector<int64_t> types(ids.size(), 0);
    std::vector<std::vector<int64_t>> data = {ids, mask, types};
    std::vector<std::string> names = {"input_ids", "attention_mask", "token_type_ids"};
    std::vector<float> logits;
    std::vector<int64_t> shape;
    std::string err;
    if (!accentModel.run(ort, names, data, logits, shape, err)) {
        log_warn("accent: accent model inference failed: " + err);
        return false;
    }
    if (shape.size() != 3 || shape[2] < 1) return false;
    size_t T = (size_t) shape[1];
    size_t C = (size_t) shape[2];
    std::vector<Cp> chars = decode_utf8(word);
    std::vector<int> plus_before;
    for (size_t t = 0; t < T && t < ids.size(); t++) {
        std::vector<float> p = softmax_row(&logits[t * C], C);
        int best = 0;
        float bestp = p[0];
        for (size_t c = 1; c < C; c++) {
            if (p[c] > bestp) {
                bestp = p[c];
                best = (int) c;
            }
        }
        auto it = accentLabels.find(best);
        std::string label = it == accentLabels.end() ? "NO" : it->second;
        if (t > 0 && label != "NO" && label != "STRESS_SECONDARY" && bestp >= 0.55f) {
            plus_before.push_back((int) t - 1);
        }
    }
    std::string result;
    for (size_t i = 0; i < chars.size(); i++) {
        for (int p : plus_before) if (p == (int) i) result.push_back('+');
        result.append(word, chars[i].off, chars[i].len);
    }
    for (int p : plus_before) if (p >= (int) chars.size()) result.push_back('+');
    out = result;
    return true;
}

std::string AccentEngine::Impl::process(const std::string & text, bool & changed) {
    changed = false;
    std::string result;
    result.reserve(text.size() + 32);
    auto sentences = split_sentences(text);
    for (const auto & range : sentences) {
        if (range.second <= range.first) continue;
        std::string sentence = text.substr(range.first, range.second - range.first);
        std::vector<Token> tokens = split_tokens(sentence);
        if (tokens.empty()) {
            result += sentence;
            continue;
        }
        auto protected_tokens = protected_spans(sentence);
        auto is_protected = [&](const Token & tok) -> bool {
            for (const auto & sp : protected_tokens) {
                if (tok.start >= sp.first && tok.start < sp.second) return true;
            }
            if (tok.start > 0 && (sentence[tok.start - 1] == '@' || sentence[tok.start - 1] == '#')) return true;
            return false;
        };
        // Stress-usage labels (computed on the original sentence, like RUAccent).
        WordPieceTokenizer::Encoding stressEnc = stressTok.encode(sentence, 512);
        std::vector<std::string> stressLabelsByBasic;
        if (!runStress(stressEnc, stressLabelsByBasic)) {
            result += sentence;
            continue;
        }
        // Map basic token start offsets to our word tokens.
        auto label_for_token = [&](const std::vector<std::string> & labels, const WordPieceTokenizer::Encoding & enc,
                                   const Token & tok, const char * def) -> std::string {
            for (size_t i = 0; i < enc.basics.size() && i < labels.size(); i++) {
                const auto & b = enc.basics[i];
                if (b.start == tok.start && b.end == tok.end) return labels[i];
            }
            // Fallback: entity start falls inside the token.
            for (size_t i = 0; i < enc.basics.size() && i < labels.size(); i++) {
                const auto & b = enc.basics[i];
                if (b.start >= tok.start && b.start < tok.end) return labels[i];
            }
            return def;
        };
        // Yo resolver labels only when sentence contains ё (like RUAccent).
        std::vector<std::string> yoLabelsByBasic;
        WordPieceTokenizer::Encoding yoEnc;
        if (contains_lower_yo(sentence)) {
            yoEnc = yoTok.encode(sentence, 512);
            if (!runYo(yoEnc, yoLabelsByBasic)) yoLabelsByBasic.clear();
        }
        // Apply yo_words and yo_homographs.
        for (Token & tok : tokens) {
            if (!tok.word || is_protected(tok) || contains_acute(tok.text)) continue;
            std::string orig = tok.text;
            std::string lower = lower_utf8(orig);
            std::string repl;
            if (yoWordsDict.lookup_one(lower, repl)) {
                tok.text = fix_capital(orig, repl);
            }
            if (!yoLabelsByBasic.empty()) {
                std::string yl = label_for_token(yoLabelsByBasic, yoEnc, tok, "NO_YO");
                if (yl == "YO") {
                    std::string homo;
                    if (yoHomographsDict.lookup_one(lower, homo)) tok.text = fix_capital(orig, homo);
                    else tok.text = orig;
                }
            }
        }
        // Omograph context disambiguation. Classify every occurrence against
        // the same pre-replacement token list (RUAccent batches them this way),
        // then apply the selected variants.
        struct OmographDecision {
            size_t index;
            std::string chosen;
        };
        std::vector<OmographDecision> omographDecisions;
        std::vector<std::string> baseTokens = tokens_text(tokens);
        for (size_t ti = 0; ti < tokens.size(); ti++) {
            Token & tok = tokens[ti];
            if (!tok.word || is_protected(tok) || contains_acute(tok.text) ||
                tok.text.find('+') != std::string::npos) {
                continue;
            }
            std::string lower = lower_utf8(tok.text);
            std::vector<std::string> variants;
            if (!omographsDict.lookup_multi(lower, variants) || variants.size() < 2) continue;
            std::vector<std::string> ctx = baseTokens;
            ctx[ti] = " <w>" + tok.text + "</w> ";
            std::string context = normalize_context_spaces(join_spaces(ctx));
            double best_score = -1.0;
            std::string best;
            bool any = false;
            for (const std::string & hyp : variants) {
                double sc = 0.0;
                if (runOmograph(context, hyp, sc)) {
                    if (!any || sc > best_score) {
                        best_score = sc;
                        best = hyp;
                        any = true;
                    }
                }
            }
            if (any) omographDecisions.push_back(OmographDecision{ti, best});
        }
        for (const OmographDecision & dec : omographDecisions) {
            Token & tok = tokens[dec.index];
            tok.text = apply_case_from_source(tok.text, dec.chosen);
            tok.stress_modified = true;
            changed = true;
        }
        // Dictionary / neural accentuation for remaining words.
        for (Token & tok : tokens) {
            if (!tok.word || is_protected(tok) || !pure_cyrillic_word(tok.text) || contains_acute(tok.text) ||
                tok.text.find('+') != std::string::npos) {
                continue;
            }
            std::string lower = lower_utf8(tok.text);
            if (skip_auto_stress_word(lower)) continue;
            std::string label = label_for_token(stressLabelsByBasic, stressEnc, tok, "NO_STRESS");
            if (label != "STRESS") continue;
            std::string accented;
            if (accentsDict.lookup_one(lower, accented)) {
                std::string with_plus = insert_plus_for_dictionary(tok.text, accented);
                if (!with_plus.empty()) {
                    tok.text = with_plus;
                    tok.stress_modified = true;
                    changed = true;
                    continue;
                }
            }
            if (count_vowels(lower) > 1) {
                std::string out;
                if (runAccentModel(tok.text, out) && !out.empty()) {
                    tok.text = out;
                    tok.stress_modified = true;
                    changed = true;
                }
            }
        }
        // Rebuild sentence preserving all original gaps, then convert inserted
        // '+' markers to combining acute U+0301 after the stressed vowel.
        std::string rebuilt;
        size_t pos = 0;
        for (Token & tok : tokens) {
            if (tok.start > pos) rebuilt.append(sentence, pos, tok.start - pos);
            std::string val = tok.text;
            if (tok.stress_modified) {
                val = plus_to_acute_token(val);
            }
            rebuilt += val;
            pos = tok.end;
        }
        if (pos < sentence.size()) rebuilt.append(sentence, pos, sentence.size() - pos);
        result += rebuilt;
    }
    return result;
}

// ------------------------------------------------------------------ public API

AccentEngine::AccentEngine() : impl_(new Impl()) {}

AccentEngine::~AccentEngine() {
    if (impl_) impl_->cleanup();
}

bool AccentEngine::init(const std::string & accentDirUtf8, int threads) {
    if (!impl_) return false;
    if (impl_->ready) return true;
    if (impl_->reentrantGuard) {
        impl_->error = "reentrant accent initialization";
        return false;
    }
    impl_->reentrantGuard = true;
    impl_->error.clear();
    bool ok = impl_->init(accentDirUtf8, threads);
    impl_->reentrantGuard = false;
    impl_->tried = true;
    return ok;
}

bool AccentEngine::ready() const { return impl_ && impl_->ready; }

const std::string & AccentEngine::lastError() const {
    static const std::string empty;
    return impl_ ? impl_->error : empty;
}

std::string AccentEngine::accentText(const std::string & textUtf8, bool & applied, bool & changed) {
    applied = false;
    changed = false;
    if (!impl_ || !impl_->ready) return textUtf8;
    if (!contains_cyrillic(textUtf8)) return textUtf8;
    applied = true;
    try {
        const auto t0 = Clock::now();
        std::string out = impl_->process(textUtf8, changed);
        const double ms = std::chrono::duration<double, std::milli>(Clock::now() - t0).count();
        if (changed) log_debug("accent: marked Russian stress in " + std::to_string((long long) ms) + " ms");
        return out;
    } catch (const std::exception & e) {
        log_warn(std::string("accent: failed, using plain text: ") + e.what());
        changed = false;
        return textUtf8;
    } catch (...) {
        log_warn("accent: failed, using plain text");
        changed = false;
        return textUtf8;
    }
}

} // namespace chv
