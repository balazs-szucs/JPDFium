// jpdfium_codec_fuzz - libFuzzer harness for raw image, JPEG2000, and CMYK JPEG codecs.
//
// Exercises codec decoders directly with hash-derived image format/position
// parameters, plus doc_add_image_page and color_samples_to_cmyk_jpeg.

#include <cstddef>
#include <cstdint>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"

namespace {

constexpr size_t kMaxInputSize = 4 * 1024 * 1024;

using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::DocGuard;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::freeJson;

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size == 0 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data, size);

    // JPEG2000 validation and decode.
    char* json = nullptr;
    jpdfium_validate_jpx_stream(data, static_cast<int64_t>(size), &json);
    freeJson(json);

    uint8_t* pixels = nullptr;
    int64_t pixelsLen = 0;
    int32_t width = 0;
    int32_t height = 0;
    int32_t components = 0;
    jpdfium_jpx_to_raw(data, static_cast<int64_t>(size), &pixels, &pixelsLen, &width, &height,
                       &components);
    freeBuffer(pixels);

    // Image to PDF across format modes (0=auto, 1=PNG, 2=JPEG, 3=raw RGBA) and
    // placement positions (0..8).
    const int32_t imageFormat = static_cast<int32_t>(hp.a % 4);
    const int32_t position = static_cast<int32_t>((hp.a >> 2) % 9);
    int64_t docHandle = 0;
    if (jpdfium_image_to_pdf(data, static_cast<int64_t>(size), 595.0f, 842.0f, 0.0f, position,
                             imageFormat, &docHandle) == JPDFIUM_OK) {
        DocGuard doc(docHandle);
        if (hp.b & 1) {
            jpdfium_doc_add_image_page(doc.handle, data, static_cast<int64_t>(size), 595.0f, 842.0f,
                                       12.0f, position, imageFormat, -1);
        }
    }

    // Exercise Rust CMYK JPEG encoder with bounded dimensions derived from input.
    if (size >= 4) {
        const int32_t comps = (hp.b & 2) ? 3 : 1;
        const int32_t w = 1 + static_cast<int32_t>((hp.b >> 2) % 16);
        const int32_t h = 1 + static_cast<int32_t>((hp.b >> 6) % 16);
        const int32_t quality = 1 + static_cast<int32_t>((hp.b >> 10) % 100);
        const int32_t flags = static_cast<int32_t>((hp.b >> 17) & 1);
        const int64_t needed = static_cast<int64_t>(w) * h * comps;
        if (needed <= static_cast<int64_t>(size)) {
            uint8_t* jpeg = nullptr;
            int64_t jpegLen = 0;
            if (jpdfium_color_samples_to_cmyk_jpeg(data, needed, w, h, comps, quality, flags, &jpeg,
                                                   &jpegLen) == JPDFIUM_OK) {
                freeBuffer(jpeg);
            }
        }
    }

    return 0;
}
