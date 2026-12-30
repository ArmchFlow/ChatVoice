#pragma once

#include <string>

namespace chv {

struct ProbeResult {
    bool        ok = false;
    std::string error;
    std::string json;
};

// Enumerate and test ggml devices. Prints a single JSON object to stdout.
// Does not load any model weights.
ProbeResult run_probe(const std::string & requested_device, const std::string & build_backend);

// Resolve a selector (auto, cuda, vulkan, cpu or exact ggml device name) to a
// concrete device name usable by qt_init (e.g. CUDA0 / Vulkan0 / CPU). With
// test_init=true each candidate is initialized and freed before selection,
// matching the probe behavior; explicit family selectors never fall back to
// another family.
bool resolve_device_name(const std::string & requested_device, bool test_init, std::string & out_name,
                         std::string & error);

}  // namespace chv
