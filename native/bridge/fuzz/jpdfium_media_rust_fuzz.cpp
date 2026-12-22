// jpdfium_media_rust_fuzz - libFuzzer harness for Rust media and pixel codecs.
//
// Covers untrusted-input boundaries exported from jpdfium_rust.h that have no
// PDF wrapper:
//   - SVG/XML/CSS parsing and rasterization (jpdfium_rust_svg_to_rgba)
//   - PNG decoding and lossless optimization (jpdfium_rust_compress_png)
//   - SIMD pixel resize and sample unpacking
//   - baseline/progressive JPEG, CMYK JPEG, CCITT G4, and JBIG2 encoders

#include <cstddef>
#include <cstdint>
#include <vector>

#include "jpdfium_fuzz_common.h"
#include "jpdfium_rust.h"

namespace {

constexpr size_t kMaxInputSize = 512 * 1024;
constexpr size_t kMaxSvgBytes = 64 * 1024;
constexpr size_t kMaxPngBytes = 256 * 1024;

using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::freeRustBuffer;

bool looksLikeSvg(const uint8_t* data, size_t size) {
    for (size_t i = 0; i < size && i < 64; ++i) {
        if (data[i] == '<') return true;
        if (data[i] != ' ' && data[i] != '\t' && data[i] != '\r' && data[i] != '\n') {
            return false;
        }
    }
    return false;
}

bool looksLikePng(const uint8_t* data, size_t size) {
    static constexpr uint8_t kPngSig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    if (size < 8) return false;
    for (size_t i = 0; i < 8; ++i) {
        if (data[i] != kPngSig[i]) return false;
    }
    return true;
}

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size == 0 || size > kMaxInputSize) return 0;
    const auto hp = deriveHashPair(data, size);

    // 1. SVG parse + rasterize (bounded box prevents crafted huge viewBoxes from
    //    spending campaign budget on 1 GiB allocations; one mode passes 0x0 to
    //    verify natural-dimension guards).
    if (size <= kMaxSvgBytes && (looksLikeSvg(data, size) || (hp.a & 0x03) == 0)) {
        const int32_t box = (hp.a & 0x04) ? 0 : static_cast<int32_t>(16 + ((hp.a >> 3) % 113));
        uint8_t* rgba = nullptr;
        int64_t rgbaLen = 0;
        int32_t outW = 0;
        int32_t outH = 0;
        if (jpdfium_rust_svg_to_rgba(data, static_cast<int64_t>(size), box, box, &rgba, &rgbaLen,
                                     &outW, &outH) == JPDFIUM_OK) {
            if (!rgba || outW <= 0 || outH <= 0 ||
                rgbaLen != static_cast<int64_t>(outW) * static_cast<int64_t>(outH) * 4) {
                abort();
            }
            if (box > 0 && (outW > box || outH > box)) abort();
            freeRustBuffer(rgba);
        }
    }

    // 2. PNG decode + lossless re-encode (preset 0..2 keeps per-input latency fast).
    if (size <= kMaxPngBytes && (looksLikePng(data, size) || (hp.a & 0x03) == 1)) {
        uint8_t* out = nullptr;
        int64_t outLen = 0;
        const int32_t level = static_cast<int32_t>((hp.a >> 8) % 3);
        if (jpdfium_rust_compress_png(data, static_cast<int64_t>(size), &out, &outLen, level) ==
            JPDFIUM_OK) {
            static constexpr uint8_t kPngSig[8] = {0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
            if (!out || outLen < 8 || static_cast<size_t>(outLen) >= size) abort();
            for (int i = 0; i < 8; ++i) {
                if (out[i] != kPngSig[i]) abort();
            }
            freeRustBuffer(out);
        }
    }

    // 3. Pixel resize, unpack, and image/bi-level encoders over bounded geometry.
    if (size >= 4) {
        const int32_t w = 1 + static_cast<int32_t>(hp.b % 16);
        const int32_t h = 1 + static_cast<int32_t>((hp.b >> 4) % 16);
        const int32_t dstW = 1 + static_cast<int32_t>((hp.b >> 8) % 24);
        const int32_t dstH = 1 + static_cast<int32_t>((hp.b >> 13) % 24);
        static constexpr int32_t kComps[] = {1, 3, 4};
        const int32_t comps = kComps[(hp.b >> 18) % 3];
        const int64_t needed = static_cast<int64_t>(w) * h * comps;

        if (needed <= static_cast<int64_t>(size)) {
            uint8_t* out = nullptr;
            int64_t outLen = 0;
            if (jpdfium_rust_resize_pixels(data, needed, w, h, comps, dstW, dstH, &out, &outLen) ==
                JPDFIUM_OK) {
                if (!out || outLen != static_cast<int64_t>(dstW) * dstH * comps) abort();
                freeRustBuffer(out);
            }

            if (comps == 1 || comps == 3) {
                const int32_t quality = 1 + static_cast<int32_t>((hp.b >> 20) % 100);
                const int32_t progressive = static_cast<int32_t>((hp.b >> 27) & 1);
                out = nullptr;
                outLen = 0;
                if (jpdfium_rust_encode_jpeg_ex(data, needed, w, h, comps, quality, progressive,
                                                &out, &outLen) == JPDFIUM_OK) {
                    if (!out || outLen < 4 || out[0] != 0xFF || out[1] != 0xD8 ||
                        out[outLen - 2] != 0xFF || out[outLen - 1] != 0xD9) {
                        abort();
                    }
                    freeRustBuffer(out);
                }
            }
            if (comps == 4) {
                const int32_t quality = 1 + static_cast<int32_t>((hp.b >> 20) % 100);
                out = nullptr;
                outLen = 0;
                if (jpdfium_rust_encode_cmyk_jpeg(data, needed, w, h, quality, &out, &outLen) ==
                    JPDFIUM_OK) {
                    if (!out || outLen < 4 || out[0] != 0xFF || out[1] != 0xD8 ||
                        out[outLen - 2] != 0xFF || out[outLen - 1] != 0xD9) {
                        abort();
                    }
                    freeRustBuffer(out);
                }
            }
        }

        // Unpack samples into opaque ARGB u32 destination buffer.
        const int32_t fmt = 1 + static_cast<int32_t>((hp.b >> 28) % 5);  // 1..5
        const int32_t srcBpp = (fmt == 1) ? 1 : (fmt == 2 || fmt == 4) ? 3 : 4;
        const int64_t stride = static_cast<int64_t>(w) * srcBpp;
        if (stride * h <= static_cast<int64_t>(size)) {
            std::vector<uint32_t> argb(static_cast<size_t>(w) * static_cast<size_t>(h));
            (void)jpdfium_rust_unpack_pixels(data, w, h, stride, fmt, argb.data(),
                                             static_cast<int64_t>(argb.size()));
        }

        // 1-bit bi-level encoders (CCITT Group 4 and JBIG2 page/globals).
        const int64_t rowBytes = (static_cast<int64_t>(w) + 7) / 8;
        const int64_t bitsNeeded = rowBytes * h;
        if (bitsNeeded <= static_cast<int64_t>(size)) {
            const int32_t invert = static_cast<int32_t>((hp.b >> 31) & 1);
            uint8_t* out = nullptr;
            int64_t outLen = 0;
            if (jpdfium_rust_encode_ccitt_g4(data, bitsNeeded, w, h, invert, &out, &outLen) ==
                JPDFIUM_OK) {
                freeRustBuffer(out);
            }
            uint8_t* pageOut = nullptr;
            int64_t pageLen = 0;
            uint8_t* globalsOut = nullptr;
            int64_t globalsLen = 0;
            if (jpdfium_rust_encode_jbig2(data, bitsNeeded, w, h, invert, &pageOut, &pageLen,
                                          &globalsOut, &globalsLen) == JPDFIUM_OK) {
                freeRustBuffer(pageOut);
                freeRustBuffer(globalsOut);
            }
        }
    }

    return 0;
}
