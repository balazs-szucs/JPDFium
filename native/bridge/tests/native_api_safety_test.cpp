// native_api_safety_test - invalid/edge-input sweep over the exported C ABI.

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <limits>
#include <string>
#include <vector>

#include "jpdfium.h"

#if defined(JPDFIUM_STUB_BUILD)
static constexpr bool kRealBridge = false;
#else
static constexpr bool kRealBridge = true;
#endif

namespace {

int g_failures = 0;
long long g_checks = 0;

#define CHECK(cond, what)                                                                 \
    do {                                                                                  \
        ++g_checks;                                                                       \
        if (!(cond)) {                                                                    \
            std::fprintf(stderr, "native_api_safety_test: FAIL %s (line %d): %s\n", what, \
                         __LINE__, #cond);                                                \
            ++g_failures;                                                                 \
        }                                                                                 \
    } while (0)

void expectInvalid(int32_t rc, const char* what) {
    ++g_checks;
    if (rc == JPDFIUM_OK) {
        std::fprintf(stderr, "native_api_safety_test: FAIL %s: accepted invalid input\n", what);
        ++g_failures;
    }
}

#define EXPECT_INVALID_IF_REAL(expr, what)              \
    do {                                                \
        if (kRealBridge) expectInvalid((expr), (what)); \
    } while (0)

void freeStringIfReal(char*& s) {
    if (s) {
        jpdfium_free_string(s);
        s = nullptr;
    }
}

void checkAbiSurface() {
    CHECK(jpdfium_abi_version() == JPDFIUM_ABI_VERSION, "ABI version matches header");
    CHECK(jpdfium_abi_query(JPDFIUM_ABI_QUERY_PTR_SIZE) == static_cast<int64_t>(sizeof(void*)),
          "ABI pointer-size probe");
    CHECK(jpdfium_abi_query(99999) == -1, "unknown ABI query rejected");
    CHECK(jpdfium_active_renderer() == JPDFIUM_RENDERER_AGG ||
              jpdfium_active_renderer() == JPDFIUM_RENDERER_SKIA,
          "active renderer is valid");
}

void checkNullOutParams() {
    int64_t handle = 0;
    int32_t count = 0;
    float width = 0;
    float height = 0;
    uint8_t* data = nullptr;
    int64_t len = 0;
    char* json = nullptr;

    EXPECT_INVALID_IF_REAL(jpdfium_doc_create(nullptr), "doc_create null out");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_open_bytes(nullptr, 0, &handle), "open_bytes null data");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_open_bytes(nullptr, 10, &handle),
                           "open_bytes null data len");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_open_bytes(nullptr, 0, nullptr),
                           "open_bytes null out is always invalid");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_page_count(0x3039, nullptr), "page_count null out");
    EXPECT_INVALID_IF_REAL(jpdfium_page_open(0x3039, 0, nullptr), "page_open null out");
    EXPECT_INVALID_IF_REAL(jpdfium_page_width(0x3039, nullptr), "page_width null out");
    EXPECT_INVALID_IF_REAL(jpdfium_page_height(0x3039, nullptr), "page_height null out");
    EXPECT_INVALID_IF_REAL(jpdfium_page_info(0x3039, nullptr, &height), "page_info null width");
    EXPECT_INVALID_IF_REAL(jpdfium_page_info(0x3039, &width, nullptr), "page_info null height");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_save_bytes(0x3039, nullptr, &len), "save_bytes null data");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_save_bytes(0x3039, &data, nullptr), "save_bytes null len");
    EXPECT_INVALID_IF_REAL(jpdfium_text_get_chars(0x3039, nullptr), "text_get_chars null json");
#if !defined(JPDFIUM_STUB_BUILD)
    EXPECT_INVALID_IF_REAL(jpdfium_text_get_chars_packed(0x3039, nullptr, &len),
                           "text_get_chars_packed null data");
    EXPECT_INVALID_IF_REAL(jpdfium_text_get_chars_packed(0x3039, &data, nullptr),
                           "text_get_chars_packed null len");
#endif
    EXPECT_INVALID_IF_REAL(jpdfium_text_find(0x3039, nullptr, &json), "text_find null query");
    EXPECT_INVALID_IF_REAL(jpdfium_text_find(0x3039, "x", nullptr), "text_find null out");
    EXPECT_INVALID_IF_REAL(jpdfium_annot_create_redact(0x3039, 0, 0, 10, 10, 0xFF, nullptr),
                           "annot_create_redact null out");
    EXPECT_INVALID_IF_REAL(jpdfium_annot_count_redacts(0x3039, nullptr), "annot_count null out");
    EXPECT_INVALID_IF_REAL(jpdfium_redact_commit(0x3039, 0xFF000000, 1, nullptr),
                           "redact_commit null out");
    EXPECT_INVALID_IF_REAL(jpdfium_strip_fonts(0x3039, nullptr), "strip_fonts null out");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_sanitize_report(0x3039, nullptr),
                           "sanitize_report null out");
    EXPECT_INVALID_IF_REAL(jpdfium_doc_sanitize_report(0x3039, &json), "sanitize_report bad doc");
    freeStringIfReal(json);
    EXPECT_INVALID_IF_REAL(jpdfium_pcre2_compile("a", 0, nullptr), "pcre2 compile null out");
    EXPECT_INVALID_IF_REAL(jpdfium_flashtext_create(nullptr), "flashtext create null out");
    (void)count;
}

void checkFakeHandles() {
    const int64_t bad[] = {
        0, 1, -1, 0x3039, std::numeric_limits<int64_t>::min(), std::numeric_limits<int64_t>::max()};
    for (int64_t h : bad) {
        int32_t count = 0;
        float width = 0, height = 0;
        uint8_t* data = nullptr;
        int64_t len = 0;
        char* json = nullptr;
        EXPECT_INVALID_IF_REAL(jpdfium_doc_page_count(h, &count), "fake doc page_count");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_save(h, "/tmp/should-not-exist.pdf"), "fake doc save");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_save_bytes(h, &data, &len), "fake doc save_bytes");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_set_sanitize_on_save(h, 1), "fake doc sanitize flag");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_rotate_pages(h, 1, 0), "fake doc rotate");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_verify_roundtrip(h), "fake doc verify");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_flatten_annotations(h), "fake doc flatten annotations");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_flatten_to_images(h, 72), "fake doc flatten images");
        EXPECT_INVALID_IF_REAL(jpdfium_metadata_strip_all(h), "fake doc metadata strip");
        EXPECT_INVALID_IF_REAL(jpdfium_signature_count(h, &count), "fake doc signature count");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_sanitize_report(h, &json), "fake doc sanitize report");
        freeStringIfReal(json);
        EXPECT_INVALID_IF_REAL(jpdfium_page_width(h, &width), "fake page width");
        EXPECT_INVALID_IF_REAL(jpdfium_page_height(h, &height), "fake page height");
        EXPECT_INVALID_IF_REAL(jpdfium_page_info(h, &width, &height), "fake page info");
        EXPECT_INVALID_IF_REAL(jpdfium_page_flatten(h), "fake page flatten");
        EXPECT_INVALID_IF_REAL(jpdfium_page_flatten_display(h), "fake page flatten display");
        EXPECT_INVALID_IF_REAL(jpdfium_render_page(h, 72, &data, nullptr, nullptr),
                               "fake page render");
        EXPECT_INVALID_IF_REAL(jpdfium_render_page_flags(h, 72, 0, &data, &count, &count),
                               "fake page render flags");
        EXPECT_INVALID_IF_REAL(jpdfium_page_open(h, 0, &len), "fake page open");
        // Free paths must be silent no-ops on fabricated handles.
        jpdfium_doc_close(h);
        jpdfium_page_close(h);
        jpdfium_pcre2_free(h);
        jpdfium_flashtext_free(h);
    }
}

void checkImageApiInvalidInputs() {
    int64_t doc = 0;
    int32_t rc = jpdfium_doc_create(&doc);
    if (rc == JPDFIUM_OK) {
        rc = jpdfium_doc_page_count(doc, nullptr);
        EXPECT_INVALID_IF_REAL(rc, "valid doc page_count null out");
        jpdfium_doc_close(doc);
        doc = 0;
    }

    int64_t out = 0;
    const uint8_t tiny_frame[8] = {1, 0, 0, 0, 1, 0, 0, 0};
    const uint8_t huge_frame[8] = {0xFF, 0xFF, 0xFF, 0x7F, 0xFF, 0xFF, 0xFF, 0x7F};
    const uint8_t zero_frame[8] = {0, 0, 0, 0, 0, 0, 0, 0};
    const uint8_t negative_frame[8] = {0xFF, 0xFF, 0xFF, 0xFF, 1, 0, 0, 0};
    const uint8_t valid_frame[12] = {1, 0, 0, 0, 1, 0, 0, 0, 10, 20, 30, 255};

    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(nullptr, 12, 612, 792, 0, 4, 3, &out),
                           "image_to_pdf null data");
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(valid_frame, 0, 612, 792, 0, 4, 3, &out),
                           "image_to_pdf zero length");
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(valid_frame, 12, 612, 792, 0, 4, 3, nullptr),
                           "image_to_pdf null out");
    // NaN / infinity / negative / zero page dimensions and bad margins.
    // Margin zero is valid (the default full-bleed placement); negative and
    // non-finite margins are rejected.
    const float badDims[] = {NAN, INFINITY, -INFINITY, 0.0f, -1.0f};
    const float badMargins[] = {NAN, INFINITY, -INFINITY, -1.0f};
    for (float d : badDims) {
        EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(valid_frame, 12, d, 792, 0, 4, 3, &out),
                               "image_to_pdf bad width");
        EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(valid_frame, 12, 612, d, 0, 4, 3, &out),
                               "image_to_pdf bad height");
        if (out != 0) {
            jpdfium_doc_close(out);
            out = 0;
        }
    }
    for (float d : badMargins) {
        EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(valid_frame, 12, 612, 792, d, 4, 3, &out),
                               "image_to_pdf bad margin");
        if (out != 0) {
            jpdfium_doc_close(out);
            out = 0;
        }
    }
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(zero_frame, 8, 612, 792, 0, 4, 3, &out),
                           "image_to_pdf zero dimensions");
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(negative_frame, 8, 612, 792, 0, 4, 3, &out),
                           "image_to_pdf negative dimensions");
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(huge_frame, 8, 612, 792, 0, 4, 3, &out),
                           "image_to_pdf overflowing dimensions");
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(tiny_frame, 8, 612, 792, 0, 4, 3, &out),
                           "image_to_pdf header-only frame");
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(valid_frame, 11, 612, 792, 0, 4, 3, &out),
                           "image_to_pdf short frame payload");

    // A valid 1x1 raw frame should create a usable one-page document.
    rc = jpdfium_image_to_pdf(valid_frame, 12, 612, 792, 0, 4, 3, &out);
    CHECK(rc == JPDFIUM_OK && out != 0, "valid 1x1 raw frame embeds");
    if (rc == JPDFIUM_OK && out != 0) {
        int32_t pages = 0;
        CHECK(jpdfium_doc_page_count(out, &pages) == JPDFIUM_OK && pages == 1,
              "embedded frame has one page");
        EXPECT_INVALID_IF_REAL(
            jpdfium_doc_add_image_page(out, huge_frame, 8, 612, 792, 0, 4, 3, -1),
            "add_image_page overflowing frame");
        EXPECT_INVALID_IF_REAL(jpdfium_doc_add_image_page(out, nullptr, 12, 612, 792, 0, 4, 3, -1),
                               "add_image_page null frame");
        EXPECT_INVALID_IF_REAL(
            jpdfium_doc_add_image_page(out, valid_frame, 12, NAN, 792, 0, 4, 3, -1),
            "add_image_page nan width");
        int32_t after = 0;
        CHECK(jpdfium_doc_page_count(out, &after) == JPDFIUM_OK && after == 1,
              "invalid add_image_page leaves page count unchanged");
        rc = jpdfium_doc_add_image_page(out, valid_frame, 12, 612, 792, 0, 4, 3, -1);
        CHECK(rc == JPDFIUM_OK, "valid second image page");
        CHECK(jpdfium_doc_page_count(out, &after) == JPDFIUM_OK && after == 2,
              "second image page appended");
        jpdfium_doc_close(out);
    }
    // Invalid document handle for add_image_page.
    EXPECT_INVALID_IF_REAL(
        jpdfium_doc_add_image_page(0x3039, valid_frame, 12, 612, 792, 0, 4, 3, -1),
        "add_image_page fake doc");
}

void checkPcreFlashtextAndText() {
    int64_t handle = 0;
    EXPECT_INVALID_IF_REAL(jpdfium_pcre2_compile(nullptr, 0, &handle), "pcre2 null pattern");
    EXPECT_INVALID_IF_REAL(jpdfium_pcre2_compile("(", 0, &handle), "pcre2 invalid regex");
    EXPECT_INVALID_IF_REAL(jpdfium_pcre2_match_all(0x3039, "text", nullptr),
                           "pcre2 match null out");
    EXPECT_INVALID_IF_REAL(jpdfium_flashtext_add_keyword(0x3039, "k", "L"),
                           "flashtext fake handle");
    EXPECT_INVALID_IF_REAL(jpdfium_flashtext_add_keywords_json(0x3039, "[]"),
                           "flashtext fake json");
    EXPECT_INVALID_IF_REAL(jpdfium_flashtext_find(0x3039, "text", nullptr), "flashtext null out");

    EXPECT_INVALID_IF_REAL(jpdfium_icu_normalize_nfc(nullptr, nullptr), "icu nfc null");
    EXPECT_INVALID_IF_REAL(jpdfium_icu_break_sentences(nullptr, nullptr), "icu sentences null");
    EXPECT_INVALID_IF_REAL(jpdfium_icu_bidi_reorder(nullptr, nullptr), "icu bidi null");
    CHECK(jpdfium_luhn_validate(nullptr) != 1, "luhn null is not valid");
    CHECK(jpdfium_luhn_validate("4111 1111 1111 1111") == 1, "luhn valid card");
    CHECK(jpdfium_luhn_validate("4111 1111 1111 1112") == 0, "luhn invalid card");

    uint8_t* out = nullptr;
    int64_t outLen = 0;
    EXPECT_INVALID_IF_REAL(jpdfium_brotli_decode(nullptr, 10, &out, &outLen),
                           "brotli decode null data");
    EXPECT_INVALID_IF_REAL(
        jpdfium_brotli_decode(reinterpret_cast<const uint8_t*>("x"), 0, &out, &outLen),
        "brotli decode zero len");
    EXPECT_INVALID_IF_REAL(
        jpdfium_brotli_decode(reinterpret_cast<const uint8_t*>("x"), 1, nullptr, &outLen),
        "brotli decode null out");
    EXPECT_INVALID_IF_REAL(jpdfium_brotli_to_flate(nullptr, 1, &out, &outLen),
                           "brotli to flate null data");
}

void checkRepairQpdfAndColorInvalidInputs() {
    uint8_t* out = nullptr;
    int64_t outLen = 0;
    char* json = nullptr;
    uint8_t buf[8] = {0};
    EXPECT_INVALID_IF_REAL(jpdfium_repair_pdf(nullptr, 10, &out, &outLen, 0), "repair null input");
    EXPECT_INVALID_IF_REAL(jpdfium_repair_pdf(buf, 0, &out, &outLen, 0), "repair zero len");
    EXPECT_INVALID_IF_REAL(jpdfium_repair_pdf(buf, 8, nullptr, &outLen, 0), "repair null out");
    EXPECT_INVALID_IF_REAL(jpdfium_repair_inspect(nullptr, 10, &json), "repair inspect null");
    EXPECT_INVALID_IF_REAL(jpdfium_qpdf_optimize(nullptr, 10, &out, &outLen, 0, 0, 0, 0, 0),
                           "qpdf optimize null");
    EXPECT_INVALID_IF_REAL(jpdfium_qpdf_inspect(nullptr, 10, nullptr, &json), "qpdf inspect null");
    EXPECT_INVALID_IF_REAL(jpdfium_qpdf_sanitize(nullptr, 10, &out, &outLen, 0),
                           "qpdf sanitize null");
    EXPECT_INVALID_IF_REAL(jpdfium_validate_icc_profile(nullptr, 10, 3, &json),
                           "validate ICC null");
    freeStringIfReal(json);
    EXPECT_INVALID_IF_REAL(jpdfium_validate_jpx_stream(nullptr, 10, &json), "validate JPX null");
    EXPECT_INVALID_IF_REAL(
        jpdfium_jpx_to_raw(nullptr, 10, &out, &outLen, nullptr, nullptr, nullptr), "jpx raw null");

    const uint8_t px[4] = {0, 0, 0, 255};
    EXPECT_INVALID_IF_REAL(jpdfium_color_samples_to_cmyk_jpeg(px, 4, 0, 1, 3, 90, 0, &out, &outLen),
                           "cmyk samples zero width");
    EXPECT_INVALID_IF_REAL(jpdfium_color_samples_to_cmyk_jpeg(px, 4, 2, 2, 3, 90, 0, &out, &outLen),
                           "cmyk samples short buffer");
    EXPECT_INVALID_IF_REAL(
        jpdfium_color_samples_to_cmyk_jpeg(nullptr, 4, 1, 1, 3, 90, 0, &out, &outLen),
        "cmyk samples null");
    EXPECT_INVALID_IF_REAL(
        jpdfium_color_samples_to_cmyk_jpeg(px, 4, 65536, 1, 3, 90, 0, &out, &outLen),
        "cmyk samples oversized width");
    EXPECT_INVALID_IF_REAL(jpdfium_color_capabilities() != 0 || kRealBridge,
                           "color capability query returns without crash");
    EXPECT_INVALID_IF_REAL(jpdfium_color_output_intent_bytes(nullptr, 10, nullptr, 10, nullptr,
                                                             nullptr, nullptr, &out, &outLen),
                           "output intent null");
    EXPECT_INVALID_IF_REAL(
        jpdfium_pdfx_prepare_bytes(nullptr, 10, 0, nullptr, 0, 0, 0, &out, &outLen, nullptr, 0),
        "pdfx prepare null");
    EXPECT_INVALID_IF_REAL(
        jpdfium_pdfx_prepare_bytes(buf, 8, 99, nullptr, 0, 0, 0, &out, &outLen, nullptr, 0),
        "pdfx prepare invalid level");
    EXPECT_INVALID_IF_REAL(jpdfium_image_to_pdf(nullptr, 0, 0, 0, 0, 0, 0, nullptr),
                           "image null all");
}

#if !defined(JPDFIUM_STUB_BUILD)
// Exercises every exported entry point that has a required output pointer,
// plus the Rust-owned C ABI. These calls need a real document/page because
// their guards run after handle validation; the cached/stub bridge variants
// do not carry the same validation semantics.
void checkRealBridgeValidHandleSweeps() {
    static constexpr uint8_t kFrame[12] = {1, 0, 0, 0, 1, 0, 0, 0, 10, 20, 30, 255};
    static constexpr uint8_t kPixels[16] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16};
    int64_t doc = 0;
    int64_t page = 0;
    int32_t rc = jpdfium_image_to_pdf(kFrame, sizeof(kFrame), 612.0f, 792.0f, 0.0f, 4, 3, &doc);
    CHECK(rc == JPDFIUM_OK && doc != 0, "sweep setup: image_to_pdf");
    if (rc != JPDFIUM_OK || doc == 0) {
        if (doc != 0) jpdfium_doc_close(doc);
        return;
    }
    rc = jpdfium_page_open(doc, 0, &page);
    CHECK(rc == JPDFIUM_OK && page != 0, "sweep setup: page_open");
    if (rc != JPDFIUM_OK || page == 0) {
        jpdfium_doc_close(doc);
        return;
    }

    int32_t count = 0;
    int32_t widthInt = 0;
    int32_t heightInt = 0;
    int64_t len = 0;
    int64_t outBytes = 0;
    int64_t revision = 0;
    float width = 0.0f;
    float height = 0.0f;
    uint8_t* data = nullptr;
    char* json = nullptr;
    char* xmpPath = nullptr;
    void* shapedOut = nullptr;
    jpdfium_shaped_glyph* glyphs = nullptr;
    uint8_t* rustData = nullptr;
    int64_t rustLen = 0;
    uint8_t* rustPage = nullptr;
    int64_t rustPageLen = 0;
    int64_t rustGlobalsLen = 0;
    uint32_t dstPixels[4] = {};
    const char* words[1] = {"secret"};
    const char* nullKeys[1] = {nullptr};
    (void)widthInt;
    (void)heightInt;

    expectInvalid(jpdfium_doc_page_count(doc, nullptr), "valid doc page_count null out");
    expectInvalid(jpdfium_page_open(doc, 0, nullptr), "valid doc page_open null out");
    expectInvalid(jpdfium_page_width(page, nullptr), "valid page width null out");
    expectInvalid(jpdfium_page_height(page, nullptr), "valid page height null out");
    expectInvalid(jpdfium_page_info(page, nullptr, &height), "valid page info null width");
    expectInvalid(jpdfium_page_info(page, &width, nullptr), "valid page info null height");
    expectInvalid(jpdfium_doc_save_bytes(doc, nullptr, &len), "valid doc save_bytes null data");
    expectInvalid(jpdfium_doc_save_bytes(doc, &data, nullptr), "valid doc save_bytes null len");
    expectInvalid(jpdfium_doc_save_incremental(doc, nullptr, &len),
                  "valid doc save_incremental null data");
    expectInvalid(jpdfium_doc_save_incremental(doc, &data, nullptr),
                  "valid doc save_incremental null len");
    expectInvalid(jpdfium_doc_save_to_file(doc, nullptr, 0, &outBytes),
                  "valid doc save_to_file null path");
    expectInvalid(jpdfium_doc_save_to_file(doc, "", 0, &outBytes),
                  "valid doc save_to_file empty path");
    expectInvalid(jpdfium_strip_fonts(doc, nullptr), "valid doc strip_fonts null out");
    expectInvalid(jpdfium_metadata_strip(doc, nullptr, 1), "valid doc metadata_strip null keys");
    expectInvalid(jpdfium_metadata_strip(doc, nullKeys, 1),
                  "valid doc metadata_strip null key element");
    expectInvalid(jpdfium_metadata_strip(doc, words, 0), "valid doc metadata_strip zero keys");

    expectInvalid(jpdfium_text_get_chars(page, nullptr), "valid page text_get_chars null json");
    expectInvalid(jpdfium_text_get_chars_packed(page, nullptr, &len),
                  "valid page packed text null data");
    expectInvalid(jpdfium_text_get_chars_packed(page, &data, nullptr),
                  "valid page packed text null len");
    expectInvalid(jpdfium_text_find(page, "x", nullptr), "valid page text_find null json");
    expectInvalid(jpdfium_text_find(page, nullptr, &json), "valid page text_find null query");
    expectInvalid(jpdfium_text_get_char_positions(page, nullptr),
                  "valid page char positions null json");

    expectInvalid(jpdfium_annot_count_redacts(page, nullptr),
                  "valid page annot_count_redacts null out");
    expectInvalid(jpdfium_annot_get_redacts_json(page, nullptr),
                  "valid page annot_get_redacts_json null out");
    expectInvalid(jpdfium_annot_create_redact(page, NAN, 0, 10, 10, 0xFF, &count),
                  "valid page annot_create_redact NaN x");
    expectInvalid(jpdfium_annot_create_redact(page, 0, 0, INFINITY, 10, 0xFF, &count),
                  "valid page annot_create_redact infinite width");

    expectInvalid(jpdfium_render_page(page, 72, nullptr, &widthInt, &heightInt),
                  "valid page render null rgba");
    expectInvalid(jpdfium_render_page(page, 72, &data, nullptr, &heightInt),
                  "valid page render null width");
    expectInvalid(jpdfium_render_page(page, 72, &data, &widthInt, nullptr),
                  "valid page render null height");
    expectInvalid(jpdfium_render_page(page, 0, &data, &widthInt, &heightInt),
                  "valid page render zero dpi");
    expectInvalid(jpdfium_render_page(page, std::numeric_limits<int32_t>::min(), &data, &widthInt,
                                      &heightInt),
                  "valid page render min dpi");
    expectInvalid(jpdfium_render_page_flags(page, 72, 0, nullptr, &widthInt, &heightInt),
                  "valid page render_flags null rgba");
    void* rawPage = reinterpret_cast<void*>(static_cast<uintptr_t>(jpdfium_page_raw_handle(page)));
    CHECK(rawPage != nullptr, "valid page exposes a raw page pointer");
    expectInvalid(jpdfium_render_page_into(nullptr, const_cast<uint8_t*>(kPixels), sizeof(kPixels),
                                           1, 1, 4, 0),
                  "render_into null page");
    expectInvalid(jpdfium_render_page_into(rawPage, nullptr, 0, 1, 1, 4, 0),
                  "render_into null target");
    expectInvalid(jpdfium_render_page_into(rawPage, const_cast<uint8_t*>(kPixels), 0, 1, 1, 4, 0),
                  "render_into zero capacity");
    expectInvalid(jpdfium_render_page_into(rawPage, const_cast<uint8_t*>(kPixels), sizeof(kPixels),
                                           0, 1, 4, 0),
                  "render_into zero width");
    expectInvalid(jpdfium_render_page_into(rawPage, const_cast<uint8_t*>(kPixels), sizeof(kPixels),
                                           1, 0, 4, 0),
                  "render_into zero height");
    expectInvalid(jpdfium_render_page_into(rawPage, const_cast<uint8_t*>(kPixels), sizeof(kPixels),
                                           1, 1, 3, 0),
                  "render_into short stride");
    expectInvalid(jpdfium_render_page_into(rawPage, const_cast<uint8_t*>(kPixels), sizeof(kPixels),
                                           32, 32, 128, 0),
                  "render_into insufficient capacity");
    expectInvalid(jpdfium_render_page_into(rawPage, const_cast<uint8_t*>(kPixels), sizeof(kPixels),
                                           std::numeric_limits<int32_t>::max(),
                                           std::numeric_limits<int32_t>::max(),
                                           std::numeric_limits<int32_t>::max(), 0),
                  "render_into overflowing args");
    expectInvalid(jpdfium_render_page_form_into(rawPage, nullptr, nullptr, 0, 1, 1, 4, 0),
                  "render_form_into null target");
    expectInvalid(jpdfium_render_page_progressive_start(rawPage, const_cast<uint8_t*>(kPixels), 0,
                                                        1, 1, 4, 0, nullptr),
                  "progressive_start zero capacity");
    expectInvalid(jpdfium_render_page_progressive_start(rawPage, const_cast<uint8_t*>(kPixels),
                                                        sizeof(kPixels), 1, 1, 3, 0, nullptr),
                  "progressive_start short stride");
    expectInvalid(jpdfium_render_page_progressive_start(nullptr, const_cast<uint8_t*>(kPixels),
                                                        sizeof(kPixels), 1, 1, 4, 0, nullptr),
                  "progressive_start null page");
    expectInvalid(jpdfium_render_page_progressive_continue(nullptr, nullptr),
                  "progressive_continue null page");
    jpdfium_render_page_progressive_close(nullptr);

    expectInvalid(jpdfium_redact_pattern(page, nullptr, 0xFF000000, 1),
                  "valid page redact_pattern null pattern");
    expectInvalid(jpdfium_redact_region(page, NAN, 0, 10, 10, 0xFF000000, 1),
                  "valid page redact_region NaN x");
    expectInvalid(jpdfium_redact_region(page, 0, 0, 10, 10, 0xFF000000, 0),
                  "valid page redact_region visual-only");
    expectInvalid(jpdfium_crop_remove_content(page, 0, 0, NAN, 10), "valid page crop NaN width");
    expectInvalid(jpdfium_crop_remove_content_ex(page, 0, 0, 10, 10, NAN),
                  "valid page crop_ex NaN margin");
    expectInvalid(jpdfium_redact_glyph_aware(page, words, 1, 0xFF000000, 0.0f, 0, nullptr, &json),
                  "valid page glyph_aware null count");
    expectInvalid(jpdfium_redact_glyph_aware(page, words, 1, 0xFF000000, 0.0f, 0, &count, nullptr),
                  "valid page glyph_aware null json");
    expectInvalid(jpdfium_redact_glyph_aware(page, nullptr, 1, 0xFF000000, 0.0f, 0, &count, &json),
                  "valid page glyph_aware null words");
    expectInvalid(jpdfium_redact_glyph_aware(page, words, 0, 0xFF000000, 0.0f, 0, &count, &json),
                  "valid page glyph_aware zero words");

    expectInvalid(jpdfium_signature_count(doc, nullptr), "valid doc signature_count null out");
    expectInvalid(jpdfium_signature_revision_count(doc, nullptr),
                  "valid doc signature_revision_count null out");
    expectInvalid(jpdfium_signature_info(doc, 0, nullptr), "valid doc signature_info null json");
    expectInvalid(jpdfium_signature_digest(doc, 0, 0, nullptr, &len),
                  "valid doc signature_digest null digest");
    expectInvalid(jpdfium_signature_digest(doc, 0, 0, &data, nullptr),
                  "valid doc signature_digest null len");

    expectInvalid(jpdfium_font_get_data(page, 0, nullptr, &len),
                  "valid page font_get_data null data");
    expectInvalid(jpdfium_font_get_data(page, 0, &data, nullptr),
                  "valid page font_get_data null len");
    expectInvalid(jpdfium_font_classify(nullptr, 0, nullptr), "font_classify null all");
    expectInvalid(jpdfium_font_classify(kPixels, sizeof(kPixels), &json),
                  "font_classify malformed font");
    expectInvalid(jpdfium_font_covers_text(nullptr, 0, nullptr, 0, nullptr),
                  "font_covers_text null all");
    expectInvalid(jpdfium_font_normalize_page(doc, 0, nullptr),
                  "valid doc font_normalize_page null json");
    expectInvalid(jpdfium_font_subset(nullptr, 0, nullptr, 0, 0, nullptr, nullptr),
                  "font_subset null all");
    expectInvalid(jpdfium_font_subset(nullptr, 0, nullptr, 0, 0, &data, nullptr),
                  "font_subset null len");
    expectInvalid(jpdfium_font_subset(nullptr, 0, nullptr, 0, 0, nullptr, &len),
                  "font_subset null data");
    expectInvalid(jpdfium_text_shape(nullptr, 0, nullptr, 12.0f, nullptr), "text_shape null all");
    expectInvalid(jpdfium_text_shape(nullptr, 0, nullptr, 12.0f, &json), "text_shape null font");
    expectInvalid(jpdfium_text_shape_packed(nullptr, 0, nullptr, 12.0f, nullptr, &count),
                  "text_shape_packed null out");
    expectInvalid(jpdfium_text_shape_packed(nullptr, 0, nullptr, 12.0f, &shapedOut, nullptr),
                  "text_shape_packed null count");

    expectInvalid(jpdfium_xmp_redact_patterns(doc, nullptr, 1, &count),
                  "valid doc xmp_redact_patterns null patterns");
    expectInvalid(jpdfium_xmp_redact_patterns(doc, words, 1, nullptr),
                  "valid doc xmp_redact_patterns null out");
    expectInvalid(jpdfium_xmp_redact_snapshot(doc, nullptr, &revision),
                  "valid doc xmp_redact_snapshot null path");
    expectInvalid(jpdfium_xmp_redact_snapshot(doc, &xmpPath, nullptr),
                  "valid doc xmp_redact_snapshot null revision");
    expectInvalid(jpdfium_xmp_redact_file(nullptr, words, 1, nullptr, &count),
                  "xmp_redact_file null output path");
    expectInvalid(jpdfium_xmp_redact_file(nullptr, words, 1, &xmpPath, nullptr),
                  "xmp_redact_file null fields out");
    expectInvalid(jpdfium_xmp_redact_commit(doc, nullptr, 0, &count),
                  "valid doc xmp_redact_commit null path");
    expectInvalid(jpdfium_xmp_redact_commit(doc, "x", 0, nullptr),
                  "valid doc xmp_redact_commit null out");

    expectInvalid(jpdfium_icu_normalize_nfc("a", nullptr), "icu nfc null result");
    expectInvalid(jpdfium_icu_break_sentences("a", nullptr), "icu sentences null result");
    expectInvalid(jpdfium_icu_bidi_reorder("a", nullptr), "icu bidi null result");
    expectInvalid(jpdfium_icu_normalize_nfc(nullptr, &json), "icu nfc null text");

    expectInvalid(jpdfium_brotli_decode(nullptr, 0, &data, &len), "brotli decode null all");
    expectInvalid(jpdfium_brotli_decode(kFrame, sizeof(kFrame), nullptr, &len),
                  "brotli decode null out");
    expectInvalid(jpdfium_brotli_decode(kFrame, sizeof(kFrame), &data, nullptr),
                  "brotli decode null len");
    expectInvalid(jpdfium_brotli_to_flate(nullptr, 0, nullptr, nullptr),
                  "brotli to_flate null all");

    expectInvalid(jpdfium_repair_pdf(kFrame, sizeof(kFrame), nullptr, &len, 0),
                  "repair_pdf null output");
    expectInvalid(jpdfium_repair_pdf(kFrame, sizeof(kFrame), &data, nullptr, 0),
                  "repair_pdf null outputLen");
    expectInvalid(jpdfium_repair_inspect(nullptr, 0, nullptr), "repair_inspect null all");
    expectInvalid(jpdfium_pdfio_try_repair(kFrame, sizeof(kFrame), nullptr, &len, &count),
                  "pdfio_try_repair null output");
    expectInvalid(jpdfium_pdfio_try_repair(kFrame, sizeof(kFrame), &data, &len, nullptr),
                  "pdfio_try_repair null page count");
    expectInvalid(jpdfium_qpdf_inspect_fonts(nullptr, 0, nullptr), "qpdf inspect fonts null");
    expectInvalid(jpdfium_qpdf_inspect_fonts_file(nullptr, nullptr),
                  "qpdf inspect fonts file null");
    expectInvalid(
        jpdfium_qpdf_optimize_ex(kFrame, sizeof(kFrame), nullptr, &len, 0, 0, 0, 0, 0, -1),
        "qpdf optimize_ex null output");
    expectInvalid(
        jpdfium_qpdf_embed_fonts(nullptr, 0, 0, nullptr, nullptr, nullptr, 0, nullptr, nullptr),
        "qpdf embed_fonts null all");
    expectInvalid(
        jpdfium_qpdf_replace_font_stream(nullptr, 0, nullptr, nullptr, 0, nullptr, nullptr),
        "qpdf replace_font_stream null all");
    expectInvalid(jpdfium_qpdf_force_version(nullptr, 0, nullptr, nullptr, nullptr),
                  "qpdf force_version null all");
    expectInvalid(jpdfium_qpdf_force_version_file(nullptr, nullptr, nullptr),
                  "qpdf force_version_file null paths");
    expectInvalid(jpdfium_qpdf_inspect(nullptr, 0, nullptr, nullptr), "qpdf inspect null all");
    expectInvalid(jpdfium_qpdf_inspect_file(nullptr, nullptr, nullptr),
                  "qpdf inspect_file null path");
    expectInvalid(
        jpdfium_qpdf_set_docinfo(nullptr, 0, nullptr, nullptr, 0, nullptr, nullptr, nullptr),
        "qpdf set_docinfo null all");
    expectInvalid(jpdfium_qpdf_set_docinfo_file(nullptr, nullptr, nullptr, nullptr, 0, nullptr),
                  "qpdf set_docinfo_file null all");
    expectInvalid(jpdfium_qpdf_merge(nullptr, nullptr, 0, nullptr, nullptr), "qpdf merge null all");
    expectInvalid(jpdfium_qpdf_optimize_ex_file(nullptr, nullptr, 0, 0, 0, 0, 0, -1),
                  "qpdf optimize_ex_file null paths");
    expectInvalid(jpdfium_qpdf_merge_files(nullptr, 0, nullptr), "qpdf merge_files null all");
    expectInvalid(jpdfium_qpdf_extract_pages_file(nullptr, nullptr, 0, nullptr),
                  "qpdf extract_pages_file null all");
    expectInvalid(jpdfium_qpdf_extract_ranges_files(nullptr, nullptr, nullptr, 0, nullptr),
                  "qpdf extract_ranges_files null all");
    expectInvalid(jpdfium_qpdf_extract_pages(nullptr, 0, nullptr, 0, nullptr, nullptr),
                  "qpdf extract_pages null all");
    expectInvalid(jpdfium_qpdf_encrypt(nullptr, 0, nullptr, nullptr, 0, 0, nullptr, nullptr),
                  "qpdf encrypt null all");
    expectInvalid(jpdfium_qpdf_decrypt(nullptr, 0, nullptr, nullptr, nullptr),
                  "qpdf decrypt null all");
    expectInvalid(jpdfium_qpdf_encrypt_file(nullptr, nullptr, nullptr, nullptr, 0, 0),
                  "qpdf encrypt_file null all");
    expectInvalid(jpdfium_qpdf_decrypt_file(nullptr, nullptr, nullptr),
                  "qpdf decrypt_file null all");
    expectInvalid(jpdfium_qpdf_copy_encryption_file(nullptr, nullptr, nullptr, nullptr),
                  "qpdf copy_encryption_file null all");
    expectInvalid(jpdfium_qpdf_sanitize(nullptr, 0, nullptr, nullptr, 0), "qpdf sanitize null all");
    expectInvalid(jpdfium_qpdf_sanitize_file(nullptr, nullptr, 0), "qpdf sanitize_file null paths");
    expectInvalid(jpdfium_validate_icc_profile(nullptr, 0, 0, nullptr), "validate ICC null all");
    expectInvalid(jpdfium_generate_replacement_icc(0, nullptr, nullptr), "generate ICC null all");
    expectInvalid(jpdfium_validate_jpx_stream(nullptr, 0, nullptr), "validate JPX null all");
    expectInvalid(jpdfium_jpx_to_raw(nullptr, 0, nullptr, nullptr, nullptr, nullptr, nullptr),
                  "jpx_to_raw null all");
    expectInvalid(jpdfium_image_to_pdf(kFrame, sizeof(kFrame), 612, 792, 0, 4, 3, nullptr),
                  "image_to_pdf null out");
    expectInvalid(jpdfium_import_n_pages_to_one(nullptr, 612, 792, 1, 1, nullptr, nullptr),
                  "import_n_pages_to_one null all");
    expectInvalid(
        jpdfium_color_samples_to_cmyk_jpeg(kFrame, sizeof(kFrame), 1, 1, 3, 90, 0, nullptr, &len),
        "color cmyk null out");
    expectInvalid(
        jpdfium_color_samples_to_cmyk_jpeg(kFrame, sizeof(kFrame), 1, 1, 3, 90, 0, &data, nullptr),
        "color cmyk null len");
    expectInvalid(jpdfium_color_page_images_to_cmyk_ex(doc, 0, 90, 0, nullptr, 0, nullptr),
                  "color page images null out");
    expectInvalid(jpdfium_color_document_images_to_cmyk_ex(doc, 90, 0, nullptr, 0, nullptr),
                  "color document images null out");
    expectInvalid(jpdfium_color_output_intent_bytes(kFrame, sizeof(kFrame), kFrame, sizeof(kFrame),
                                                    "GTS_PDFX", nullptr, nullptr, nullptr, &len),
                  "color output intent null out");
    expectInvalid(jpdfium_color_pdfx_bytes(kFrame, sizeof(kFrame), kFrame, sizeof(kFrame), "1.7",
                                           nullptr, nullptr, nullptr, nullptr, &len),
                  "color pdfx_bytes null out");
    expectInvalid(jpdfium_color_output_intent_file(nullptr, nullptr, kFrame, sizeof(kFrame),
                                                   nullptr, nullptr, nullptr),
                  "color output intent file null paths");
    expectInvalid(jpdfium_color_pdfx_file(nullptr, nullptr, kFrame, sizeof(kFrame), nullptr,
                                          nullptr, nullptr, nullptr),
                  "color pdfx_file null paths");
    expectInvalid(jpdfium_pdfx_prepare_bytes(kFrame, sizeof(kFrame), 0, kFrame, 2, 0, 90, nullptr,
                                             &len, nullptr, 0),
                  "pdfx prepare null out");
    expectInvalid(jpdfium_pdfx_prepare_file(nullptr, nullptr, 0, kFrame, 2, 0, 90, nullptr, 0),
                  "pdfx prepare file null paths");

    expectInvalid(jpdfium_rust_compress_pdf(nullptr, 0, nullptr, nullptr, 1),
                  "rust compress_pdf null all");
    expectInvalid(jpdfium_rust_compress_pdf(kFrame, sizeof(kFrame), nullptr, &rustLen, 1),
                  "rust compress_pdf null out");
    expectInvalid(jpdfium_rust_compress_pdf(kFrame, sizeof(kFrame), &rustData, nullptr, 1),
                  "rust compress_pdf null len");
    expectInvalid(jpdfium_rust_repair_lopdf(nullptr, 0, nullptr, nullptr),
                  "rust repair_lopdf null all");
    expectInvalid(jpdfium_rust_repair_lopdf(kFrame, sizeof(kFrame), nullptr, &rustLen),
                  "rust repair_lopdf null out");
    expectInvalid(jpdfium_rust_resize_pixels(nullptr, 0, 0, 0, 0, 0, 0, nullptr, nullptr),
                  "rust resize_pixels null all");
    expectInvalid(
        jpdfium_rust_resize_pixels(kFrame, sizeof(kFrame), 1, 1, 3, 1, 1, nullptr, &rustLen),
        "rust resize_pixels null out");
    expectInvalid(jpdfium_rust_compress_png(nullptr, 0, nullptr, nullptr, 0),
                  "rust compress_png null all");
    expectInvalid(jpdfium_rust_compress_png(kFrame, sizeof(kFrame), &rustData, nullptr, 0),
                  "rust compress_png null len");
    expectInvalid(jpdfium_rust_svg_to_rgba(nullptr, 0, 0, 0, nullptr, nullptr, nullptr, nullptr),
                  "rust svg_to_rgba null all");
    expectInvalid(
        jpdfium_rust_svg_to_rgba(kFrame, sizeof(kFrame), 0, 0, nullptr, &rustLen, nullptr, nullptr),
        "rust svg_to_rgba null out");
    expectInvalid(jpdfium_rust_encode_cmyk_jpeg(nullptr, 0, 0, 0, 0, nullptr, nullptr),
                  "rust cmyk_jpeg null all");
    expectInvalid(
        jpdfium_rust_encode_cmyk_jpeg(kFrame, sizeof(kFrame), 1, 1, 90, nullptr, &rustLen),
        "rust cmyk_jpeg null out");
    expectInvalid(jpdfium_rust_encode_jpeg(nullptr, 0, 0, 0, 0, 0, nullptr, nullptr),
                  "rust encode_jpeg null all");
    expectInvalid(jpdfium_rust_encode_jpeg(kFrame, sizeof(kFrame), 1, 1, 3, 90, &rustData, nullptr),
                  "rust encode_jpeg null len");
    expectInvalid(jpdfium_rust_encode_jpeg_ex(nullptr, 0, 0, 0, 0, 0, 0, nullptr, nullptr),
                  "rust encode_jpeg_ex null all");
    expectInvalid(jpdfium_rust_encode_ccitt_g4(nullptr, 0, 0, 0, 0, nullptr, nullptr),
                  "rust encode_ccitt_g4 null all");
    expectInvalid(
        jpdfium_rust_encode_jbig2(nullptr, 0, 0, 0, 0, nullptr, nullptr, nullptr, nullptr),
        "rust encode_jbig2 null all");
    expectInvalid(jpdfium_rust_encode_jbig2(kFrame, sizeof(kFrame), 1, 1, 0, &rustPage,
                                            &rustPageLen, nullptr, &rustGlobalsLen),
                  "rust encode_jbig2 null globals out");
    expectInvalid(jpdfium_rust_unpack_pixels(nullptr, 1, 1, 3, 2, dstPixels, 4),
                  "rust unpack_pixels null src");
    expectInvalid(jpdfium_rust_unpack_pixels(kPixels, 1, 1, 3, 2, nullptr, 4),
                  "rust unpack_pixels null dst");
    expectInvalid(jpdfium_rust_unpack_pixels(kPixels, 2, 2, 6, 2, dstPixels, 3),
                  "rust unpack_pixels short dst");
    expectInvalid(jpdfium_rust_unpack_pixels(kPixels, 2, 2, -1, 2, dstPixels, 4),
                  "rust unpack_pixels negative stride");
    expectInvalid(jpdfium_rust_unpack_pixels(kPixels, 2, 2, std::numeric_limits<int64_t>::max(), 2,
                                             dstPixels, 4),
                  "rust unpack_pixels overflowing stride");
    expectInvalid(jpdfium_rust_unpack_pixels(kPixels, 1, 1, 3, 99, dstPixels, 4),
                  "rust unpack_pixels bad format");
    char* shapedJson = jpdfium_rust_text_shape(nullptr, 0, nullptr, 12.0f);
    CHECK(shapedJson == nullptr, "rust text_shape rejects null font");
    freeStringIfReal(shapedJson);
    expectInvalid(jpdfium_rust_text_shape_packed(nullptr, 0, nullptr, 12.0f, nullptr, &count),
                  "rust text_shape_packed null out");
    expectInvalid(jpdfium_rust_text_shape_packed(nullptr, 0, nullptr, 12.0f, &glyphs, nullptr),
                  "rust text_shape_packed null count");
    expectInvalid(jpdfium_rust_shape_clusters(nullptr, 0, nullptr, 0, nullptr, 0),
                  "rust shape_clusters null all");
    CHECK(jpdfium_rust_shape_session_create(nullptr, 0) == nullptr,
          "rust shape_session_create null font");
    expectInvalid(jpdfium_rust_shape_session_clusters(nullptr, nullptr, 0, nullptr, 0),
                  "rust shape_session_clusters null all");
    jpdfium_rust_shape_session_destroy(nullptr);
    expectInvalid(jpdfium_rust_font_subset(nullptr, 0, nullptr, 0, 0, nullptr, nullptr),
                  "rust font_subset null all");
    expectInvalid(jpdfium_rust_font_subset(nullptr, 0, nullptr, 0, 0, &rustData, nullptr),
                  "rust font_subset null len");
    expectInvalid(
        jpdfium_rust_font_subset_glyphs(nullptr, 0, nullptr, 0, nullptr, 0, nullptr, nullptr),
        "rust font_subset_glyphs null all");
    expectInvalid(
        jpdfium_rust_font_subset_glyphs(nullptr, 0, nullptr, 0, nullptr, 0, &rustData, &rustLen),
        "rust font_subset_glyphs null font");
    jpdfium_rust_free(nullptr);

    jpdfium_page_close(page);
    jpdfium_doc_close(doc);
}
#endif

}  // namespace

int main() {
    if (jpdfium_init() != JPDFIUM_OK) {
        std::fprintf(stderr, "native_api_safety_test: init failed\n");
        return 1;
    }
    checkAbiSurface();
    checkNullOutParams();
    checkFakeHandles();
    checkImageApiInvalidInputs();
    checkPcreFlashtextAndText();
    checkRepairQpdfAndColorInvalidInputs();
#if !defined(JPDFIUM_STUB_BUILD)
    checkRealBridgeValidHandleSweeps();
#endif
    jpdfium_destroy();
    if (g_failures != 0) {
        std::fprintf(stderr, "native_api_safety_test: %d failure(s) in %lld checks\n", g_failures,
                     g_checks);
        return 1;
    }
    std::printf("native_api_safety_test: PASS (%lld checks)\n", g_checks);
    return 0;
}
