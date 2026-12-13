package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.PdfPageReorder;
import stirling.software.jpdfium.doc.PdfPageSplitter;
import stirling.software.jpdfium.doc.PdfPosterizer;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PdfiumRuntime;
import stirling.software.jpdfium.redact.pii.XmpRedactor;

/**
 * Shared native page-load cache behind {@link PdfDocument#page(int)}:
 * repeated opens of one index reuse a single {@code FPDF_LoadPage} while
 * every facade keeps its own close lifecycle, and structural remapping
 * (reorder, handle replacement) never serves a stale or wrong page.
 */
class PdfPageCacheTest {

    /** In-code synth PDF: {@code pages} pages, each showing its own index. */
    private static byte[] synthPages(int pages) throws Exception {
        try (PDDocument pd = new PDDocument()) {
            var font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage();
                pd.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(pd, page)) {
                    cs.beginText();
                    cs.setFont(font, 12);
                    cs.showText("Page " + i + " fd183 synth");
                    cs.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pd.save(out);
            return out.toByteArray();
        }
    }

    private static void requireNative() {
        assumeTrue(NativeRuntime.isFull(), "page cache requires real native library");
    }

    // Repeat opens: distinct facades, equal, one shared native load.
    @Test
    void repeatedOpenSharesOneNativeLoad() throws Exception {
        requireNative();
        try (PdfDocument doc = PdfDocument.open(synthPages(500))) {
            PdfPage first = doc.page(100);
            PdfPage second = doc.page(100);
            assertNotSame(first, second);
            assertEquals(first, second, "facades over one shared load must be equal");
            assertEquals(first.hashCode(), second.hashCode());
            assertEquals(first.rawHandleForRead().address(), second.rawHandleForRead().address(),
                    "repeat opens must share the native page, not reload it");
            assertEquals(first.nativeHandle(), second.nativeHandle());
            assertTrue(first.extractText().contains("Page 100"));
            assertTrue(second.extractText().contains("Page 100"));
            first.close();
            second.close();
        }
    }

    // Close-one control: the closing facade dies, its sibling keeps working,
    // and a later re-open reuses the retained load.
    @Test
    void closingOneFacadeLeavesSiblingUsable() throws Exception {
        requireNative();
        try (PdfDocument doc = PdfDocument.open(synthPages(500))) {
            PdfPage closing = doc.page(100);
            PdfPage sibling = doc.page(100);
            closing.close();
            assertThrows(IllegalStateException.class, closing::size);
            assertTrue(closing.isClosed());
            assertDoesNotThrow(sibling::size);
            assertTrue(sibling.extractText().contains("Page 100"));
            sibling.close();
            PdfPage reopened = doc.page(100);
            assertEquals(sibling, reopened, "idle load is retained for reuse");
            assertDoesNotThrow(reopened::size);
            reopened.close();
            // Double close of any facade stays harmless.
            assertDoesNotThrow(reopened::close);
            assertDoesNotThrow(closing::close);
        }
    }

    // Interleaved indices: each index keeps its own load and content.
    @Test
    void interleavedIndicesStayDistinct() throws Exception {
        requireNative();
        try (PdfDocument doc = PdfDocument.open(synthPages(500))) {
            PdfPage p100 = doc.page(100);
            PdfPage p101 = doc.page(101);
            PdfPage p100again = doc.page(100);
            assertNotEquals(p100, p101);
            assertEquals(p100, p100again);
            assertTrue(p100.extractText().contains("Page 100"));
            assertTrue(p101.extractText().contains("Page 101"));
            p100.close();
            p100again.close();
            assertDoesNotThrow(p101::size);
            assertTrue(p101.extractText().contains("Page 101"));
            p101.close();
        }
    }

    // Structural remap control: after a same-document reorder, page(0) must
    // serve the page now at index 0, never the cached load from before.
    @Test
    void reorderInvalidatesCachedIndices() throws Exception {
        requireNative();
        try (PdfDocument doc = PdfDocument.open(synthPages(4))) {
            PdfPage before;
            try (PdfPage p = doc.page(0)) {
                assertTrue(p.extractText().contains("Page 0"));
                before = p;
            }
            PdfPageReorder.reverse(doc);
            try (PdfPage p = doc.page(0)) {
                assertNotEquals(before, p, "reversed index 0 is a different page load");
                assertTrue(p.extractText().contains("Page 3"),
                        "page(0) after reverse must be the former last page, got: " + p.extractText());
            }
            try (PdfPage p = doc.page(3)) {
                assertTrue(p.extractText().contains("Page 0"));
            }
        }
    }

    // Split control: split2Up inserts copies and deletes originals mid-loop,
    // remapping indices under cached loads; later pages must still serve the
    // page now at their index, never an earlier page's retained load.
    @Test
    void split2UpRemappingServesCorrectPages() throws Exception {
        requireNative();
        try (PdfDocument doc = PdfDocument.open(synthPages(2))) {
            // Warm the cache for index 2's future occupant region.
            try (PdfPage p = doc.page(0)) {
                assertTrue(p.extractText().contains("Page 0"));
            }
            int split = PdfPageSplitter.split2Up(doc, false, true);
            assertEquals(2, split);
            assertEquals(4, doc.pageCount());
            try (PdfPage p = doc.page(0)) {
                assertTrue(p.extractText().contains("Page 0"), "left half of page 0: " + p.extractText());
            }
            try (PdfPage p = doc.page(2)) {
                assertTrue(p.extractText().contains("Page 1"),
                        "index 2 after splitting must be page 1's left half: " + p.extractText());
            }
        }
    }

    // Posterize control: tiles are appended and originals deleted; a cached
    // load for the original page must not be served for a tile index.
    @Test
    void posterizeInvalidatesCachedIndices() throws Exception {
        requireNative();
        try (PdfDocument doc = PdfDocument.open(synthPages(1))) {
            try (PdfPage p = doc.page(0)) {
                assertTrue(p.extractText().contains("Page 0"));
            }
            PdfPosterizer.posterize(doc, 2, 2, 0f);
            assertEquals(4, doc.pageCount());
            try (PdfPage p = doc.page(3)) {
                assertTrue(p.extractText().contains("Page 0"));
            }
        }
    }

    // Epoch control: handle-replacing structural work invalidates held
    // facades and drains the cache; a fresh open serves the new generation.
    @Test
    void structuralEpochInvalidationStillWorks() throws Exception {
        requireNative();
        try (PdfDocument doc = PdfDocument.open(synthPages(4))) {
            PdfPage held = doc.page(0);
            assertDoesNotThrow(held::size);
            XmpRedactor.stripAll(doc);
            assertThrows(IllegalStateException.class, held::size);
            assertDoesNotThrow(held::close);
            try (PdfPage fresh = doc.page(0)) {
                assertNotEquals(held, fresh);
                assertDoesNotThrow(fresh::size);
            }
        }
    }

    // Retention control: an idle cached load is retired at document close,
    // so live-page accounting returns to baseline.
    @Test
    void documentCloseRetiresCachedLoads() throws Exception {
        requireNative();
        var baseline = PdfiumRuntime.liveResources();
        PdfDocument doc = PdfDocument.open(synthPages(500));
        PdfPage page = doc.page(100);
        page.close();
        assertEquals(baseline.pages() + 1, PdfiumRuntime.liveResources().pages(),
                "idle shared load is retained while the document is open");
        doc.close();
        assertEquals(baseline.pages(), PdfiumRuntime.liveResources().pages(),
                "document close must retire retained page loads");
        assertEquals(baseline.documents(), PdfiumRuntime.liveResources().documents());
    }
}
