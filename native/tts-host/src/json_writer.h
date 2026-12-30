#pragma once

#include <yyjson.h>

#include <cstdint>
#include <string>

namespace chv {

// Small RAII builder around yyjson's mutable DOM. Every method appends a
// field to the root object; nested containers are returned for callers to
// populate. dump() serializes and frees nothing until the destructor.
class JsonOut {
public:
    JsonOut();
    ~JsonOut();
    JsonOut(const JsonOut &) = delete;
    JsonOut & operator=(const JsonOut &) = delete;

    JsonOut & str(const char * key, const std::string & value);
    JsonOut & u64(const char * key, uint64_t value);
    JsonOut & i64(const char * key, int64_t value);
    JsonOut & integer(const char * key, int value);
    JsonOut & real(const char * key, double value);
    JsonOut & boolean(const char * key, bool value);
    JsonOut & null(const char * key);

    yyjson_mut_val * add_array(const char * key);
    yyjson_mut_val * add_object(const char * key);

    yyjson_mut_val * add_object_to(yyjson_mut_val * array);
    yyjson_mut_val * add_string_to(yyjson_mut_val * array, const std::string & value);
    static void add_string_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key,
                                 const std::string & value);
    static void add_double_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, double value);
    static void add_bool_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, bool value);
    static void add_i64_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, int64_t value);
    static void add_u64_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, uint64_t value);

    std::string dump();
    yyjson_mut_doc * doc() { return doc_; }

private:
    yyjson_mut_doc * doc_ = nullptr;
    yyjson_mut_val * root_ = nullptr;
};

// Read-only JSON document wrapper.
class JsonDoc {
public:
    JsonDoc() = default;
    ~JsonDoc();
    JsonDoc(const JsonDoc &) = delete;
    JsonDoc & operator=(const JsonDoc &) = delete;

    bool parse(const std::string & text, std::string & error);
    yyjson_val * root() const { return root_; }
    void reset();

private:
    yyjson_doc * doc_ = nullptr;
    yyjson_val * root_ = nullptr;
};

bool json_is_obj(yyjson_val * value);
std::string json_string(yyjson_val * obj, const char * key, const std::string & fallback = "",
                        bool * present = nullptr);
bool json_u64(yyjson_val * obj, const char * key, uint64_t & out);
bool json_i64(yyjson_val * obj, const char * key, int64_t & out);
bool json_bool(yyjson_val * obj, const char * key, bool & out);

}  // namespace chv
