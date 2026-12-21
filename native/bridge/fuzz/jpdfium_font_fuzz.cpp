// jpdfium_font_fuzz - libFuzzer harness for font parsing, shaping, and subsetting.
//
// Uses a %PDF- prefix gate so raw font programs go straight to FreeType and
// the Rust shaping/subsetting routines while PDF documents go straight to the
// document-level font inventory, ToUnicode/width repair, normalization, and
// font extraction pipeline.

#include <cstddef>
#include <cstdint>
#include <cstring>
#include <random>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"
#include "jpdfium_rust.h"

extern "C" size_t LLVMFuzzerMutate(uint8_t* Data, size_t Size, size_t MaxSize);

namespace {

constexpr size_t kMaxInputSize = 8 * 1024 * 1024;

using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::DocGuard;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::freeJson;
using jpdfium_fuzz::freeRustBuffer;
using jpdfium_fuzz::isPdfPrefix;
using jpdfium_fuzz::PageGuard;

void fuzzFontProgram(const uint8_t* data, size_t size, jpdfium_fuzz::HashPair hp) {
    char* json = nullptr;
    jpdfium_font_classify(data, static_cast<int64_t>(size), &json);
    freeJson(json);

    const int32_t codepoints[] = {0x20, 0x41, 0x7F, 0x20AC, 0x1F600};
    uint8_t covered[sizeof(codepoints) / sizeof(codepoints[0])] = {};
    jpdfium_font_covers_text(data, static_cast<int64_t>(size), codepoints,
                             static_cast<int32_t>(sizeof(codepoints) / sizeof(codepoints[0])),
                             covered);

    json = nullptr;
    jpdfium_text_shape(data, static_cast<int64_t>(size), "Affi\xd8\xa7\xd9\x84", 12.0f, &json);
    freeJson(json);

    void* packed = nullptr;
    int32_t glyphCount = 0;
    if (jpdfium_text_shape_packed(data, static_cast<int64_t>(size), "Hello", 12.0f, &packed,
                                  &glyphCount) == JPDFIUM_OK) {
        freeBuffer(static_cast<uint8_t*>(packed));
    }

    const uint32_t u32Run[] = {0x41, 0x66, 0x69, 0x0627, 0x0644, 0x0301};
    int32_t clusters[6] = {};
    (void)jpdfium_rust_shape_clusters(data, static_cast<int64_t>(size), u32Run, 6, clusters, 6);

    if (void* session = jpdfium_rust_shape_session_create(data, static_cast<int64_t>(size))) {
        (void)jpdfium_rust_shape_session_clusters(session, u32Run, 6, clusters, 6);
        jpdfium_rust_shape_session_destroy(session);
    }

    const uint32_t subset[] = {0x41, 0x42, 0x20};
    uint8_t* output = nullptr;
    int64_t outputLen = 0;
    if (jpdfium_font_subset(data, static_cast<int64_t>(size), subset, 3, (hp.b & 1) ? 1 : 0,
                            &output, &outputLen) == JPDFIUM_OK) {
        freeRustBuffer(output);
    }

    const uint32_t glyphs[] = {0, 1, 2, 3};
    const uint32_t unicodes[] = {0, 0x41, 0x42, 0x20};
    output = nullptr;
    outputLen = 0;
    if (jpdfium_rust_font_subset_glyphs(data, static_cast<int64_t>(size), glyphs, 4, unicodes, 4,
                                        &output, &outputLen) == JPDFIUM_OK) {
        freeRustBuffer(output);
    }
}

uint32_t readBE32(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) | (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) | static_cast<uint32_t>(p[3]);
}

void writeBE32(uint8_t* p, uint32_t v) {
    p[0] = static_cast<uint8_t>((v >> 24) & 0xFFu);
    p[1] = static_cast<uint8_t>((v >> 16) & 0xFFu);
    p[2] = static_cast<uint8_t>((v >> 8) & 0xFFu);
    p[3] = static_cast<uint8_t>(v & 0xFFu);
}

uint32_t calcSfntChecksum(const uint8_t* data, size_t len) {
    uint32_t sum = 0;
    size_t i = 0;
    for (; i + 4 <= len; i += 4) sum += readBE32(data + i);
    if (i < len) {
        uint8_t tail[4] = {0, 0, 0, 0};
        std::memcpy(tail, data + i, len - i);
        sum += readBE32(tail);
    }
    return sum;
}

// Recompute SFNT table checksums and head.checkSumAdjustment so mutated TTF/OTF
// fonts pass table-integrity gates and reach glyf/cmap/GSUB/GPOS parsers.
// Zero head.checkSumAdjustment before summing head itself, per OpenType spec.
void fixSfntChecksums(uint8_t* data, size_t size) {
    if (size < 12) return;
    const uint16_t numTables =
        static_cast<uint16_t>((static_cast<uint16_t>(data[4]) << 8) | data[5]);
    if (numTables > 256 || size < 12 + static_cast<size_t>(numTables) * 16) return;
    size_t headOff = 0;
    size_t headLen = 0;
    for (uint16_t i = 0; i < numTables; ++i) {
        const size_t rec = 12 + static_cast<size_t>(i) * 16;
        const uint32_t off = readBE32(data + rec + 8);
        const uint32_t len = readBE32(data + rec + 12);
        if (off > size || len > size - off) continue;
        if (std::memcmp(data + rec, "head", 4) == 0 && len >= 12) {
            headOff = off;
            headLen = len;
            writeBE32(data + headOff + 8, 0);
        }
        writeBE32(data + rec + 4, calcSfntChecksum(data + off, len));
    }
    if (headOff != 0 && headLen >= 12) {
        writeBE32(data + headOff + 8, 0xB1B0AFBAu - calcSfntChecksum(data, size));
    }
}

}  // namespace

extern "C" size_t LLVMFuzzerCustomMutator(uint8_t* Data, size_t Size, size_t MaxSize,
                                          unsigned int Seed) {
    const size_t next = LLVMFuzzerMutate(Data, Size, MaxSize);
    std::mt19937 rng(Seed);
    // Keep a 15% skip-fixup budget so bad-checksum error paths stay covered.
    if (next >= 12 && !isPdfPrefix(Data, next) && (rng() % 20u) >= 3u) {
        fixSfntChecksums(Data, next);
    }
    return next;
}

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size == 0 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data, size);

    if (!isPdfPrefix(data, size)) {
        fuzzFontProgram(data, size, hp);
        return 0;
    }

    // Document-level font pipeline (PDF inputs only).
    char* invJson = nullptr;
    if (jpdfium_qpdf_inspect_fonts(data, static_cast<int64_t>(size), &invJson) == JPDFIUM_OK) {
        freeJson(invJson);
    }

    int64_t docHandle = 0;
    if (jpdfium_doc_open_bytes(data, static_cast<int64_t>(size), &docHandle) != JPDFIUM_OK) {
        return 0;
    }
    DocGuard doc(docHandle);

    int32_t count = 0;
    if (jpdfium_doc_page_count(doc.handle, &count) == JPDFIUM_OK && count > 0) {
        const int32_t pageIndex = static_cast<int32_t>(hp.a % static_cast<uint64_t>(count));
        const uint32_t selector = static_cast<uint32_t>(hp.b & 0x0F);
        int32_t fixed = 0;
        if (selector & 0x01) (void)jpdfium_font_fix_tounicode(doc.handle, pageIndex, &fixed);
        if (selector & 0x02) (void)jpdfium_font_repair_widths(doc.handle, pageIndex, &fixed);
        if (selector & 0x04) {
            char* fjson = nullptr;
            if (jpdfium_font_normalize_page(doc.handle, pageIndex, &fjson) == JPDFIUM_OK) {
                freeJson(fjson);
            }
        }
        int64_t pageHandle = 0;
        if (jpdfium_page_open(doc.handle, pageIndex, &pageHandle) == JPDFIUM_OK) {
            PageGuard page(pageHandle);
            for (int32_t fontIdx = 0; fontIdx < 4; ++fontIdx) {
                uint8_t* fontData = nullptr;
                int64_t fontLen = 0;
                if (jpdfium_font_get_data(page.handle, fontIdx, &fontData, &fontLen) !=
                    JPDFIUM_OK) {
                    break;
                }
                if (fontData && fontLen > 0) {
                    fuzzFontProgram(fontData, static_cast<size_t>(fontLen), hp);
                }
                freeBuffer(fontData);
            }
        }
    }

    return 0;
}
