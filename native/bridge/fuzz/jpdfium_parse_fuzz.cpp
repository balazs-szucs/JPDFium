// jpdfium_parse_fuzz - fast parser/render/text/signature target.
//
// jpdfium_fuzz runs repair, zopfli, render, redact and save on every input and
// manages only about 1-3 exec/s. This target focuses on open (including empty
// password fallback), sampled first/last pages, JSON and packed text
// extraction, hash-derived render flags, inspect paths, signature inspection,
// and an optional save/reopen round-trip check.

#include <cstddef>
#include <cstdint>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"

namespace {

constexpr size_t kMaxInputSize = 4 * 1024 * 1024;

using jpdfium_fuzz::checkReopens;
using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::deriveRenderFlags;
using jpdfium_fuzz::DocGuard;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::freeJson;
using jpdfium_fuzz::PageGuard;

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size < 2 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data, size);
    const int32_t selector = static_cast<int32_t>(hp.b & 0xFF);
    const int32_t renderFlags = deriveRenderFlags(hp);

    int64_t docHandle = 0;
    int32_t openRc = jpdfium_doc_open_bytes(data, static_cast<int64_t>(size), &docHandle);
    if (openRc == JPDFIUM_ERR_PASSWORD) {
        openRc = jpdfium_doc_open_bytes_protected(data, static_cast<int64_t>(size), "", &docHandle);
    }
    if (openRc != JPDFIUM_OK) return 0;
    DocGuard doc(docHandle);

    int32_t count = 0;
    if (jpdfium_doc_page_count(doc.handle, &count) == JPDFIUM_OK && count > 0) {
        // Sample the first and last page.
        const int32_t sample[2] = {0, count - 1};
        for (int32_t idx : sample) {
            int64_t pageHandle = 0;
            if (jpdfium_page_open(doc.handle, idx, &pageHandle) == JPDFIUM_OK) {
                PageGuard page(pageHandle);
                char* json = nullptr;
                if (jpdfium_text_get_chars(page.handle, &json) == JPDFIUM_OK) freeJson(json);

                if (selector & 0x01) {
                    json = nullptr;
                    if (jpdfium_text_get_char_positions(page.handle, &json) == JPDFIUM_OK) {
                        freeJson(json);
                    }
                }
                if (selector & 0x02) {
                    uint8_t* packed = nullptr;
                    int64_t packedLen = 0;
                    if (jpdfium_text_get_chars_packed(page.handle, &packed, &packedLen) ==
                        JPDFIUM_OK) {
                        freeBuffer(packed);
                    }
                }
                if (selector & 0x04) {
                    uint8_t* rgba = nullptr;
                    int32_t w = 0, h = 0;
                    if (jpdfium_render_page_flags(page.handle, 36, renderFlags, &rgba, &w, &h) ==
                        JPDFIUM_OK) {
                        freeBuffer(rgba);
                    }
                }
            }
            if (idx == count - 1) break;  // 1-page documents: open once only
        }

        if (selector & 0x08) {
            // A saved document that cannot be re-opened is a corruption
            // finding even without a crash.
            uint8_t* out = nullptr;
            int64_t outLen = 0;
            if (jpdfium_doc_save_bytes(doc.handle, &out, &outLen) == JPDFIUM_OK) {
                checkReopens(out, outLen);
                freeBuffer(out);
            }
        }
        if (selector & 0x40) {
            int32_t sigCount = 0;
            if (jpdfium_signature_count(doc.handle, &sigCount) == JPDFIUM_OK && sigCount > 0) {
                char* json = nullptr;
                if (jpdfium_signature_info(doc.handle, 0, &json) == JPDFIUM_OK) freeJson(json);
            }
        }
    }

    // Run inspectors even on 0-page/broken documents.
    if (selector & 0x10) {
        char* json = nullptr;
        if (jpdfium_repair_inspect(data, static_cast<int64_t>(size), &json) == JPDFIUM_OK) {
            freeJson(json);
        }
    }
    if (selector & 0x20) {
        char* json = nullptr;
        if (jpdfium_qpdf_inspect(data, static_cast<int64_t>(size), nullptr, &json) == JPDFIUM_OK) {
            freeJson(json);
        }
    }

    return 0;
}
