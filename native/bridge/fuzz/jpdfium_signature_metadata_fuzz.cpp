// jpdfium_signature_metadata_fuzz - libFuzzer harness for security metadata.
//
// Targets previously unfuzzed security-critical read/strip surfaces:
//   - password-protected open (empty, common, and derived passwords)
//   - digital signature count, revision count, info JSON, and ByteRange digests
//     across SHA-1 / SHA-256 / SHA-384 / SHA-512
//   - XMP pattern redaction, /Info strip, full metadata strip, font strip
//   - sanitize report JSON

#include <cstddef>
#include <cstdint>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"

namespace {

constexpr size_t kMaxInputSize = 4 * 1024 * 1024;
constexpr int32_t kMaxSignatures = 16;

using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::DocGuard;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::freeJson;
using jpdfium_fuzz::makeAsciiWord;

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size < 4 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data, size);

    int64_t docHandle = 0;
    int32_t rc = jpdfium_doc_open_bytes(data, static_cast<int64_t>(size), &docHandle);
    if (rc == JPDFIUM_ERR_PASSWORD) {
        char derivedPw[12];
        makeAsciiWord(data, size, 1, derivedPw, sizeof(derivedPw));
        const char* passwords[] = {"", "user", "owner", derivedPw};
        for (const char* pw : passwords) {
            rc = jpdfium_doc_open_bytes_protected(data, static_cast<int64_t>(size), pw, &docHandle);
            if (rc == JPDFIUM_OK) break;
        }
    }
    if (rc != JPDFIUM_OK) return 0;
    DocGuard doc(docHandle);

    // Signature inspection & ByteRange digests across all 4 hash algorithms.
    int32_t sigCount = 0;
    int32_t revCount = 0;
    (void)jpdfium_signature_revision_count(doc.handle, &revCount);
    if (jpdfium_signature_count(doc.handle, &sigCount) == JPDFIUM_OK && sigCount > 0) {
        if (sigCount > kMaxSignatures) sigCount = kMaxSignatures;
        for (int32_t i = 0; i < sigCount; ++i) {
            char* info = nullptr;
            if (jpdfium_signature_info(doc.handle, i, &info) == JPDFIUM_OK) freeJson(info);
            static constexpr int64_t kDigestLens[4] = {20, 32, 48, 64};
            for (int32_t alg = 0; alg < 4; ++alg) {
                uint8_t* digest = nullptr;
                int64_t digestLen = 0;
                if (jpdfium_signature_digest(doc.handle, i, alg, &digest, &digestLen) ==
                    JPDFIUM_OK) {
                    if (!digest || digestLen != kDigestLens[alg]) abort();
                    freeBuffer(digest);
                }
            }
        }
    }

    // XMP metadata redaction (pugixml + qpdf + PCRE2).
    if (hp.a & 0x01) {
        const char* patterns[] = {"[A-Za-z]{2,}", "secret", "email"};
        int32_t fields = 0;
        jpdfium_xmp_redact_patterns(doc.handle, patterns, 3, &fields);
    }

    // Selective /Info strip, full metadata strip, or font resource strip.
    switch (hp.b % 4) {
        case 0: {
            const char* keys[] = {"Author", "Creator", "Producer", "Subject", "Keywords"};
            jpdfium_metadata_strip(doc.handle, keys, 5);
            break;
        }
        case 1:
            jpdfium_metadata_strip_all(doc.handle);
            break;
        case 2: {
            int32_t removed = 0;
            jpdfium_strip_fonts(doc.handle, &removed);
            break;
        }
        default:
            break;
    }

    char* report = nullptr;
    if (jpdfium_doc_sanitize_report(doc.handle, &report) == JPDFIUM_OK) freeJson(report);

    return 0;
}
