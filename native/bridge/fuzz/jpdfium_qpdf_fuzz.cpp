// jpdfium_qpdf_fuzz - fast qpdf-focused libFuzzer harness.
//
// Exercises structural writer, linearization, QDF mode, object-stream modes,
// decode levels, image passes, docinfo edits, version rewrite,
// encryption/decryption round-trip, and font inventory without paying PDFium
// rendering or redaction cost per input.

#include <cstddef>
#include <cstdint>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"

namespace {

constexpr size_t kMaxInputSize = 4 * 1024 * 1024;

using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::freeJson;
using jpdfium_fuzz::makeRawWord;

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size < 4 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data, size);

    // Inspect document structure and font inventory (with empty password or none).
    char* json = nullptr;
    if (jpdfium_qpdf_inspect(data, static_cast<int64_t>(size), (hp.a & 1) ? "" : nullptr, &json) ==
        JPDFIUM_OK) {
        freeJson(json);
    }
    json = nullptr;
    if (jpdfium_qpdf_inspect_fonts(data, static_cast<int64_t>(size), &json) == JPDFIUM_OK) {
        freeJson(json);
    }

    // Exercise optimize_ex across linearization, QDF, normalization, resource
    // removal, image passes, objectStreamMode, streamDataMode, decodeLevel.
    static constexpr int32_t kOptimizeMasks[] = {
        JPDFIUM_QPDF_LINEARIZE | JPDFIUM_QPDF_COMPRESS_STREAMS,
        JPDFIUM_QPDF_QDF | JPDFIUM_QPDF_NORMALIZE_CONTENT,
        JPDFIUM_QPDF_REMOVE_UNREFERENCED_RESOURCES | JPDFIUM_QPDF_DEDUPLICATE_IMAGES,
        JPDFIUM_QPDF_RECOMPRESS_FLATE | JPDFIUM_QPDF_OPTIMIZE_IMAGES,
        JPDFIUM_QPDF_CCITT_G4 | JPDFIUM_QPDF_COMPRESS_STREAMS,
        JPDFIUM_QPDF_JBIG2 | JPDFIUM_QPDF_COMPRESS_STREAMS,
        JPDFIUM_QPDF_PRESERVE_UNREFERENCED,
        0,
    };
    const int32_t optFlags = kOptimizeMasks[hp.a % 8];
    const int32_t compressionLevel = 1 + static_cast<int32_t>((hp.a >> 4) % 9);
    const int32_t objectStreamMode = static_cast<int32_t>((hp.a >> 8) % 3);  // 0..2
    const int32_t streamDataMode = static_cast<int32_t>((hp.a >> 10) % 3);   // 0..2
    const int32_t decodeLevel = static_cast<int32_t>((hp.a >> 12) % 4);      // 0..3
    const int32_t jpegQuality = (hp.a & (1ULL << 14)) ? static_cast<int32_t>(30 + (hp.b % 65)) : -1;

    uint8_t* out = nullptr;
    int64_t outLen = 0;
    const int32_t optRc = jpdfium_qpdf_optimize_ex(data, static_cast<int64_t>(size), &out, &outLen,
                                                   optFlags, compressionLevel, objectStreamMode,
                                                   streamDataMode, decodeLevel, jpegQuality);
    if (optRc == JPDFIUM_OK && out && outLen > 0) {
        // Re-inspect the serialized output to catch writer corruption without
        // aborting on parser-strictness differences between qpdf and PDFium.
        char* checkJson = nullptr;
        if (jpdfium_qpdf_inspect(out, outLen, nullptr, &checkJson) == JPDFIUM_OK) {
            freeJson(checkJson);
        }
    }
    freeBuffer(out);

    // Version rewrite transitions across PDF 1.3..2.0.
    if (hp.b & 0x01) {
        static constexpr const char* kVersions[] = {"1.3", "1.4", "1.5", "1.6", "1.7", "2.0"};
        out = nullptr;
        outLen = 0;
        if (jpdfium_qpdf_force_version(data, static_cast<int64_t>(size), kVersions[(hp.b >> 1) % 6],
                                       &out, &outLen) == JPDFIUM_OK) {
            freeBuffer(out);
        }
    }

    // /Info dictionary mutation (set + delete key).
    if (hp.b & 0x10) {
        char val[16];
        makeRawWord(data, size, 3, val, sizeof(val));
        const char* keys[] = {"Title", "Author", "Subject"};
        const char* vals[] = {val, nullptr, "fuzz"};
        out = nullptr;
        outLen = 0;
        if (jpdfium_qpdf_set_docinfo(data, static_cast<int64_t>(size), keys, vals, 3, nullptr, &out,
                                     &outLen) == JPDFIUM_OK) {
            freeBuffer(out);
        }
    }

    // Encrypt/decrypt round-trip across AES-128 and AES-256 permissions.
    if (hp.b & 0x20) {
        const int32_t keyLength = (hp.b & 0x40) ? 256 : 128;
        const int32_t perms =
            static_cast<int32_t>(JPDFIUM_PERM_ALL & static_cast<int32_t>(hp.b >> 8));
        uint8_t* enc = nullptr;
        int64_t encLen = 0;
        if (jpdfium_qpdf_encrypt(data, static_cast<int64_t>(size), "user", "owner", perms,
                                 keyLength, &enc, &encLen) == JPDFIUM_OK) {
            uint8_t* dec = nullptr;
            int64_t decLen = 0;
            const char* pw = (hp.b & 0x80) ? "owner" : "user";
            if (jpdfium_qpdf_decrypt(enc, encLen, pw, &dec, &decLen) == JPDFIUM_OK) {
                freeBuffer(dec);
            }
            freeBuffer(enc);
        }
    }

    return 0;
}
