// jpdfium_fuzz - libFuzzer harness for the bridge's untrusted-input boundary.
//
// Fuzzes the call sequences the JVM performs on arbitrary PDF bytes, covering
// the main feature surface at the C bridge:
//   - document open / save (full + incremental) / rebuild_clean
//   - render (hash-derived flags) + text extraction
//   - redaction: region, words, pattern and the mark->commit Object Fission
//     engine (with content removal)
//   - flatten (page + display + doc-wide)
//   - merge / N-up layout (import_n_pages_to_one)
//   - repair: qpdf pipeline, PDFio XRef recovery, Rust/lopdf tolerant rebuild
//   - Rust/zopfli compression (freed with jpdfium_rust_free)
//
// The bridge's input validation (length caps, dimension caps, checked
// allocations) keeps the fuzz loop memory-bounded; ASan/UBSan report any
// violation and libFuzzer fails the run.
//
// Build (Clang only - Apple's system clang lacks the libFuzzer runtime):
//   cmake -DCMAKE_CXX_COMPILER=clang++ -DJPDFIUM_BUILD_FUZZERS=ON \
//         -DJPDFIUM_SANITIZE=address,undefined
//   ./jpdfium_fuzz -max_total_time=120 corpus/
//
// Any crash aborts with a non-zero exit, so the CI job fails.

#include <cstddef>
#include <cstdint>

#include "jpdfium.h"
#include "jpdfium_fuzz_common.h"
#include "jpdfium_rust.h"

namespace {

// Keep fuzz inputs bounded: huge PDFs make save/render too slow to be useful.
constexpr size_t kMaxInputSize = 8 * 1024 * 1024;
// Zopfli is superlinear and can exceed the per-input fuzz timeout on large
// documents. Keep it in the corpus for parser/repair coverage but skip the
// compression pass above this size.
constexpr size_t kMaxCompressInputSize = 64 * 1024;

using jpdfium_fuzz::checkReopens;
using jpdfium_fuzz::deriveHashPair;
using jpdfium_fuzz::deriveRenderFlags;
using jpdfium_fuzz::DocGuard;
using jpdfium_fuzz::ensureInit;
using jpdfium_fuzz::freeBuffer;
using jpdfium_fuzz::freeJson;
using jpdfium_fuzz::freeRustBuffer;
using jpdfium_fuzz::makeRawWord;
using jpdfium_fuzz::PageGuard;

}  // namespace

extern "C" int LLVMFuzzerTestOneInput(const uint8_t* data, size_t size) {
    if (size == 0 || size > kMaxInputSize) return 0;
    ensureInit();
    const auto hp = deriveHashPair(data, size);
    const int32_t renderFlags = deriveRenderFlags(hp);

    // Standalone pipelines over the raw bytes - the repair feature (qpdf,
    // PDFio XRef recovery, Rust/lopdf) and Rust/zopfli compression. The repair
    // functions report success as FIXED/PARTIAL (not JPDFIUM_OK) and still own
    // the output buffer on those paths, so free it whenever it was produced
    // (reset before every call - a failed call leaves the pointer untouched).
    {
        uint8_t* out = nullptr;
        int64_t outLen = 0;
        jpdfium_repair_pdf(data, static_cast<int64_t>(size), &out, &outLen,
                           JPDFIUM_REPAIR_NORMALIZE_XREF | JPDFIUM_REPAIR_FIX_STARTXREF);
        checkReopens(out, outLen);
        freeBuffer(out);

        out = nullptr;
        outLen = 0;
        int32_t pagesRecovered = 0;
        jpdfium_pdfio_try_repair(data, static_cast<int64_t>(size), &out, &outLen, &pagesRecovered);
        checkReopens(out, outLen);
        freeBuffer(out);

        out = nullptr;
        outLen = 0;
        jpdfium_rust_repair_lopdf(data, static_cast<int64_t>(size), &out, &outLen);
        checkReopens(out, outLen);
        freeRustBuffer(out);

        if (size <= kMaxCompressInputSize) {
            out = nullptr;
            outLen = 0;
            jpdfium_rust_compress_pdf(data, static_cast<int64_t>(size), &out, &outLen, 5);
            checkReopens(out, outLen);
            freeRustBuffer(out);
        }
    }

    int64_t docHandle = 0;
    if (jpdfium_doc_open_bytes(data, static_cast<int64_t>(size), &docHandle) != JPDFIUM_OK) {
        return 0;
    }
    DocGuard doc(docHandle);

    // Exercise the pugixml XMP parser through the metadata-redaction entry
    // point so XML/XMP parsing stays reachable from normal PDF inputs.
    {
        const char* patterns[] = {"secret"};
        int32_t fields = 0;
        jpdfium_xmp_redact_patterns(doc.handle, patterns, 1, &fields);
    }

    int32_t count = 0;
    // No page-count ceiling, so large documents still reach render and
    // redact. Page 0 gets the full sequence and the last page gets text.
    if (jpdfium_doc_page_count(doc.handle, &count) == JPDFIUM_OK && count > 0) {
        int64_t pageHandle = 0;
        if (jpdfium_page_open(doc.handle, 0, &pageHandle) == JPDFIUM_OK) {
            PageGuard page(pageHandle);
            uint8_t* rgba = nullptr;
            int32_t w = 0, h = 0;
            if (jpdfium_render_page_flags(page.handle, 36, renderFlags, &rgba, &w, &h) ==
                JPDFIUM_OK) {
                freeBuffer(rgba);
            }

            char* json = nullptr;
            if (jpdfium_text_get_chars(page.handle, &json) == JPDFIUM_OK) freeJson(json);
            if (jpdfium_text_get_char_positions(page.handle, &json) == JPDFIUM_OK) freeJson(json);
            if (jpdfium_text_find(page.handle, "a", &json) == JPDFIUM_OK) freeJson(json);

            // Redaction (Object Fission) with content removal: region, derived
            // words, regex pattern, and the mark->commit two-phase path.
            jpdfium_redact_region(page.handle, 0.0f, 0.0f, 100.0f, 100.0f, 0xFF000000, 1);

            char w0[8], w1[8];
            makeRawWord(data, size, 0, w0, sizeof(w0));
            makeRawWord(data, size, 1, w1, sizeof(w1));
            const char* words[2] = {w0, w1};
            jpdfium_redact_words(page.handle, words, 2, 0xFF000000, 2.0f, 0, 0, 1);
            jpdfium_redact_pattern(page.handle, "[A-Za-z]{1,4}", 0xFF000000, 1);

            int32_t commitCount = 0;
            jpdfium_annot_create_redact(page.handle, 10.0f, 10.0f, 50.0f, 50.0f, 0, nullptr);
            jpdfium_redact_commit(page.handle, 0xFF000000, 1, &commitCount);

            if (hp.b & 0x01) {
                jpdfium_page_flatten_display(page.handle);
            } else {
                jpdfium_page_flatten(page.handle);
            }
        }

        if (count > 1) {
            int64_t lastHandle = 0;
            if (jpdfium_page_open(doc.handle, count - 1, &lastHandle) == JPDFIUM_OK) {
                PageGuard lastPage(lastHandle);
                char* json = nullptr;
                if (jpdfium_text_get_chars(lastPage.handle, &json) == JPDFIUM_OK) freeJson(json);
            }
        }

        // Hash-gated document-wide flatten and rebuild_clean paths.
        if (hp.b & 0x02) jpdfium_doc_flatten_annotations_display(doc.handle);
        if (hp.b & 0x04) jpdfium_doc_rebuild_clean(doc.handle);

        // Merge / N-up layout - imports pages of the same doc into a grid. The
        // bridge takes the raw FPDF_DOCUMENT (the JVM passes it via
        // jpdfium_doc_raw_handle), NOT the bridge's int64 doc handle - passing
        // the handle here is a type confusion that crashes inside PDFium.
        int64_t rawDoc = jpdfium_doc_raw_handle(doc.handle);
        uint8_t* nup = nullptr;
        int64_t nupLen = 0;
        if (rawDoc != 0 &&
            jpdfium_import_n_pages_to_one(reinterpret_cast<void*>(rawDoc), 595.0f, 842.0f, 2, 2,
                                          &nup, &nupLen) == JPDFIUM_OK) {
            checkReopens(nup, nupLen);
            freeBuffer(nup);
        }

        // Crop / auto-crop detection path: bitmap content-bounds scan.
        jpdfium_page_to_image(doc.handle, 0, 72);
    }

    uint8_t* out = nullptr;
    int64_t outLen = 0;
    if (jpdfium_doc_save_bytes(doc.handle, &out, &outLen) == JPDFIUM_OK) {
        checkReopens(out, outLen);
        freeBuffer(out);
    }
    out = nullptr;
    outLen = 0;
    if (jpdfium_doc_save_incremental(doc.handle, &out, &outLen) == JPDFIUM_OK) {
        checkReopens(out, outLen);
        freeBuffer(out);
    }

    return 0;
}
