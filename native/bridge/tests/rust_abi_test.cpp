// rust_abi_test - positive contract checks for the Rust-owned C ABI.
//
// These checks are skipped when the bridge is built without the Rust static
// library (jpdfium_has_rust() == 0), such as the stub build used by Java unit
// tests. With Rust linked they exercise the real encoders/shaper/subsetter so
// malformed-input regressions in the bridge cannot hide behind the stubs.

#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

#include "jpdfium.h"

#ifndef JPDFIUM_TEST_FONT_PATH
#define JPDFIUM_TEST_FONT_PATH "../jpdfium/src/test/resources/fonts/DejaVuSerif.ttf"
#endif

namespace {

int g_failures = 0;
long long g_checks = 0;

#define CHECK(cond, what)                                                                          \
    do {                                                                                           \
        ++g_checks;                                                                                \
        if (!(cond)) {                                                                             \
            std::fprintf(stderr, "rust_abi_test: FAIL %s (line %d): %s\n", what, __LINE__, #cond); \
            ++g_failures;                                                                          \
        }                                                                                          \
    } while (0)

const char kMinimalPdf[] =
    "%PDF-1.4\n"
    "1 0 obj\n"
    "<< /Type /Catalog /Pages 2 0 R >>\n"
    "endobj\n"
    "2 0 obj\n"
    "<< /Type /Pages /Kids [3 0 R] /Count 1 >>\n"
    "endobj\n"
    "3 0 obj\n"
    "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>\n"
    "endobj\n"
    "xref\n"
    "0 4\n"
    "0000000000 65535 f \n"
    "0000000009 00000 n \n"
    "0000000058 00000 n \n"
    "0000000115 00000 n \n"
    "trailer\n"
    "<< /Size 4 /Root 1 0 R >>\n"
    "startxref\n"
    "186\n"
    "%%EOF\n";

void checkDocumentCodecs() {
    const auto* input = reinterpret_cast<const uint8_t*>(kMinimalPdf);
    const int64_t inputLen = static_cast<int64_t>(sizeof(kMinimalPdf) - 1);

    uint8_t* out = nullptr;
    int64_t outLen = 0;
    int32_t rc = jpdfium_rust_compress_pdf(input, inputLen, &out, &outLen, 1);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen > 8, "compress_pdf succeeds");
    if (out != nullptr && outLen >= 5) {
        CHECK(std::memcmp(out, "%PDF-", 5) == 0, "compress_pdf output is a PDF");
    }
    jpdfium_rust_free(out);

    out = nullptr;
    outLen = 0;
    rc = jpdfium_rust_repair_lopdf(input, inputLen, &out, &outLen);
    CHECK(rc == JPDFIUM_REPAIR_FIXED && out != nullptr && outLen > 8, "repair_lopdf succeeds");
    if (out != nullptr && outLen >= 5) {
        CHECK(std::memcmp(out, "%PDF-", 5) == 0, "repair_lopdf output is a PDF");
    }
    jpdfium_rust_free(out);

    // Invalid PDF bytes must fail without exposing a partially written buffer.
    out = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(1));
    outLen = 1234;
    const uint8_t garbage[8] = {1, 2, 3, 4, 5, 6, 7, 8};
    rc = jpdfium_rust_compress_pdf(garbage, sizeof(garbage), &out, &outLen, 1);
    CHECK(rc != JPDFIUM_OK, "compress_pdf rejects garbage");
    CHECK(out == nullptr && outLen == 0, "compress_pdf clears outputs on failure");
    jpdfium_rust_free(out);
}

void checkPixelResizeAndUnpack() {
    const uint8_t rgba[16] = {255, 0, 0, 255, 0, 255, 0, 255, 0, 0, 255, 255, 255, 255, 255, 255};
    uint8_t* out = nullptr;
    int64_t outLen = 0;
    int32_t rc = jpdfium_rust_resize_pixels(rgba, sizeof(rgba), 2, 2, 4, 4, 4, &out, &outLen);
    CHECK(rc == JPDFIUM_OK, "resize_pixels succeeds");
    CHECK(out != nullptr && outLen == 4 * 4 * 4, "resize_pixels output dimensions");
    if (out != nullptr && outLen == 64) {
        bool alphasOpaque = true;
        for (int i = 0; i < 16; ++i) {
            if (out[i * 4 + 3] != 255) alphasOpaque = false;
        }
        CHECK(alphasOpaque, "resize_pixels preserves opaque alpha");
    }
    jpdfium_rust_free(out);

    uint32_t dst[4] = {};
    const uint8_t gray = 0x80;
    rc = jpdfium_rust_unpack_pixels(&gray, 1, 1, 1, 1, dst, 4);
    CHECK(rc == JPDFIUM_OK && dst[0] == 0xFF808080u, "unpack gray8");

    const uint8_t rgb[3] = {0x11, 0x22, 0x33};
    dst[0] = 0;
    rc = jpdfium_rust_unpack_pixels(rgb, 1, 1, 3, 2, dst, 1);
    CHECK(rc == JPDFIUM_OK && dst[0] == 0xFF112233u, "unpack rgb24");

    const uint8_t cmyk[4] = {10, 20, 30, 40};
    dst[0] = 0;
    rc = jpdfium_rust_unpack_pixels(cmyk, 1, 1, 4, 3, dst, 1);
    // c = 255 - (10 + 40) = 205, m = 255 - (20 + 40) = 195, y = 255 - (30 + 40) = 185
    CHECK(rc == JPDFIUM_OK && dst[0] == 0xFFCDC3B9u, "unpack cmyk32");

    const uint8_t bgr[3] = {0x33, 0x22, 0x11};
    dst[0] = 0;
    rc = jpdfium_rust_unpack_pixels(bgr, 1, 1, 3, 4, dst, 1);
    CHECK(rc == JPDFIUM_OK && dst[0] == 0xFF112233u, "unpack bgr24");

    const uint8_t bgrx[4] = {0x33, 0x22, 0x11, 0x80};
    dst[0] = 0;
    rc = jpdfium_rust_unpack_pixels(bgrx, 1, 1, 4, 5, dst, 1);
    CHECK(rc == JPDFIUM_OK && dst[0] == 0x80112233u, "unpack bgrx preserves alpha");

    // Padded stride and multi-row indexing.
    const uint8_t rows[6] = {1, 2, 3, 99, 4, 5};
    uint32_t rowDst[2] = {};
    rc = jpdfium_rust_unpack_pixels(rows, 2, 1, 3, 1, rowDst, 2);
    CHECK(rc == JPDFIUM_OK && rowDst[0] == 0xFF010101u && rowDst[1] == 0xFF020202u,
          "unpack multi-pixel row");
}

void checkImageEncoders() {
    const uint8_t rgb[12] = {255, 0, 0, 0, 255, 0, 0, 0, 255, 255, 255, 255};
    const uint8_t gray[4] = {0, 85, 170, 255};

    uint8_t* out = nullptr;
    int64_t outLen = 0;
    int32_t rc = jpdfium_rust_encode_jpeg(rgb, sizeof(rgb), 2, 2, 3, 90, &out, &outLen);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen > 4, "encode_jpeg rgb succeeds");
    if (out != nullptr && outLen >= 4) {
        CHECK(out[0] == 0xFF && out[1] == 0xD8, "encode_jpeg SOI");
        CHECK(out[outLen - 2] == 0xFF && out[outLen - 1] == 0xD9, "encode_jpeg EOI");
    }
    jpdfium_rust_free(out);

    out = nullptr;
    outLen = 0;
    rc = jpdfium_rust_encode_jpeg_ex(gray, sizeof(gray), 2, 2, 1, 75, 1, &out, &outLen);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen > 4, "encode_jpeg_ex progressive gray");
    jpdfium_rust_free(out);

    const uint8_t cmyk[16] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 255, 255, 255, 128, 64, 32, 16};
    out = nullptr;
    outLen = 0;
    rc = jpdfium_rust_encode_cmyk_jpeg(cmyk, sizeof(cmyk), 2, 2, 90, &out, &outLen);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen > 4, "encode_cmyk_jpeg succeeds");
    if (out != nullptr && outLen >= 4) {
        CHECK(out[0] == 0xFF && out[1] == 0xD8, "encode_cmyk_jpeg SOI");
        CHECK(out[outLen - 2] == 0xFF && out[outLen - 1] == 0xD9, "encode_cmyk_jpeg EOI");
    }
    jpdfium_rust_free(out);

    const uint8_t bits[8] = {0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF};
    out = nullptr;
    outLen = 0;
    rc = jpdfium_rust_encode_ccitt_g4(bits, sizeof(bits), 8, 8, 0, &out, &outLen);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen > 0, "encode_ccitt_g4 succeeds");
    jpdfium_rust_free(out);

    uint8_t* page = nullptr;
    int64_t pageLen = 0;
    uint8_t* globals = nullptr;
    int64_t globalsLen = 0;
    rc = jpdfium_rust_encode_jbig2(bits, sizeof(bits), 8, 8, 0, &page, &pageLen, &globals,
                                   &globalsLen);
    CHECK(rc == JPDFIUM_OK && page != nullptr && pageLen > 0, "encode_jbig2 succeeds");
    CHECK(globalsLen >= 0 && (globalsLen == 0 || globals != nullptr),
          "encode_jbig2 globals consistent");
    jpdfium_rust_free(page);
    jpdfium_rust_free(globals);
}

void checkSvgRasterizer() {
    const char* svg =
        "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"2\" height=\"2\">"
        "<rect width=\"2\" height=\"2\" fill=\"#ff0000\"/></svg>";
    uint8_t* out = nullptr;
    int64_t outLen = 0;
    int32_t outW = 0;
    int32_t outH = 0;
    int32_t rc = jpdfium_rust_svg_to_rgba(reinterpret_cast<const uint8_t*>(svg), std::strlen(svg),
                                          0, 0, &out, &outLen, &outW, &outH);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen == 16, "svg_to_rgba natural size");
    CHECK(outW == 2 && outH == 2, "svg_to_rgba reports dimensions");
    if (out != nullptr && outLen == 16) {
        CHECK(out[0] == 255 && out[1] == 0 && out[2] == 0 && out[3] == 255,
              "svg_to_rgba red prefilled pixel");
    }
    jpdfium_rust_free(out);

    out = nullptr;
    outLen = 0;
    outW = 0;
    outH = 0;
    rc = jpdfium_rust_svg_to_rgba(reinterpret_cast<const uint8_t*>(svg), std::strlen(svg), 4, 4,
                                  &out, &outLen, &outW, &outH);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen == 64, "svg_to_rgba scaled size");
    CHECK(outW == 4 && outH == 4, "svg_to_rgba scaled dimensions");
    jpdfium_rust_free(out);

    // Optional output dimensions may be null.
    out = nullptr;
    outLen = 0;
    rc = jpdfium_rust_svg_to_rgba(reinterpret_cast<const uint8_t*>(svg), std::strlen(svg), 0, 0,
                                  &out, &outLen, nullptr, nullptr);
    CHECK(rc == JPDFIUM_OK && out != nullptr && outLen == 16, "svg_to_rgba null dimensions");
    jpdfium_rust_free(out);

    out = nullptr;
    outLen = 0;
    const char* badSvg = "<not-svg";
    rc = jpdfium_rust_svg_to_rgba(reinterpret_cast<const uint8_t*>(badSvg), std::strlen(badSvg), 0,
                                  0, &out, &outLen, nullptr, nullptr);
    CHECK(rc != JPDFIUM_OK, "svg_to_rgba rejects malformed SVG");
    CHECK(out == nullptr && outLen == 0, "svg_to_rgba clears outputs on failure");

    out = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    outLen = 99;
    outW = 99;
    outH = 99;
    rc = jpdfium_rust_svg_to_rgba(reinterpret_cast<const uint8_t*>(badSvg), std::strlen(badSvg), 0,
                                  0, &out, &outLen, &outW, &outH);
    CHECK(rc != JPDFIUM_OK && out == nullptr && outLen == 0 && outW == 0 && outH == 0,
          "svg_to_rgba clears all outputs including dimensions");
}

bool readFont(std::vector<uint8_t>& font) {
    std::ifstream in(JPDFIUM_TEST_FONT_PATH, std::ios::binary);
    if (!in) {
        std::fprintf(stderr, "rust_abi_test: font not readable at %s\n", JPDFIUM_TEST_FONT_PATH);
        return false;
    }
    font.assign(std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>());
    return !font.empty();
}

void checkFontShapingAndSubsetting() {
    std::vector<uint8_t> font;
    if (!readFont(font)) {
        CHECK(false, "font fixture readable");
        return;
    }
    const int64_t fontLen = static_cast<int64_t>(font.size());
    const char* text = "Hello";

    int32_t rc = JPDFIUM_OK;
    char* shapedJson = jpdfium_rust_text_shape(font.data(), fontLen, text, 12.0f);
    CHECK(shapedJson != nullptr, "rust text_shape returns JSON");
    if (shapedJson != nullptr) {
        CHECK(shapedJson[0] == '[', "rust text_shape JSON array");
        CHECK(std::strstr(shapedJson, "\"g\":") != nullptr, "rust text_shape glyph records");
    }
    jpdfium_free_string(shapedJson);

    jpdfium_shaped_glyph* glyphs = nullptr;
    int32_t glyphCount = 0;
    rc = jpdfium_rust_text_shape_packed(font.data(), fontLen, text, 12.0f, &glyphs, &glyphCount);
    CHECK(rc == JPDFIUM_OK && glyphs != nullptr && glyphCount > 0,
          "rust text_shape_packed returns glyphs");
    if (rc == JPDFIUM_OK && glyphs != nullptr && glyphCount > 0) {
        CHECK(glyphs[0].cluster == 0, "first glyph starts at cluster zero");
        for (int32_t i = 0; i < glyphCount; ++i) {
            CHECK(glyphs[i].glyph >= 0, "shaped glyph id non-negative");
        }
    }
    jpdfium_free_buffer(reinterpret_cast<uint8_t*>(glyphs));

    const uint32_t codepoints[5] = {'H', 'e', 'l', 'l', 'o'};
    int32_t clusters[5] = {-1, -1, -1, -1, -1};
    int32_t clusterCount =
        jpdfium_rust_shape_clusters(font.data(), fontLen, codepoints, 5, clusters, 5);
    CHECK(clusterCount == 5, "rust shape_clusters returns count");
    if (clusterCount == 5) {
        CHECK(clusters[0] == 0, "shape_clusters starts at zero");
        for (int i = 0; i < 5; ++i) {
            CHECK(clusters[i] >= 0 && clusters[i] < 5, "shape_clusters slot bounds");
        }
    }
    int32_t tooSmall[3] = {};
    CHECK(jpdfium_rust_shape_clusters(font.data(), fontLen, codepoints, 5, tooSmall, 3) < 0,
          "shape_clusters rejects short capacity");

    void* session = jpdfium_rust_shape_session_create(font.data(), fontLen);
    CHECK(session != nullptr, "shape_session_create succeeds");
    if (session != nullptr) {
        int32_t sessionClusters[5] = {-1, -1, -1, -1, -1};
        const int32_t sessionCount =
            jpdfium_rust_shape_session_clusters(session, codepoints, 5, sessionClusters, 5);
        CHECK(sessionCount == 5, "shape_session_clusters returns count");
        if (sessionCount == 5) {
            for (int i = 0; i < 5; ++i) {
                CHECK(sessionClusters[i] == clusters[i], "session clusters match stateless");
            }
        }
        jpdfium_rust_shape_session_destroy(session);
    }

    uint8_t* subset = nullptr;
    int64_t subsetLen = 0;
    rc = jpdfium_rust_font_subset(font.data(), fontLen, codepoints, 1, 0, &subset, &subsetLen);
    CHECK(rc == JPDFIUM_OK && subset != nullptr && subsetLen > 0, "rust font_subset succeeds");
    if (rc == JPDFIUM_OK && subset != nullptr && subsetLen > 0) {
        CHECK(subset[0] == 0x00 && subset[1] == 0x01 && subset[2] == 0x00 && subset[3] == 0x00,
              "font_subset produces sfnt header");
    }
    jpdfium_free_buffer(subset);

    const uint32_t glyphIds[1] = {1};
    const uint32_t unicodes[1] = {'A'};
    subset = nullptr;
    subsetLen = 0;
    rc = jpdfium_rust_font_subset_glyphs(font.data(), fontLen, glyphIds, 1, unicodes, 1, &subset,
                                         &subsetLen);
    CHECK(rc == JPDFIUM_OK && subset != nullptr && subsetLen > 0,
          "rust font_subset_glyphs succeeds");
    jpdfium_free_buffer(subset);

    subset = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    subsetLen = 99;
    rc = jpdfium_rust_font_subset(nullptr, 0, nullptr, 0, 0, &subset, &subsetLen);
    CHECK(rc != JPDFIUM_OK && subset == nullptr && subsetLen == 0,
          "rust font_subset clears outputs on invalid input");
    subset = reinterpret_cast<uint8_t*>(static_cast<uintptr_t>(0x1234));
    subsetLen = 99;
    rc = jpdfium_rust_font_subset_glyphs(nullptr, 0, nullptr, 1, nullptr, 0, &subset, &subsetLen);
    CHECK(rc != JPDFIUM_OK && subset == nullptr && subsetLen == 0,
          "rust font_subset_glyphs clears outputs on invalid input");
}

}  // namespace

int main() {
    if (jpdfium_init() != JPDFIUM_OK) {
        std::fprintf(stderr, "rust_abi_test: init failed\n");
        return 1;
    }
    if (jpdfium_has_rust() == 0) {
        std::puts("rust_abi_test: SKIP (bridge built without Rust)");
        jpdfium_destroy();
        return 0;
    }
    checkDocumentCodecs();
    checkPixelResizeAndUnpack();
    checkImageEncoders();
    checkSvgRasterizer();
    checkFontShapingAndSubsetting();
    jpdfium_destroy();
    if (g_failures != 0) {
        std::fprintf(stderr, "rust_abi_test: %d failure(s) in %lld checks\n", g_failures, g_checks);
        return 1;
    }
    std::printf("rust_abi_test: PASS (%lld checks)\n", g_checks);
    return 0;
}
