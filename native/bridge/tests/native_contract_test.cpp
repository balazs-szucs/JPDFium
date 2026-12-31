// native_contract_test - valid-path, JSON, geometry, and file-safety contracts.

#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iterator>
#include <limits>
#include <string>
#include <string_view>
#include <vector>

#include "jpdfium.h"

#ifndef JPDFIUM_TEST_FONT_PATH
#define JPDFIUM_TEST_FONT_PATH "../jpdfium/src/test/resources/fonts/DejaVuSerif.ttf"
#endif

namespace {

int g_failures = 0;
long long g_checks = 0;

#define CHECK(cond, what)                                                                         \
    do {                                                                                          \
        ++g_checks;                                                                               \
        if (!(cond)) {                                                                            \
            std::fprintf(stderr, "native_contract_test: FAIL %s (line %d): %s\n", what, __LINE__, \
                         #cond);                                                                  \
            ++g_failures;                                                                         \
        }                                                                                         \
    } while (0)

class JsonValidator {
   public:
    explicit JsonValidator(const std::string_view text)
        : p_(text.data()), end_(text.data() + text.size()) {}

    [[nodiscard]] bool valid() {
        skipSpace();
        if (!parseValue(0)) return false;
        skipSpace();
        return p_ == end_;
    }

   private:
    const char* p_;
    const char* end_;

    void skipSpace() {
        while (p_ < end_ && (*p_ == ' ' || *p_ == '\t' || *p_ == '\n' || *p_ == '\r')) ++p_;
    }

    bool literal(const char* text) {
        const size_t n = std::strlen(text);
        if (static_cast<size_t>(end_ - p_) < n || std::memcmp(p_, text, n) != 0) return false;
        p_ += n;
        return true;
    }

    bool parseString() {
        if (p_ >= end_ || *p_ != '"') return false;
        ++p_;
        while (p_ < end_) {
            const unsigned char c = static_cast<unsigned char>(*p_++);
            if (c == '"') return true;
            if (c < 0x20) return false;
            if (c != '\\') continue;
            if (p_ >= end_) return false;
            const char esc = *p_++;
            if (esc == '"' || esc == '\\' || esc == '/' || esc == 'b' || esc == 'f' || esc == 'n' ||
                esc == 'r' || esc == 't') {
                continue;
            }
            if (esc != 'u' || end_ - p_ < 4) return false;
            for (int i = 0; i < 4; ++i) {
                const char h = p_[i];
                const bool hex =
                    (h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F');
                if (!hex) return false;
            }
            p_ += 4;
        }
        return false;
    }

    bool parseNumber() {
        if (p_ < end_ && *p_ == '-') ++p_;
        if (p_ >= end_ || *p_ < '0' || *p_ > '9') return false;
        if (*p_ == '0') {
            ++p_;
        } else {
            while (p_ < end_ && *p_ >= '0' && *p_ <= '9') ++p_;
        }
        if (p_ < end_ && *p_ == '.') {
            ++p_;
            if (p_ >= end_ || *p_ < '0' || *p_ > '9') return false;
            while (p_ < end_ && *p_ >= '0' && *p_ <= '9') ++p_;
        }
        if (p_ < end_ && (*p_ == 'e' || *p_ == 'E')) {
            ++p_;
            if (p_ < end_ && (*p_ == '+' || *p_ == '-')) ++p_;
            if (p_ >= end_ || *p_ < '0' || *p_ > '9') return false;
            while (p_ < end_ && *p_ >= '0' && *p_ <= '9') ++p_;
        }
        return true;
    }

    bool parseValue(const int depth) {
        if (depth > 64) return false;
        skipSpace();
        if (p_ >= end_) return false;
        switch (*p_) {
            case '"':
                return parseString();
            case '{': {
                ++p_;
                skipSpace();
                if (p_ < end_ && *p_ == '}') {
                    ++p_;
                    return true;
                }
                for (;;) {
                    if (!parseString()) return false;
                    skipSpace();
                    if (p_ >= end_ || *p_ != ':') return false;
                    ++p_;
                    if (!parseValue(depth + 1)) return false;
                    skipSpace();
                    if (p_ < end_ && *p_ == ',') {
                        ++p_;
                        skipSpace();
                        continue;
                    }
                    if (p_ < end_ && *p_ == '}') {
                        ++p_;
                        return true;
                    }
                    return false;
                }
            }
            case '[': {
                ++p_;
                skipSpace();
                if (p_ < end_ && *p_ == ']') {
                    ++p_;
                    return true;
                }
                for (;;) {
                    if (!parseValue(depth + 1)) return false;
                    skipSpace();
                    if (p_ < end_ && *p_ == ',') {
                        ++p_;
                        skipSpace();
                        continue;
                    }
                    if (p_ < end_ && *p_ == ']') {
                        ++p_;
                        return true;
                    }
                    return false;
                }
            }
            case 't':
                return literal("true");
            case 'f':
                return literal("false");
            case 'n':
                return literal("null");
            default:
                return parseNumber();
        }
    }
};

void checkJson(const char* name, const char* json) {
    CHECK(json != nullptr, name);
    if (json == nullptr) return;
    ++g_checks;
    if (!JsonValidator(json).valid()) {
        std::fprintf(stderr, "native_contract_test: invalid JSON for %s: %.240s\n", name, json);
        ++g_failures;
    }
}

std::string makeTextPdf(const std::string& fontName, const std::string& text) {
    std::string objs[6];
    objs[1] = "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n";
    objs[2] = "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n";
    objs[3] =
        "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
        "/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n";
    objs[4] = "4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont " + fontName + " >>\nendobj\n";
    std::string stream = "BT /F1 14 Tf 100 700 Td (" + text + ") Tj ET\n";
    objs[5] = "5 0 obj\n<< /Length " + std::to_string(stream.size()) + " >>\nstream\n" + stream +
              "endstream\nendobj\n";

    std::string body = "%PDF-1.4\n";
    size_t offsets[6] = {};
    for (int i = 1; i <= 5; ++i) {
        offsets[i] = body.size();
        body += objs[i];
    }
    std::string xref = "xref\n0 6\n0000000000 65535 f \n";
    char line[64];
    for (int i = 1; i <= 5; ++i) {
        std::snprintf(line, sizeof(line), "%010zu 00000 n \n", offsets[i]);
        xref += line;
    }
    const size_t xrefOffset = body.size();
    body += xref;
    body += "trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n";
    body += std::to_string(xrefOffset);
    body += "\n%%EOF\n";
    return body;
}

void testPcre2JsonEscaping() {
    int64_t handle = 0;
    CHECK(jpdfium_pcre2_compile("(?s).+", 0, &handle) == JPDFIUM_OK && handle != 0,
          "pcre2 compile for JSON test");
    if (handle == 0) return;

    const char* text =
        "a\"b\\c\nd\te\x01"
        "f";
    char* json = nullptr;
    CHECK(jpdfium_pcre2_match_all(handle, text, &json) == JPDFIUM_OK, "pcre2 match_all");
    checkJson("pcre2 match_all JSON", json);
    if (json != nullptr) {
        CHECK(std::strstr(json, "\\u0001") != nullptr, "pcre2 escapes control byte");
        CHECK(std::strstr(json, "\\\"") != nullptr, "pcre2 escapes quote");
        CHECK(std::strstr(json, "\\n") != nullptr, "pcre2 escapes newline");
        jpdfium_free_string(json);
    }
    jpdfium_pcre2_free(handle);
}

void testFlashtextJsonEscaping() {
    int64_t handle = 0;
    CHECK(jpdfium_flashtext_create(&handle) == JPDFIUM_OK && handle != 0,
          "flashtext create for JSON test");
    if (handle == 0) return;

    std::string keyword = "secret\"x\\y\nlong";
    keyword.append(700, 'a');
    const std::string label = "lab\"el\\\x01";
    CHECK(jpdfium_flashtext_add_keyword(handle, keyword.c_str(), label.c_str()) == JPDFIUM_OK,
          "flashtext add special keyword");
    char* json = nullptr;
    CHECK(jpdfium_flashtext_find(handle, keyword.c_str(), &json) == JPDFIUM_OK,
          "flashtext find special keyword");
    checkJson("flashtext find JSON", json);
    if (json != nullptr) {
        CHECK(std::strlen(json) > 700, "flashtext output is not truncated");
        CHECK(std::strstr(json, "\\u0001") != nullptr, "flashtext escapes control byte");
        CHECK(std::strstr(json, "\\\"") != nullptr, "flashtext escapes quote");
        jpdfium_free_string(json);
    }
    jpdfium_flashtext_free(handle);
}

void testFlashtextJsonParser() {
    int64_t handle = 0;
    CHECK(jpdfium_flashtext_create(&handle) == JPDFIUM_OK && handle != 0,
          "flashtext create for JSON parser test");
    if (handle == 0) return;

    const char* spec = R"([{"keyword":"secret\"x\\y\n\u0001z","label":"lab\"el\\\u0001"},)"
                       R"({"keyword":"plain","label":"P","extra":{"nested":[1,true,null]}}])";
    CHECK(jpdfium_flashtext_add_keywords_json(handle, spec) == JPDFIUM_OK,
          "flashtext adds escaped JSON keywords");
    std::string text = std::string("pre ") + "secret\"x\\y\n\x01" + "z post";
    char* json = nullptr;
    CHECK(jpdfium_flashtext_find(handle, text.c_str(), &json) == JPDFIUM_OK,
          "flashtext finds escaped keyword");
    checkJson("flashtext escaped keyword JSON", json);
    if (json != nullptr) {
        CHECK(std::strstr(json, "\"start\":4") != nullptr, "flashtext match offset");
        CHECK(std::strstr(json, "\"keyword\":\"secret\\\"x\\\\y\\n\\u0001z\"") != nullptr,
              "flashtext decodes keyword escapes");
        CHECK(std::strstr(json, "\"label\":\"lab\\\"el\\\\\\u0001\"") != nullptr,
              "flashtext decodes label escapes");
        jpdfium_free_string(json);
    }
    CHECK(jpdfium_flashtext_add_keywords_json(handle, "not json") == JPDFIUM_ERR_INVALID,
          "flashtext rejects malformed JSON");
    CHECK(jpdfium_flashtext_add_keywords_json(handle, "[{\"keyword\":\"a\"}]x") ==
              JPDFIUM_ERR_INVALID,
          "flashtext rejects trailing garbage");
    jpdfium_flashtext_free(handle);
}

void testIcuContracts() {
    char* out = nullptr;
    CHECK(jpdfium_icu_normalize_nfc("e\xCC\x81", &out) == JPDFIUM_OK && out != nullptr &&
              std::strcmp(out, "\xC3\xA9") == 0,
          "icu NFC composes e + combining acute");
    jpdfium_free_string(out);

    out = nullptr;
    CHECK(jpdfium_icu_bidi_reorder("hello", &out) == JPDFIUM_OK && out != nullptr &&
              std::strcmp(out, "hello") == 0,
          "icu BiDi preserves LTR order");
    jpdfium_free_string(out);

    const char* arabic = "\xD9\x85\xD8\xB1\xD8\xAD\xD8\xA8\xD8\xA7";
    const char* expectedVisual = "\xD8\xA7\xD8\xA8\xD8\xAD\xD8\xB1\xD9\x85";
    out = nullptr;
    CHECK(jpdfium_icu_bidi_reorder(arabic, &out) == JPDFIUM_OK && out != nullptr &&
              std::strcmp(out, expectedVisual) == 0,
          "icu BiDi reverses RTL text to visual order");
    jpdfium_free_string(out);

    const char* rtlParens = "(\xD7\x90\xD7\x91)";
    const char* mirrored = "(\xD7\x91\xD7\x90)";
    out = nullptr;
    CHECK(jpdfium_icu_bidi_reorder(rtlParens, &out) == JPDFIUM_OK && out != nullptr &&
              std::strcmp(out, mirrored) == 0,
          "icu BiDi mirrors parentheses for RTL text");
    jpdfium_free_string(out);

    char* json = nullptr;
    CHECK(jpdfium_icu_break_sentences("hello\x01world. next.", &json) == JPDFIUM_OK,
          "icu sentences control byte");
    checkJson("icu sentences control JSON", json);
    if (json != nullptr) {
        CHECK(std::strstr(json, "\\u0001") != nullptr, "icu sentences escape control byte");
        jpdfium_free_string(json);
    }

    std::string huge(6000, 'a');
    huge[0] = 'A';
    huge += '.';
    json = nullptr;
    CHECK(jpdfium_icu_break_sentences(huge.c_str(), &json) == JPDFIUM_OK,
          "icu sentences long input");
    checkJson("icu sentences long JSON", json);
    if (json != nullptr) {
        CHECK(std::strlen(json) > huge.size(), "icu long sentence not truncated");
        jpdfium_free_string(json);
    }
}

bool readFile(const std::string& path, std::vector<uint8_t>& out) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    out.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
    return true;
}

void testFontClassifyJsonEscaping() {
    std::vector<uint8_t> font;
    if (!readFile(JPDFIUM_TEST_FONT_PATH, font)) {
        CHECK(false, "font fixture readable for classify");
        return;
    }
    const std::string needle = "DejaVu Serif";
    const std::string replacement = "Deja\n\"u\\Seri";
    CHECK(replacement.size() == needle.size(), "font replacement same length");
    size_t replaced = 0;
    // Build the UTF-16BE needle directly from the UTF-8 name.
    std::string needleBytes;
    needleBytes.reserve(needle.size() * 2);
    for (unsigned char c : needle) {
        needleBytes.push_back('\0');
        needleBytes.push_back(static_cast<char>(c));
    }
    std::string replacementBytes;
    replacementBytes.reserve(replacement.size() * 2);
    for (unsigned char c : replacement) {
        replacementBytes.push_back('\0');
        replacementBytes.push_back(static_cast<char>(c));
    }
    for (size_t pos = 0; pos + needleBytes.size() <= font.size();) {
        if (std::memcmp(font.data() + pos, needleBytes.data(), needleBytes.size()) == 0) {
            std::memcpy(font.data() + pos, replacementBytes.data(), replacementBytes.size());
            ++replaced;
            pos += needleBytes.size();
        } else {
            ++pos;
        }
    }
    CHECK(replaced > 0, "font family bytes replaced");

    char* json = nullptr;
    CHECK(
        jpdfium_font_classify(font.data(), static_cast<int64_t>(font.size()), &json) == JPDFIUM_OK,
        "font classify special family");
    checkJson("font classify JSON", json);
    if (json != nullptr) {
        CHECK(std::strstr(json, "\\\"") != nullptr, "font classify escapes quote");
        CHECK(std::strstr(json, "\\\\") != nullptr, "font classify escapes backslash");
        jpdfium_free_string(json);
    }
}

void testTextGetCharsJsonEscaping() {
    const std::string pdf = makeTextPdf("/A#22B#0AC#5CD", "Hello");
    int64_t doc = 0;
    CHECK(jpdfium_doc_open_bytes(reinterpret_cast<const uint8_t*>(pdf.data()),
                                 static_cast<int64_t>(pdf.size()), &doc) == JPDFIUM_OK,
          "open crafted font-name PDF");
    if (doc == 0) return;
    int64_t page = 0;
    if (jpdfium_page_open(doc, 0, &page) != JPDFIUM_OK) {
        CHECK(false, "open crafted page");
        jpdfium_doc_close(doc);
        return;
    }
    char* json = nullptr;
    CHECK(jpdfium_text_get_chars(page, &json) == JPDFIUM_OK, "text_get_chars special font");
    checkJson("text_get_chars JSON", json);
    if (json != nullptr) {
        CHECK(std::strstr(json, "A\\\"B\\nC\\\\D") != nullptr,
              "text_get_chars escapes control characters in font name");
        jpdfium_free_string(json);
    }
    json = nullptr;
    CHECK(jpdfium_text_get_char_positions(page, &json) == JPDFIUM_OK,
          "text_get_char_positions valid");
    checkJson("text_get_char_positions JSON", json);
    jpdfium_free_string(json);
    jpdfium_page_close(page);
    jpdfium_doc_close(doc);
}

void testValidationGuards() {
    const std::string pdf = makeTextPdf("/Helvetica", "Hello");
    int64_t doc = 0;
    CHECK(jpdfium_doc_open_bytes(reinterpret_cast<const uint8_t*>(pdf.data()),
                                 static_cast<int64_t>(pdf.size()), &doc) == JPDFIUM_OK,
          "open validation PDF");
    if (doc == 0) return;
    int64_t page = 0;
    if (jpdfium_page_open(doc, 0, &page) != JPDFIUM_OK) {
        CHECK(false, "open validation page");
        jpdfium_doc_close(doc);
        return;
    }

    int32_t count = -1;
    CHECK(jpdfium_font_fix_tounicode(0x3039, 0, &count) == JPDFIUM_ERR_INVALID,
          "font_fix_tounicode rejects fake doc");
    CHECK(jpdfium_font_repair_widths(0x3039, 0, &count) == JPDFIUM_ERR_INVALID,
          "font_repair_widths rejects fake doc");
    char* json = nullptr;
    CHECK(jpdfium_font_normalize_page(0x3039, 0, &json) == JPDFIUM_ERR_INVALID,
          "font_normalize_page rejects fake doc");
    const char* words[1] = {"Hello"};
    CHECK(jpdfium_redact_glyph_aware(0x3039, words, 1, 0xFF000000, 0.0f, 0, &count, &json) ==
              JPDFIUM_ERR_INVALID,
          "redact_glyph_aware rejects fake page");
    CHECK(jpdfium_redact_glyph_aware(page, words, 1, 0xFF000000, NAN, 0, &count, &json) ==
              JPDFIUM_ERR_INVALID,
          "redact_glyph_aware rejects NaN padding");
    CHECK(jpdfium_redact_words_ex(page, words, 1, 0xFF000000, NAN, 0, 0, 1, 0, &count) ==
              JPDFIUM_ERR_INVALID,
          "redact_words_ex rejects NaN padding");
    CHECK(jpdfium_redact_words_ex(page, words, 1, 0xFF000000, -1.0f, 0, 0, 1, 0, &count) ==
              JPDFIUM_ERR_INVALID,
          "redact_words_ex rejects negative padding");
    CHECK(jpdfium_redact_mark_words(page, words, 1, INFINITY, 0, 0, 0, 0xFF000000, &count) ==
              JPDFIUM_ERR_INVALID,
          "redact_mark_words rejects infinite padding");
    CHECK(jpdfium_redact_region(page, std::numeric_limits<float>::max(), 0.0f,
                                std::numeric_limits<float>::max(), 10.0f, 0xFF000000,
                                1) == JPDFIUM_ERR_INVALID,
          "redact_region rejects overflowing rect");
    CHECK(jpdfium_crop_remove_content_ex(page, std::numeric_limits<float>::max(), 0.0f,
                                         std::numeric_limits<float>::max(), 10.0f,
                                         0.0f) == JPDFIUM_ERR_INVALID,
          "crop rejects overflowing rect");
    CHECK(jpdfium_crop_remove_content_ex(page, 0.0f, 0.0f, std::numeric_limits<float>::max() / 2.0f,
                                         10.0f,
                                         std::numeric_limits<float>::max()) == JPDFIUM_ERR_INVALID,
          "crop rejects overflowing margin");

    int64_t raw = jpdfium_doc_raw_handle(doc);
    const float badPageDims[] = {NAN, INFINITY, 0.0f, -1.0f};
    for (float d : badPageDims) {
        uint8_t* out = nullptr;
        int64_t outLen = 0;
        CHECK(jpdfium_import_n_pages_to_one(reinterpret_cast<void*>(raw), d, 792.0f, 2, 2, &out,
                                            &outLen) == JPDFIUM_ERR_INVALID,
              "n-up rejects invalid width");
        CHECK(jpdfium_import_n_pages_to_one(reinterpret_cast<void*>(raw), 612.0f, d, 2, 2, &out,
                                            &outLen) == JPDFIUM_ERR_INVALID,
              "n-up rejects invalid height");
        CHECK(out == nullptr && outLen == 0, "rejected n-up leaves outputs clear");
    }
    uint8_t* out = nullptr;
    int64_t outLen = 0;
    CHECK(jpdfium_import_n_pages_to_one(reinterpret_cast<void*>(raw), 612.0f, 792.0f, 2, 2, &out,
                                        &outLen) == JPDFIUM_OK &&
              out != nullptr && outLen > 8 && std::memcmp(out, "%PDF", 4) == 0,
          "n-up accepts valid dimensions");
    jpdfium_free_buffer(out);

    jpdfium_page_close(page);
    jpdfium_doc_close(doc);
}

void testIccReplacementProfiles() {
    const int componentCounts[] = {1, 3, 4};
    for (int components : componentCounts) {
        uint8_t* profile = nullptr;
        int64_t profileLen = 0;
        const int32_t generateRc =
            jpdfium_generate_replacement_icc(components, &profile, &profileLen);
        if (components == 1 && generateRc == JPDFIUM_ERR_NATIVE && profile == nullptr &&
            profileLen == 0) {
            // Built without lcms2: the opt-in implementation is unavailable.
            return;
        }
        CHECK(generateRc == JPDFIUM_OK && profile != nullptr && profileLen > 0,
              "generate replacement ICC profile");
        if (profile != nullptr) {
            char* json = nullptr;
            const int32_t rc = jpdfium_validate_icc_profile(profile, profileLen, components, &json);
            CHECK(rc == 0, "generated ICC profile validates with expected component count");
            checkJson("generated ICC profile JSON", json);
            if (json != nullptr) {
                char expected[48];
                std::snprintf(expected, sizeof(expected), "\"components\":%d", components);
                CHECK(std::strstr(json, expected) != nullptr,
                      "generated ICC profile has requested components");
                jpdfium_free_string(json);
            }
            jpdfium_free_buffer(profile);
        }
    }
    uint8_t* profile = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    int64_t profileLen = 99;
    CHECK(jpdfium_generate_replacement_icc(2, &profile, &profileLen) != JPDFIUM_OK &&
              profile == nullptr && profileLen == 0,
          "invalid ICC component count clears outputs");
}

void testOutputClearing() {
    int64_t handle = 0x1234;
    CHECK(jpdfium_doc_open(nullptr, &handle) != JPDFIUM_OK && handle == 0,
          "doc_open clears handle on invalid path");
    handle = 0x1234;
    CHECK(jpdfium_doc_open_bytes(nullptr, 0, &handle) != JPDFIUM_OK && handle == 0,
          "doc_open_bytes clears handle");
    handle = 0x1234;
    CHECK(jpdfium_page_open(0x3039, 0, &handle) != JPDFIUM_OK && handle == 0,
          "page_open clears handle");

    int32_t count = 99;
    CHECK(jpdfium_doc_page_count(0x3039, &count) != JPDFIUM_OK && count == 0,
          "page_count clears count");
    count = 99;
    CHECK(jpdfium_signature_count(0x3039, &count) != JPDFIUM_OK && count == 0,
          "signature_count clears count");
    count = 99;
    CHECK(jpdfium_signature_revision_count(0x3039, &count) != JPDFIUM_OK && count == 0,
          "signature_revision_count clears count");

    char* json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_text_get_chars(0x3039, &json) != JPDFIUM_OK && json == nullptr,
          "text_get_chars clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_text_get_char_positions(0x3039, &json) != JPDFIUM_OK && json == nullptr,
          "text_get_char_positions clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_text_find(0x3039, "x", &json) != JPDFIUM_OK && json == nullptr,
          "text_find clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_doc_sanitize_report(0x3039, &json) != JPDFIUM_OK && json == nullptr,
          "sanitize_report clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_signature_info(0x3039, 0, &json) != JPDFIUM_OK && json == nullptr,
          "signature_info clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_pcre2_match_all(0x3039, "x", &json) != JPDFIUM_OK && json == nullptr,
          "pcre2_match_all clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_flashtext_find(0x3039, "x", &json) != JPDFIUM_OK && json == nullptr,
          "flashtext_find clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_font_classify(nullptr, 0, &json) != JPDFIUM_OK && json == nullptr,
          "font_classify clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_font_normalize_page(0x3039, 0, &json) != JPDFIUM_OK && json == nullptr,
          "font_normalize_page clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_text_shape(nullptr, 0, nullptr, 12.0f, &json) != JPDFIUM_OK && json == nullptr,
          "text_shape clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_icu_normalize_nfc(nullptr, &json) != JPDFIUM_OK && json == nullptr,
          "icu normalize clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_icu_break_sentences(nullptr, &json) != JPDFIUM_OK && json == nullptr,
          "icu sentences clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_icu_bidi_reorder(nullptr, &json) != JPDFIUM_OK && json == nullptr,
          "icu bidi clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_repair_inspect(nullptr, 0, &json) != JPDFIUM_OK && json == nullptr,
          "repair_inspect clears json");
    const char* const kPending = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    json = const_cast<char*>(kPending);
    const int32_t iccRc = jpdfium_validate_icc_profile(nullptr, 0, 3, &json);
    const bool iccHandled =
        json != kPending &&
        (json == nullptr || std::strstr(json, "\"status\":\"unavailable\"") != nullptr);
    if (json != nullptr && json != kPending) jpdfium_free_string(json);
    CHECK(iccRc != JPDFIUM_OK && iccHandled, "validate ICC clears or reports unavailable");
    json = const_cast<char*>(kPending);
    const int32_t jpxRc = jpdfium_validate_jpx_stream(nullptr, 0, &json);
    const bool jpxHandled =
        json != kPending &&
        (json == nullptr || std::strstr(json, "\"status\":\"unavailable\"") != nullptr);
    if (json != nullptr && json != kPending) jpdfium_free_string(json);
    CHECK(jpxRc != JPDFIUM_OK && jpxHandled, "validate JPX clears or reports unavailable");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_qpdf_inspect(nullptr, 0, nullptr, &json) != JPDFIUM_OK && json == nullptr,
          "qpdf inspect clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_qpdf_inspect_fonts(nullptr, 0, &json) != JPDFIUM_OK && json == nullptr,
          "qpdf inspect_fonts clears json");
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_annot_get_redacts_json(0x3039, &json) != JPDFIUM_OK && json == nullptr,
          "annot_get_redacts_json clears json");

    uint8_t* bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    int64_t len = 99;
    CHECK(jpdfium_text_get_chars_packed(0x3039, &bytes, &len) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "text_get_chars_packed clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_signature_digest(0x3039, 0, 0, &bytes, &len) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "signature_digest clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_font_get_data(0x3039, 0, &bytes, &len) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "font_get_data clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_font_subset(nullptr, 0, nullptr, 0, 0, &bytes, &len) != JPDFIUM_OK &&
              bytes == nullptr && len == 0,
          "font_subset clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_brotli_decode(nullptr, 10, &bytes, &len) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "brotli_decode clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_brotli_to_flate(nullptr, 10, &bytes, &len) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "brotli_to_flate clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_repair_pdf(nullptr, 0, &bytes, &len, 0) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "repair_pdf clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    count = 99;
    CHECK(jpdfium_pdfio_try_repair(nullptr, 0, &bytes, &len, &count) != JPDFIUM_OK &&
              bytes == nullptr && len == 0 && count == 0,
          "pdfio_try_repair clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_generate_replacement_icc(2, &bytes, &len) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "generate replacement ICC clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    int32_t width = 99, height = 99, components = 99;
    CHECK(
        jpdfium_jpx_to_raw(nullptr, 0, &bytes, &len, &width, &height, &components) != JPDFIUM_OK &&
            bytes == nullptr && len == 0 && width == 0 && height == 0 && components == 0,
        "jpx_to_raw clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_optimize_ex(nullptr, 0, &bytes, &len, 0, 0, 0, 0, 0, 0) != JPDFIUM_OK &&
              bytes == nullptr && len == 0,
          "qpdf optimize clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_merge(nullptr, nullptr, 0, &bytes, &len) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "qpdf merge clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_extract_pages(nullptr, 0, nullptr, 0, &bytes, &len) != JPDFIUM_OK &&
              bytes == nullptr && len == 0,
          "qpdf extract clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_encrypt(nullptr, 0, nullptr, nullptr, 0, 256, &bytes, &len) != JPDFIUM_OK &&
              bytes == nullptr && len == 0,
          "qpdf encrypt clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_decrypt(nullptr, 0, nullptr, &bytes, &len) != JPDFIUM_OK &&
              bytes == nullptr && len == 0,
          "qpdf decrypt clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_force_version(nullptr, 0, "1.4", &bytes, &len) != JPDFIUM_OK &&
              bytes == nullptr && len == 0,
          "qpdf force_version clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_set_docinfo(nullptr, 0, nullptr, nullptr, 0, nullptr, &bytes, &len) !=
                  JPDFIUM_OK &&
              bytes == nullptr && len == 0,
          "qpdf set_docinfo clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(jpdfium_qpdf_sanitize(nullptr, 0, &bytes, &len, 0) != JPDFIUM_OK && bytes == nullptr &&
              len == 0,
          "qpdf sanitize clears outputs");
    bytes = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    len = 99;
    CHECK(
        jpdfium_doc_save_bytes(0x3039, &bytes, &len) != JPDFIUM_OK && bytes == nullptr && len == 0,
        "doc_save_bytes clears outputs");
    handle = 0x1234;
    CHECK(jpdfium_image_to_pdf(nullptr, 0, 0, 0, 0, 0, 0, &handle) != JPDFIUM_OK && handle == 0,
          "image_to_pdf clears handle");

    int64_t pcre = 0x1234;
    CHECK(jpdfium_pcre2_compile(nullptr, 0, &pcre) != JPDFIUM_OK && pcre == 0,
          "pcre2_compile clears handle");
    void* glyphs = reinterpret_cast<void*>(static_cast<uintptr_t>(0x1234));
    count = 99;
    CHECK(jpdfium_text_shape_packed(nullptr, 0, nullptr, 12.0f, &glyphs, &count) != JPDFIUM_OK &&
              glyphs == nullptr && count == 0,
          "text_shape_packed clears outputs");

    uint8_t* rgba = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    int32_t rw = 99, rh = 99;
    CHECK(jpdfium_render_page_flags(0x3039, 72, 0, &rgba, &rw, &rh) != JPDFIUM_OK &&
              rgba == nullptr && rw == 0 && rh == 0,
          "render_page_flags clears outputs");
    rgba = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    rw = rh = 99;
    CHECK(jpdfium_render_page(0x3039, 72, &rgba, &rw, &rh) != JPDFIUM_OK && rgba == nullptr &&
              rw == 0 && rh == 0,
          "render_page clears outputs");

    const char* words[1] = {"x"};
    count = 99;
    CHECK(jpdfium_redact_words_ex(0x3039, words, 1, 0xFF000000, 0.0f, 0, 0, 1, 0, &count) !=
                  JPDFIUM_OK &&
              count == 0,
          "redact_words_ex clears count");
    count = 99;
    CHECK(jpdfium_redact_mark_words(0x3039, words, 1, 0.0f, 0, 0, 0, 0xFF000000, &count) !=
                  JPDFIUM_OK &&
              count == 0,
          "redact_mark_words clears count");
    count = 99;
    CHECK(jpdfium_redact_commit(0x3039, 0xFF000000, 1, &count) != JPDFIUM_OK && count == 0,
          "redact_commit clears count");
    count = 99;
    CHECK(jpdfium_annot_count_redacts(0x3039, &count) != JPDFIUM_OK && count == 0,
          "annot_count_redacts clears count");
    count = 99;
    CHECK(jpdfium_annot_create_redact(0x3039, 0, 0, 10, 10, 0xFF000000, &count) != JPDFIUM_OK &&
              count == 0,
          "annot_create_redact clears index");
    count = 99;
    json = reinterpret_cast<char*>(static_cast<uintptr_t>(0x1234));
    CHECK(jpdfium_redact_glyph_aware(0x3039, words, 1, 0xFF000000, 0.0f, 0, &count, &json) !=
                  JPDFIUM_OK &&
              count == 0 && json == nullptr,
          "redact_glyph_aware clears outputs");
}

void testRebuildCleanAndImageValidation() {
    const std::string pdf = makeTextPdf("/Helvetica", "Hello");
    int64_t doc = 0;
    CHECK(jpdfium_doc_open_bytes(reinterpret_cast<const uint8_t*>(pdf.data()),
                                 static_cast<int64_t>(pdf.size()), &doc) == JPDFIUM_OK,
          "open rebuild_clean PDF");
    if (doc != 0) {
        int64_t page = 0;
        CHECK(jpdfium_page_open(doc, 0, &page) == JPDFIUM_OK, "open page before rebuild");
        CHECK(jpdfium_doc_rebuild_clean(doc) == JPDFIUM_OK, "doc_rebuild_clean succeeds");
        float width = 0.0f;
        if (page != 0) {
            CHECK(jpdfium_page_width(page, &width) == JPDFIUM_ERR_INVALID,
                  "old page handle rejected after rebuild_clean");
            jpdfium_page_close(page);
        }
        int32_t pages = 0;
        CHECK(jpdfium_doc_page_count(doc, &pages) == JPDFIUM_OK && pages == 1,
              "rebuild_clean preserves page count");
        int64_t fresh = 0;
        CHECK(jpdfium_page_open(doc, 0, &fresh) == JPDFIUM_OK, "reopen page after rebuild");
        if (fresh != 0) {
            char* json = nullptr;
            CHECK(jpdfium_text_get_chars(fresh, &json) == JPDFIUM_OK && json != nullptr,
                  "text extraction after rebuild_clean");
            checkJson("rebuild_clean text JSON", json);
            if (json != nullptr) {
                CHECK(std::strstr(json, "\"u\":72") != nullptr, "rebuild_clean preserves text");
                jpdfium_free_string(json);
            }
            jpdfium_page_close(fresh);
        }
        uint8_t* bytes = nullptr;
        int64_t len = 0;
        CHECK(jpdfium_doc_save_bytes(doc, &bytes, &len) == JPDFIUM_OK && bytes != nullptr &&
                  len > 8 && std::memcmp(bytes, "%PDF", 4) == 0,
              "rebuild_clean output saves as PDF");
        jpdfium_free_buffer(bytes);
        jpdfium_doc_close(doc);
    }

    const uint8_t frame[12] = {1, 0, 0, 0, 1, 0, 0, 0, 10, 20, 30, 255};
    int64_t imageDoc = 0;
    CHECK(jpdfium_image_to_pdf(frame, 12, 612, 792, 0, 99, 3, &imageDoc) == JPDFIUM_ERR_INVALID &&
              imageDoc == 0,
          "image_to_pdf rejects unknown position");
    CHECK(jpdfium_image_to_pdf(frame, 12, 612, 792, 0, 4, 99, &imageDoc) == JPDFIUM_ERR_INVALID &&
              imageDoc == 0,
          "image_to_pdf rejects unknown format");
    CHECK(jpdfium_image_to_pdf(frame, 12, 612, 792, 0, 4, 3, &imageDoc) == JPDFIUM_OK,
          "image_to_pdf accepts valid placement");
    if (imageDoc != 0) {
        int32_t before = 0;
        CHECK(jpdfium_doc_page_count(imageDoc, &before) == JPDFIUM_OK && before == 1,
              "image document starts with one page");
        CHECK(jpdfium_doc_add_image_page(imageDoc, frame, 12, 612, 792, 0, 99, 3, -1) ==
                  JPDFIUM_ERR_INVALID,
              "add_image_page rejects unknown position");
        int32_t after = 0;
        CHECK(jpdfium_doc_page_count(imageDoc, &after) == JPDFIUM_OK && after == before,
              "rejected add_image_page leaves page count unchanged");
        jpdfium_doc_close(imageDoc);
    }

    uint8_t* out = nullptr;
    int64_t outLen = 0;
    CHECK(jpdfium_qpdf_encrypt(reinterpret_cast<const uint8_t*>(pdf.data()),
                               static_cast<int64_t>(pdf.size()), "u", "o", 0, 512, &out,
                               &outLen) != JPDFIUM_OK &&
              out == nullptr && outLen == 0,
          "qpdf encrypt rejects unsupported key length");
}

void testXmpSnapshotInvalidation() {
    const std::string pdf = makeTextPdf("/Helvetica", "Hello world");
    int64_t doc = 0;
    CHECK(jpdfium_doc_open_bytes(reinterpret_cast<const uint8_t*>(pdf.data()),
                                 static_cast<int64_t>(pdf.size()), &doc) == JPDFIUM_OK,
          "open XMP invalidation PDF");
    if (doc == 0) return;
    int64_t page = 0;
    if (jpdfium_page_open(doc, 0, &page) != JPDFIUM_OK) {
        CHECK(false, "open XMP invalidation page");
        jpdfium_doc_close(doc);
        return;
    }

    char* snapshot = nullptr;
    int64_t revision = 0;
    const int32_t snapshotRc = jpdfium_xmp_redact_snapshot(doc, &snapshot, &revision);
    CHECK(snapshotRc == JPDFIUM_OK && snapshot != nullptr, "xmp snapshot succeeds");
    if (snapshotRc == JPDFIUM_OK && snapshot != nullptr) {
        const char* words[1] = {"Hello"};
        int32_t matches = 0;
        const int32_t redactRc =
            jpdfium_redact_words_ex(page, words, 1, 0xFF000000, 0.0f, 0, 0, 1, 0, &matches);
        CHECK(redactRc == JPDFIUM_OK && matches >= 1, "redact words before stale XMP commit");

        int32_t fields = 0;
        const int32_t commitRc = jpdfium_xmp_redact_commit(doc, snapshot, revision, &fields);
        CHECK(commitRc == JPDFIUM_ERR_CONTENT_MUTATED,
              "stale XMP snapshot commit rejected after redaction");

        char* found = nullptr;
        CHECK(jpdfium_text_find(page, "Hello", &found) == JPDFIUM_OK && found != nullptr &&
                  std::strcmp(found, "[]") == 0,
              "rejected stale XMP commit did not resurrect redacted text");
        if (found != nullptr) jpdfium_free_string(found);
        jpdfium_free_string(snapshot);
    }
    jpdfium_page_close(page);
    jpdfium_doc_close(doc);
}

void testQpdfAliasProtection() {
    const std::string path =
        (std::filesystem::temp_directory_path() /
         ("jpdfium-contract-" +
          std::to_string(std::chrono::steady_clock::now().time_since_epoch().count()) + ".pdf"))
            .string();
    {
        const std::string pdf = makeTextPdf("/Helvetica", std::string(20000, 'A'));
        std::ofstream out(path, std::ios::binary | std::ios::trunc);
        out.write(pdf.data(), static_cast<std::streamsize>(pdf.size()));
    }
    std::vector<uint8_t> original;
    CHECK(readFile(path, original) && !original.empty(), "qpdf alias fixture written");
    auto aliasUnchanged = [&](const char* operation) {
        std::vector<uint8_t> after;
        const bool intact = readFile(path, after) && after == original;
        CHECK(intact, operation);
        if (!intact) {
            // Restore the fixture so later checks remain meaningful.
            std::ofstream restore(path, std::ios::binary | std::ios::trunc);
            restore.write(reinterpret_cast<const char*>(original.data()),
                          static_cast<std::streamsize>(original.size()));
        }
    };

    CHECK(jpdfium_qpdf_optimize_ex_file(path.c_str(), path.c_str(), 0, -1, -1, -1, -1, -1) !=
              JPDFIUM_OK,
          "qpdf optimize_file rejects in-place alias");
    aliasUnchanged("qpdf optimize_file left alias input intact");

    CHECK(jpdfium_qpdf_sanitize_file(path.c_str(), path.c_str(), 0) != JPDFIUM_OK,
          "qpdf sanitize_file rejects in-place alias");
    aliasUnchanged("qpdf sanitize_file left alias input intact");

    CHECK(jpdfium_qpdf_force_version_file(path.c_str(), path.c_str(), "1.4") != JPDFIUM_OK,
          "qpdf force_version_file rejects in-place alias");
    aliasUnchanged("qpdf force_version_file left alias input intact");

    const char* keys[1] = {"Author"};
    const char* values[1] = {"Test"};
    CHECK(jpdfium_qpdf_set_docinfo_file(path.c_str(), path.c_str(), keys, values, 1, nullptr) !=
              JPDFIUM_OK,
          "qpdf set_docinfo_file rejects in-place alias");
    aliasUnchanged("qpdf set_docinfo_file left alias input intact");

    CHECK(jpdfium_qpdf_encrypt_file(path.c_str(), path.c_str(), "u", "o", 0, 256) != JPDFIUM_OK,
          "qpdf encrypt_file rejects in-place alias");
    aliasUnchanged("qpdf encrypt_file left alias input intact");

    const int32_t indices[1] = {0};
    CHECK(jpdfium_qpdf_extract_pages_file(path.c_str(), indices, 1, path.c_str()) != JPDFIUM_OK,
          "qpdf extract_pages_file rejects in-place alias");
    aliasUnchanged("qpdf extract_pages_file left alias input intact");

    const char* inputs[1] = {path.c_str()};
    CHECK(jpdfium_qpdf_merge_files(inputs, 1, path.c_str()) != JPDFIUM_OK,
          "qpdf merge_files rejects in-place alias");
    aliasUnchanged("qpdf merge_files left alias input intact");

    std::vector<uint8_t> font;
    if (readFile(JPDFIUM_TEST_FONT_PATH, font)) {
        const char* names[1] = {"DejaVu Serif"};
        const uint8_t* fonts[1] = {font.data()};
        const int64_t fontLens[1] = {static_cast<int64_t>(font.size())};
        CHECK(jpdfium_qpdf_embed_fonts_file(path.c_str(), path.c_str(), 1, names, fonts, fontLens,
                                            0) != JPDFIUM_OK,
              "qpdf embed_fonts_file rejects in-place alias");
        aliasUnchanged("qpdf embed_fonts_file left alias input intact");
    }

    std::error_code ec;
    std::filesystem::remove(path, ec);
}

}  // namespace

int main() {
    if (jpdfium_init() != JPDFIUM_OK) {
        std::fprintf(stderr, "native_contract_test: init failed\n");
        return 1;
    }
    testPcre2JsonEscaping();
    testFlashtextJsonEscaping();
    testFlashtextJsonParser();
    testIcuContracts();
    testFontClassifyJsonEscaping();
    testTextGetCharsJsonEscaping();
    testValidationGuards();
    testIccReplacementProfiles();
    testOutputClearing();
    testRebuildCleanAndImageValidation();
    testXmpSnapshotInvalidation();
    testQpdfAliasProtection();
    jpdfium_destroy();
    if (g_failures != 0) {
        std::fprintf(stderr, "native_contract_test: %d failure(s) in %lld checks\n", g_failures,
                     g_checks);
        return 1;
    }
    std::printf("native_contract_test: PASS (%lld checks)\n", g_checks);
    return 0;
}
