// jpdfium_stream_fuzz - libFuzzer harness for Brotli and ICC stream parsers.
//
// Exercises all ICC expected-component modes (0/1/3/4), validates generated
// replacement profiles, and feeds mutated ICC profiles into output-intent
// injection on a minimal PDF.

#include <cstddef>
#include <cstdint>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"

namespace {

constexpr size_t kMaxInputSize = 8 * 1024 * 1024;
constexpr size_t kMaxIccOutputIntentSize = 256 * 1024;

static constexpr char kMinimalPdf[] =
    "%PDF-1.4\n"
    "1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n"
    "2 0 obj<</Type/Pages/Count 1/Kids[3 0 R]>>endobj\n"
    "3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 64 64]>>endobj\n"
    "xref\n0 4\n0000000000 65535 f \n0000000009 00000 n \n"
    "0000000052 00000 n \n0000000101 00000 n \n"
    "trailer<</Size 4/Root 1 0 R>>\nstartxref\n162\n%%EOF\n";

using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::freeJson;

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size == 0 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data, size);

    uint8_t* output = nullptr;
    int64_t outputLen = 0;
    jpdfium_brotli_decode(data, static_cast<int64_t>(size), &output, &outputLen);
    freeBuffer(output);

    output = nullptr;
    outputLen = 0;
    jpdfium_brotli_to_flate(data, static_cast<int64_t>(size), &output, &outputLen);
    freeBuffer(output);

    static constexpr int32_t kExpectedComps[] = {0, 1, 3, 4};
    const int32_t expectedComps = kExpectedComps[hp.a % 4];
    char* json = nullptr;
    jpdfium_validate_icc_profile(data, static_cast<int64_t>(size), expectedComps, &json);
    freeJson(json);

    // Exercise qpdf output-intent injection with bounded mutated ICC bytes.
    if (size <= kMaxIccOutputIntentSize && (hp.b & 0x01)) {
        output = nullptr;
        outputLen = 0;
        if (jpdfium_color_output_intent_bytes(reinterpret_cast<const uint8_t*>(kMinimalPdf),
                                              static_cast<int64_t>(sizeof(kMinimalPdf) - 1), data,
                                              static_cast<int64_t>(size),
                                              (hp.b & 0x02) ? "GTS_PDFA1" : "GTS_PDFX", "fuzz",
                                              "fuzz", &output, &outputLen) == JPDFIUM_OK) {
            freeBuffer(output);
        }
    }

    return 0;
}
