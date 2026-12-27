// jpdfium_fuzz_common.h - shared initialization and C-buffer ownership helpers
// for the standalone libFuzzer harnesses.

#pragma once

#include <cstdint>
#include <memory>

#include "jpdfium.h"

inline void ensureInit() {
    static bool initialized = false;
    if (!initialized) {
        jpdfium_init();
        initialized = true;
    }
}

struct BufferDeleter {
    void operator()(uint8_t* buffer) const noexcept {
        if (buffer) jpdfium_free_buffer(buffer);
    }
};

struct JsonDeleter {
    void operator()(char* json) const noexcept {
        if (json) jpdfium_free_string(json);
    }
};

using UniqueBuffer = std::unique_ptr<uint8_t, BufferDeleter>;
using UniqueJson = std::unique_ptr<char, JsonDeleter>;

inline void freeBuffer(uint8_t* buffer) {
    if (buffer) jpdfium_free_buffer(buffer);
}

inline void freeJson(char* json) {
    if (json) jpdfium_free_string(json);
}
