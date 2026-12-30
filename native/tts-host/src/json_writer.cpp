#include "json_writer.h"

#include <cstdlib>
#include <cstring>

namespace chv {

JsonOut::JsonOut() {
    doc_ = yyjson_mut_doc_new(nullptr);
    root_ = yyjson_mut_obj(doc_);
    yyjson_mut_doc_set_root(doc_, root_);
}

JsonOut::~JsonOut() {
    if (doc_ != nullptr) {
        yyjson_mut_doc_free(doc_);
        doc_ = nullptr;
        root_ = nullptr;
    }
}

JsonOut & JsonOut::str(const char * key, const std::string & value) {
    yyjson_mut_obj_add_strcpy(doc_, root_, key, value.c_str());
    return *this;
}

JsonOut & JsonOut::u64(const char * key, uint64_t value) {
    yyjson_mut_obj_add_uint(doc_, root_, key, value);
    return *this;
}

JsonOut & JsonOut::i64(const char * key, int64_t value) {
    yyjson_mut_obj_add_sint(doc_, root_, key, value);
    return *this;
}

JsonOut & JsonOut::integer(const char * key, int value) {
    yyjson_mut_obj_add_int(doc_, root_, key, (int64_t) value);
    return *this;
}

JsonOut & JsonOut::real(const char * key, double value) {
    yyjson_mut_obj_add_real(doc_, root_, key, value);
    return *this;
}

JsonOut & JsonOut::boolean(const char * key, bool value) {
    yyjson_mut_obj_add_bool(doc_, root_, key, value);
    return *this;
}

JsonOut & JsonOut::null(const char * key) {
    yyjson_mut_obj_add_null(doc_, root_, key);
    return *this;
}

yyjson_mut_val * JsonOut::add_array(const char * key) {
    yyjson_mut_val * arr = yyjson_mut_arr(doc_);
    yyjson_mut_obj_add_val(doc_, root_, key, arr);
    return arr;
}

yyjson_mut_val * JsonOut::add_object(const char * key) {
    yyjson_mut_val * obj = yyjson_mut_obj(doc_);
    yyjson_mut_obj_add_val(doc_, root_, key, obj);
    return obj;
}

yyjson_mut_val * JsonOut::add_object_to(yyjson_mut_val * array) {
    yyjson_mut_val * obj = yyjson_mut_obj(doc_);
    yyjson_mut_arr_add_val(array, obj);
    return obj;
}

yyjson_mut_val * JsonOut::add_string_to(yyjson_mut_val * array, const std::string & value) {
    yyjson_mut_arr_add_strcpy(doc_, array, value.c_str());
    return nullptr;
}

void JsonOut::add_string_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key,
                               const std::string & value) {
    yyjson_mut_obj_add_strcpy(doc, object, key, value.c_str());
}

void JsonOut::add_double_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, double value) {
    yyjson_mut_obj_add_real(doc, object, key, value);
}

void JsonOut::add_bool_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, bool value) {
    yyjson_mut_obj_add_bool(doc, object, key, value);
}

void JsonOut::add_i64_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, int64_t value) {
    yyjson_mut_obj_add_sint(doc, object, key, value);
}

void JsonOut::add_u64_field(yyjson_mut_doc * doc, yyjson_mut_val * object, const char * key, uint64_t value) {
    yyjson_mut_obj_add_uint(doc, object, key, value);
}

std::string JsonOut::dump() {
    size_t len = 0;
    char * json = yyjson_mut_write(doc_, YYJSON_WRITE_NOFLAG, &len);
    if (json == nullptr) {
        return "{}";
    }
    std::string out(json, len);
    std::free(json);
    return out;
}

JsonDoc::~JsonDoc() { reset(); }

void JsonDoc::reset() {
    if (doc_ != nullptr) {
        yyjson_doc_free(doc_);
        doc_ = nullptr;
        root_ = nullptr;
    }
}

bool JsonDoc::parse(const std::string & text, std::string & error) {
    reset();
    yyjson_read_err err{};
    doc_ = yyjson_read_opts(const_cast<char *>(text.data()), text.size(), YYJSON_READ_NOFLAG, nullptr, &err);
    if (doc_ == nullptr) {
        error = err.msg ? std::string(err.msg) : std::string("JSON parse error");
        return false;
    }
    root_ = yyjson_doc_get_root(doc_);
    if (root_ == nullptr || !yyjson_is_obj(root_)) {
        reset();
        error = "JSON root must be an object";
        return false;
    }
    return true;
}

bool json_is_obj(yyjson_val * value) { return value != nullptr && yyjson_is_obj(value); }

std::string json_string(yyjson_val * obj, const char * key, const std::string & fallback, bool * present) {
    if (present != nullptr) {
        *present = false;
    }
    yyjson_val * v = yyjson_obj_get(obj, key);
    if (v == nullptr || !yyjson_is_str(v)) {
        return fallback;
    }
    if (present != nullptr) {
        *present = true;
    }
    return std::string(yyjson_get_str(v), yyjson_get_len(v));
}

bool json_u64(yyjson_val * obj, const char * key, uint64_t & out) {
    yyjson_val * v = yyjson_obj_get(obj, key);
    if (v == nullptr || !yyjson_is_uint(v)) {
        return false;
    }
    out = yyjson_get_uint(v);
    return true;
}

bool json_i64(yyjson_val * obj, const char * key, int64_t & out) {
    yyjson_val * v = yyjson_obj_get(obj, key);
    if (v == nullptr) {
        return false;
    }
    if (yyjson_is_sint(v)) {
        out = (int64_t) yyjson_get_sint(v);
        return true;
    }
    if (yyjson_is_uint(v)) {
        const uint64_t u = yyjson_get_uint(v);
        if (u > (uint64_t) INT64_MAX) {
            return false;
        }
        out = (int64_t) u;
        return true;
    }
    return false;
}

bool json_bool(yyjson_val * obj, const char * key, bool & out) {
    yyjson_val * v = yyjson_obj_get(obj, key);
    if (v == nullptr || !yyjson_is_bool(v)) {
        return false;
    }
    out = yyjson_get_bool(v);
    return true;
}

}  // namespace chv
