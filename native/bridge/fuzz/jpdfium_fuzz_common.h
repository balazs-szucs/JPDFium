#pragma once

// Shared helpers for JPDFium libFuzzer harnesses.
//
// Design choices:
//   - JSIMD_FORCENONE=1 avoids libjpeg-turbo SIMD noise under sanitizers and
//     keeps decoder behavior deterministic across CPU architectures.
//   - qpdf::global::options::fuzz_mode(true) is intentionally NOT enabled:
//     qpdf 12's fuzz mode eagerly normalizes /Type /Pages leaf dicts to
//     /Type /Page during parsing, which hides malformed page trees from
//     JPDFium's pageTreeGenerateSafe() guard against PDFium SIGTRAP.
//   - Split-half FNV-1a hashing derives render flags and option knobs from the
//     input bytes without consuming header or trailer bytes, keeping raw PDF
//     seed corpora intact.
//   - Fast %PDF- prefix gating separates raw-format payloads from PDF inputs
//     in dual-mode targets.

#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>

#include "jpdfium.h"
#include "jpdfium_rust.h"

namespace jpdfium_fuzz {

struct HashPair {
    uint64_t a;
    uint64_t b;
};

inline void ensureInit() {
    static bool initialized = false;
    if (!initialized) {
#ifndef _WIN32
        setenv("JSIMD_FORCENONE", "1", 1);
#endif
        jpdfium_init();
        initialized = true;
    }
}

inline uint64_t fnv1a64(const uint8_t* data, size_t len) {
    uint64_t h = 14695981039346656037ULL;
    for (size_t i = 0; i < len; ++i) {
        h ^= static_cast<uint64_t>(data[i]);
        h *= 1099511628211ULL;
    }
    return h;
}

inline HashPair deriveHashPair(const uint8_t* data, size_t size) {
    const size_t mid = size / 2;
    return {fnv1a64(data, mid), fnv1a64(data + mid, size - mid)};
}

inline bool isPdfPrefix(const uint8_t* data, size_t size) {
    return size >= 5 && data[0] == '%' && data[1] == 'P' && data[2] == 'D' && data[3] == 'F' &&
           data[4] == '-';
}

inline void freeBuffer(uint8_t* buf) {
    if (buf) jpdfium_free_buffer(buf);
}

inline void freeRustBuffer(uint8_t* buf) {
    if (buf) jpdfium_rust_free(buf);
}

inline void freeJson(char* json) {
    if (json) jpdfium_free_string(json);
}

// Round-trip invariant: bytes we produced must re-open. A save/repair output
// that fails to parse is a corruption finding even when nothing crashed.
// Known trigger, recorded rather than suppressed: page_to_image on a
// pathological document whose page object is also the catalog /Pages root
// (self-referencing /Pages, no /Type/Page leaf). The bridge fails that
// operation loudly, but the delete has already committed in memory, so a
// later save can still emit unreadable bytes and trip this check.
inline void checkReopens(const uint8_t* bytes, int64_t len) {
    if (!bytes || len <= 0) return;  // failed producers leave no output to check
    int64_t reopened = 0;
    if (jpdfium_doc_open_bytes(bytes, len, &reopened) == JPDFIUM_OK) {
        jpdfium_doc_close(reopened);
        return;
    }
    abort();
}

// Derive a bounded, NUL-terminated ASCII word from fuzz bytes.
inline void makeAsciiWord(const uint8_t* data, size_t size, size_t offset, char* out,
                          size_t outLen) {
    const size_t n = outLen - 1;
    for (size_t i = 0; i < n; ++i) {
        out[i] = static_cast<char>('a' + (data[(offset + i * 7) % size] % 26));
    }
    out[n] = '\0';
}

// Derive a bounded, NUL-terminated word from raw fuzz bytes so redaction and
// metadata engines see attacker-shaped terms, not just fixed ASCII words.
inline void makeRawWord(const uint8_t* data, size_t size, size_t seed, char* out, size_t outLen) {
    const size_t n = outLen - 1;
    for (size_t i = 0; i < n; ++i) {
        out[i] = static_cast<char>(data[(i * 7 + seed) % size]);
    }
    out[n] = '\0';
}

struct DocGuard {
    int64_t handle = 0;
    DocGuard() = default;
    explicit DocGuard(int64_t h) : handle(h) {}
    DocGuard(const DocGuard&) = delete;
    DocGuard& operator=(const DocGuard&) = delete;
    ~DocGuard() {
        if (handle != 0) jpdfium_doc_close(handle);
    }
    void reset(int64_t h = 0) {
        if (handle != 0) jpdfium_doc_close(handle);
        handle = h;
    }
};

struct PageGuard {
    int64_t handle = 0;
    PageGuard() = default;
    explicit PageGuard(int64_t h) : handle(h) {}
    PageGuard(const PageGuard&) = delete;
    PageGuard& operator=(const PageGuard&) = delete;
    ~PageGuard() {
        if (handle != 0) jpdfium_page_close(handle);
    }
    void reset(int64_t h = 0) {
        if (handle != 0) jpdfium_page_close(handle);
        handle = h;
    }
};

// Low 15 bits cover the public FPDF_RENDER_* flags (annotations, LCD text,
// grayscale, reverse byte order, limited image cache, halftone, printing, and
// smooth-path/text/image disables).
inline int32_t deriveRenderFlags(HashPair hp) {
    return static_cast<int32_t>(hp.a & 0x7FFF);
}

}  // namespace jpdfium_fuzz
