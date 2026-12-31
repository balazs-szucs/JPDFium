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
    testIcuContracts();
    testFontClassifyJsonEscaping();
    testTextGetCharsJsonEscaping();
    testValidationGuards();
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
