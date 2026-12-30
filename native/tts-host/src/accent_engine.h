#pragma once

#include <memory>
#include <string>
#include <vector>

namespace chv {

// Optional Russian stress-marking engine. Loads the downloaded accent package
// (RUAccent ONNX models + dictionaries + ONNX Runtime DLL) from an explicit
// directory; all inference runs in-process on the CPU. If the package is missing
// or invalid, init() returns false and callers keep the unaccented text.
class AccentEngine {
public:
    AccentEngine();
    ~AccentEngine();
    AccentEngine(const AccentEngine &) = delete;
    AccentEngine & operator=(const AccentEngine &) = delete;

    bool init(const std::string & accentDirUtf8, int threads = 2);
    bool ready() const;
    const std::string & lastError() const;

    // Adds U+0301 stress marks to Russian words. Preserves existing marks,
    // Latin/URLs/punctuation and all whitespace. Returns the original string
    // unchanged if the engine is not ready or accentuation fails.
    std::string accentText(const std::string & textUtf8, bool & applied, bool & changed);

private:
    struct Impl;
    std::unique_ptr<Impl> impl_;
};

}  // namespace chv
