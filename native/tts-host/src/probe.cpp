#include "probe.h"

#include "logger.h"

#include <ggml-backend.h>
#include <ggml.h>
#include <yyjson.h>

#include <algorithm>
#include <cctype>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <string>
#include <vector>

namespace chv {

namespace {

std::string ascii_lower(std::string s) {
    for (char & c : s) {
        c = (char) std::tolower((unsigned char) c);
    }
    return s;
}

bool starts_with(const std::string & s, const char * prefix) {
    return s.rfind(prefix, 0) == 0;
}

const char * dev_type_name(enum ggml_backend_dev_type type) {
    switch (type) {
        case GGML_BACKEND_DEVICE_TYPE_CPU:   return "CPU";
        case GGML_BACKEND_DEVICE_TYPE_GPU:   return "GPU";
        case GGML_BACKEND_DEVICE_TYPE_IGPU:  return "IGPU";
        case GGML_BACKEND_DEVICE_TYPE_ACCEL: return "ACCEL";
        case GGML_BACKEND_DEVICE_TYPE_META:  return "META";
    }
    return "UNKNOWN";
}

struct DeviceInfo {
    ggml_backend_dev_t      dev = nullptr;
    std::string             name;
    std::string             description;
    std::string             backend;
    enum ggml_backend_dev_type type = GGML_BACKEND_DEVICE_TYPE_CPU;
    bool                    has_memory = false;
    size_t                  free_bytes = 0;
    size_t                  total_bytes = 0;
    bool                    init_ok = false;
    std::string             init_error;
};

std::string errno_to_utf8(const char * what) {
    return std::string(what ? what : "unknown error");
}

std::vector<DeviceInfo> enumerate_devices() {
    std::vector<DeviceInfo> out;
    ggml_backend_load_all();
    const size_t count = ggml_backend_dev_count();
    for (size_t i = 0; i < count; i++) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        if (d == nullptr) {
            continue;
        }
        DeviceInfo info;
        info.dev = d;
        const char * name = ggml_backend_dev_name(d);
        const char * desc = ggml_backend_dev_description(d);
        info.name = name ? name : "";
        info.description = desc ? desc : "";
        info.type = ggml_backend_dev_type(d);
        ggml_backend_reg_t reg = ggml_backend_dev_backend_reg(d);
        const char * reg_name = reg ? ggml_backend_reg_name(reg) : nullptr;
        info.backend = reg_name ? reg_name : "";
        size_t fr = 0, total = 0;
        ggml_backend_dev_memory(d, &fr, &total);
        if (total > 0) {
            info.has_memory = true;
            info.free_bytes = fr;
            info.total_bytes = total;
        }
        out.push_back(std::move(info));
    }
    return out;
}

// Any GPU synthesis needs at least 6 GiB total VRAM; smaller cards (4 GB
// RX 570 and similar) are blocked for every selector, not only auto.
// Auto additionally keeps the 4 GiB free threshold so a 6 GB card that is
// already busy falls back to CPU unless the user explicitly selects it.
constexpr size_t kMinGpuTotalBytes = (size_t) 6 * 1024 * 1024 * 1024;
constexpr size_t kMinAutoGpuFreeBytes = (size_t) 4 * 1024 * 1024 * 1024;

bool gpu_supported(const DeviceInfo & d) {
    if (!d.has_memory || d.total_bytes == 0) {
        return true;
    }
    return d.total_bytes >= kMinGpuTotalBytes;
}

bool gpu_fits_auto(const DeviceInfo & d) {
    if (!gpu_supported(d)) {
        return false;
    }
    if (!d.has_memory) {
        return true;
    }
    return d.free_bytes >= kMinAutoGpuFreeBytes;
}

// Order candidates for the requested selector. Mirrors the product policy:
// auto = CUDA -> Vulkan -> other GPU -> CPU (GPUs with free VRAM >= 3000 MB).
// Explicit aliases select a family without the VRAM filter.
std::vector<size_t> candidate_indices(const std::string & requested, const std::vector<DeviceInfo> & devs,
                                      std::string & error) {
    std::vector<size_t> out;
    const std::string sel = ascii_lower(requested.empty() ? "auto" : requested);
    auto add_matching = [&](const std::string & trimmed) {
        for (size_t i = 0; i < devs.size(); i++) {
            if (devs[i].name == trimmed) {
                if (!gpu_supported(devs[i])) {
                    return;
                }
                out.push_back(i);
                return;
            }
        }
    };
    auto add_prefix = [&](const char * prefix) {
        for (size_t i = 0; i < devs.size(); i++) {
            if (starts_with(devs[i].name, prefix) && gpu_supported(devs[i])) {
                out.push_back(i);
            }
        }
    };
    auto add_auto_prefix = [&](const char * prefix) {
        for (size_t i = 0; i < devs.size(); i++) {
            if (starts_with(devs[i].name, prefix) && gpu_fits_auto(devs[i])) {
                out.push_back(i);
            }
        }
    };
    if (sel == "auto") {
        add_auto_prefix("CUDA");
        add_auto_prefix("Vulkan");
        for (size_t i = 0; i < devs.size(); i++) {
            const auto t = devs[i].type;
            if ((t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) &&
                !starts_with(devs[i].name, "CUDA") && !starts_with(devs[i].name, "Vulkan") &&
                gpu_fits_auto(devs[i])) {
                out.push_back(i);
            }
        }
        add_prefix("CPU");
        if (out.empty()) {
            for (size_t i = 0; i < devs.size(); i++) {
                out.push_back(i);
            }
        }
    } else if (sel == "cuda" || sel == "nvidia") {
        add_prefix("CUDA");
    } else if (sel == "vulkan") {
        add_prefix("Vulkan");
    } else if (sel == "cpu") {
        add_prefix("CPU");
    } else if (sel == "gpu") {
        for (size_t i = 0; i < devs.size(); i++) {
            const auto t = devs[i].type;
            if ((t == GGML_BACKEND_DEVICE_TYPE_GPU || t == GGML_BACKEND_DEVICE_TYPE_IGPU) &&
                gpu_supported(devs[i])) {
                out.push_back(i);
            }
        }
    } else {
        add_matching(requested);
    }
    if (out.empty()) {
        std::string available;
        for (const auto & d : devs) {
            if (!available.empty()) {
                available += ", ";
            }
            available += d.name;
        }
        error = "device selector '" + requested + "' matched no ggml device (available: " + available + ")";
    }
    return out;
}

std::string build_json(const std::string & requested, const std::string & build_backend,
                       const std::vector<DeviceInfo> & devs, bool ok, const std::string & selected,
                       const std::string & error) {
    yyjson_mut_doc * doc = yyjson_mut_doc_new(nullptr);
    yyjson_mut_val * root = yyjson_mut_obj(doc);
    yyjson_mut_doc_set_root(doc, root);

    yyjson_mut_obj_add_bool(doc, root, "ok", ok);
    yyjson_mut_obj_add_strcpy(doc, root, "requested", requested.empty() ? "auto" : requested.c_str());
    yyjson_mut_obj_add_strcpy(doc, root, "buildBackend", build_backend.c_str());
    yyjson_mut_obj_add_strcpy(doc, root, "version", CHATVOICE_HOST_VERSION);
    if (selected.empty()) {
        yyjson_mut_obj_add_null(doc, root, "selected");
    } else {
        yyjson_mut_obj_add_strcpy(doc, root, "selected", selected.c_str());
    }
    if (!error.empty()) {
        yyjson_mut_obj_add_strcpy(doc, root, "error", error.c_str());
    }

    yyjson_mut_val * arr = yyjson_mut_arr(doc);
    yyjson_mut_obj_add_val(doc, root, "devices", arr);
    for (size_t i = 0; i < devs.size(); i++) {
        const DeviceInfo & d = devs[i];
        yyjson_mut_val * obj = yyjson_mut_obj(doc);
        yyjson_mut_arr_add_val(arr, obj);
        yyjson_mut_obj_add_uint(doc, obj, "index", (uint64_t) i);
        yyjson_mut_obj_add_strcpy(doc, obj, "name", d.name.c_str());
        yyjson_mut_obj_add_strcpy(doc, obj, "description", d.description.c_str());
        yyjson_mut_obj_add_strcpy(doc, obj, "backend", d.backend.c_str());
        yyjson_mut_obj_add_strcpy(doc, obj, "type", dev_type_name(d.type));
        if (d.has_memory) {
            yyjson_mut_obj_add_real(doc, obj, "freeMB", (double) d.free_bytes / (1024.0 * 1024.0));
            yyjson_mut_obj_add_real(doc, obj, "totalMB", (double) d.total_bytes / (1024.0 * 1024.0));
        } else {
            yyjson_mut_obj_add_null(doc, obj, "freeMB");
            yyjson_mut_obj_add_null(doc, obj, "totalMB");
        }
        yyjson_mut_obj_add_bool(doc, obj, "initOk", d.init_ok);
        if (!d.init_error.empty()) {
            yyjson_mut_obj_add_strcpy(doc, obj, "initError", d.init_error.c_str());
        }
    }

    size_t len = 0;
    char * json = yyjson_mut_write(doc, YYJSON_WRITE_NOFLAG, &len);
    std::string out;
    if (json != nullptr) {
        out.assign(json, len);
        std::free(json);
    }
    yyjson_mut_doc_free(doc);
    return out;
}

}  // namespace

ProbeResult run_probe(const std::string & requested_device, const std::string & build_backend) {
    ProbeResult result;
    std::vector<DeviceInfo> devs = enumerate_devices();
    if (devs.empty()) {
        result.error = "no ggml backend devices available (check backend DLLs next to the host executable)";
        result.json = build_json(requested_device, build_backend, devs, false, "", result.error);
        return result;
    }

    std::string select_error;
    std::vector<size_t> candidates = candidate_indices(requested_device, devs, select_error);
    if (candidates.empty()) {
        result.error = select_error;
        result.json = build_json(requested_device, build_backend, devs, false, "", result.error);
        return result;
    }

    // Try candidates in policy order and test actual backend initialization,
    // not just enumeration (driver/loader failures surface here).
    for (size_t idx : candidates) {
        DeviceInfo & d = devs[idx];
        std::string init_error;
        ggml_backend_t backend = nullptr;
        try {
            backend = ggml_backend_dev_init(d.dev, nullptr);
        } catch (...) {
            init_error = "backend init threw an exception";
            backend = nullptr;
        }
        if (backend != nullptr) {
            d.init_ok = true;
            ggml_backend_free(backend);
            result.ok = true;
            result.json = build_json(requested_device, build_backend, devs, true, d.name, "");
            return result;
        }
        d.init_ok = false;
        if (init_error.empty()) {
            init_error = "ggml_backend_dev_init returned NULL";
        }
        d.init_error = init_error;
    }

    result.error = "no candidate device initialized successfully";
    result.json = build_json(requested_device, build_backend, devs, false, "", result.error);
    return result;
}


bool resolve_device_name(const std::string & requested_device, bool test_init, std::string & out_name,
                         std::string & error) {
    out_name.clear();
    std::vector<DeviceInfo> devs = enumerate_devices();
    if (devs.empty()) {
        error = "no ggml backend devices available (check backend DLLs next to the host executable)";
        return false;
    }
    std::vector<size_t> candidates = candidate_indices(requested_device, devs, error);
    if (candidates.empty()) {
        return false;
    }
    if (!test_init) {
        out_name = devs[candidates[0]].name;
        return true;
    }
    std::string last_error;
    for (size_t idx : candidates) {
        ggml_backend_t backend = nullptr;
        try {
            backend = ggml_backend_dev_init(devs[idx].dev, nullptr);
        } catch (...) {
            backend = nullptr;
            last_error = devs[idx].name + ": init threw an exception";
        }
        if (backend != nullptr) {
            ggml_backend_free(backend);
            out_name = devs[idx].name;
            return true;
        }
        if (last_error.empty()) {
            last_error = devs[idx].name + ": ggml_backend_dev_init returned NULL";
        }
    }
    error = "no candidate device initialized successfully (" + last_error + ")";
    return false;
}

}  // namespace chv
