// jpdfium_text_pattern_fuzz - fast non-PDF libFuzzer harness for text engines.
//
// Uses explicit framing: [flags:1B] [pattern] \0 [text] \0 [keywordsJson]
// so raw regex backslashes (\\p{L}+, \\b, \\1) and JSON escapes pass straight
// through without FuzzedDataProvider backslash truncation, and exercises PCRE2
// regex compilation/matching, FlashText trie lookup, ICU4C NFC/sentence/BiDi,
// and Luhn validation.

#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <string>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"

namespace {

constexpr size_t kMaxInputSize = 64 * 1024;
constexpr size_t kMaxPatternBytes = 128;
constexpr size_t kMaxTextBytes = 4096;
constexpr size_t kMaxJsonBytes = 4096;

using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeJson;

// Lightweight RFC-8259 check for JSON arrays emitted by text engines: must
// start with '[', end with ']', balance quotes, and contain no unescaped C0
// control characters (< 0x20).
void assertValidJsonArray(const char* json) {
    if (!json) abort();
    const size_t len = std::strlen(json);
    if (len < 2 || json[0] != '[' || json[len - 1] != ']') abort();
    bool inString = false;
    bool escaped = false;
    for (size_t i = 0; i < len; ++i) {
        const auto c = static_cast<unsigned char>(json[i]);
        if (c < 0x20) abort();
        if (inString) {
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                inString = false;
            }
        } else if (c == '"') {
            inString = true;
        }
    }
    if (inString || escaped) abort();
}

std::string takeField(const uint8_t*& cur, const uint8_t* end, size_t maxBytes) {
    if (cur >= end) return {};
    const auto* nul =
        static_cast<const uint8_t*>(std::memchr(cur, '\0', static_cast<size_t>(end - cur)));
    const uint8_t* stop = nul ? nul : end;
    const size_t rawLen = static_cast<size_t>(stop - cur);
    const size_t copyLen = rawLen < maxBytes ? rawLen : maxBytes;
    std::string out(reinterpret_cast<const char*>(cur), copyLen);
    cur = nul ? (nul + 1) : end;
    return out;
}

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size < 2 || size > kMaxInputSize) return 0;
    ensureInit();

    const uint32_t pcreFlags = static_cast<uint32_t>(data[0] & 0x1F);
    const uint8_t* cur = data + 1;
    const uint8_t* const end = data + size;

    const std::string pattern = takeField(cur, end, kMaxPatternBytes);
    const std::string text = takeField(cur, end, kMaxTextBytes);
    const size_t rem = cur < end ? static_cast<size_t>(end - cur) : 0;
    const std::string boundedJson(reinterpret_cast<const char*>(cur),
                                  rem < kMaxJsonBytes ? rem : kMaxJsonBytes);

    // 1. PCRE2 compile + match_all (JIT + UTF/UCP flag combinations).
    if (!pattern.empty()) {
        int64_t handle = 0;
        if (jpdfium_pcre2_compile(pattern.c_str(), pcreFlags, &handle) == JPDFIUM_OK &&
            handle != 0) {
            char* json = nullptr;
            if (jpdfium_pcre2_match_all(handle, text.c_str(), &json) == JPDFIUM_OK) {
                assertValidJsonArray(json);
                freeJson(json);
            }
            jpdfium_pcre2_free(handle);
        }
    }

    // 2. FlashText JSON loader + single-keyword insert + trie scan.
    {
        int64_t ft = 0;
        if (jpdfium_flashtext_create(&ft) == JPDFIUM_OK && ft != 0) {
            if (!boundedJson.empty()) {
                (void)jpdfium_flashtext_add_keywords_json(ft, boundedJson.c_str());
            }
            if (!pattern.empty()) {
                (void)jpdfium_flashtext_add_keyword(ft, pattern.c_str(), "FUZZ");
            }
            char* json = nullptr;
            if (jpdfium_flashtext_find(ft, text.c_str(), &json) == JPDFIUM_OK) {
                assertValidJsonArray(json);
                freeJson(json);
            }
            jpdfium_flashtext_free(ft);
        }
    }

    // 3. ICU4C normalization, sentence segmentation, and BiDi reordering.
    {
        char* out = nullptr;
        if (jpdfium_icu_normalize_nfc(text.c_str(), &out) == JPDFIUM_OK) freeJson(out);
        out = nullptr;
        if (jpdfium_icu_break_sentences(text.c_str(), &out) == JPDFIUM_OK) {
            assertValidJsonArray(out);
            freeJson(out);
        }
        out = nullptr;
        if (jpdfium_icu_bidi_reorder(text.c_str(), &out) == JPDFIUM_OK) freeJson(out);
    }

    // 4. Luhn checksum validator.
    (void)jpdfium_luhn_validate(text.c_str());

    return 0;
}
