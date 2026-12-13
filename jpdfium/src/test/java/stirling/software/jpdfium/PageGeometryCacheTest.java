package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.PageBoxes;
import stirling.software.jpdfium.doc.PdfPageEditor;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.transform.PdfPageBoxes;
import stirling.software.jpdfium.transform.PdfPageGeometry;

import java.lang.foreign.MemorySegment;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Repeat page-geometry queries are served from the epoch-stamped snapshot
 * instead of re-querying native per call; box/rotation setters, retained
 * segment mutators, structural invalidation and close drop the cache.
 * No wall-clock assertions: cache hits are proven by same-instance returns
 * and by the document's native-fill counter staying flat.
 */
class PageGeometryCacheTest {

    @Test
    void repeatPageGeometryIsServedFromCacheWithoutNativeRerun() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            try (PdfPage page = doc.page(0)) {
                PageBoxes firstBoxes = page.boxes();
                Rect firstMedia = page.getMediaBox();
                Optional<Rect> firstCrop = page.getCropBox();
                int fillsAfterWarmup = doc.geometrySnapshotFillCount();

                for (int i = 0; i < 50; i++) {
                    assertSame(firstBoxes, page.boxes());
                    assertSame(firstMedia, page.getMediaBox());
                    assertEquals(firstCrop, page.getCropBox());
                    assertEquals(firstBoxes.bleedBox(), page.getBleedBox());
                    assertEquals(firstBoxes.trimBox(), page.getTrimBox());
                    assertEquals(firstBoxes.artBox(), page.getArtBox());
                    assertEquals(0, page.rotation());
                    assertEquals(1.0f, page.getUserUnit(), 0.001f);
                }
                assertEquals(fillsAfterWarmup, doc.geometrySnapshotFillCount(),
                        "repeat geometry getters must not re-query native");
                // Cached values equal a fresh direct segment marshal.
                assertEquals(firstBoxes, PdfPageBoxes.getAll(page.rawHandleForRead()));
            }
        }
    }

    @Test
    void repeatDocGeometryIsServedFromCacheWithoutNativeRerun() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            PageBoxes firstBoxes = doc.getPageBoxes(0);
            assertEquals(0, doc.getPageRotation(0));
            assertEquals(1.0f, doc.getPageUserUnit(0), 0.001f);
            int fillsAfterWarmup = doc.geometrySnapshotFillCount();

            for (int i = 0; i < 50; i++) {
                assertSame(firstBoxes, doc.getPageBoxes(0));
                assertEquals(0, doc.getPageRotation(0));
                assertEquals(1.0f, doc.getPageUserUnit(0), 0.001f);
            }
            assertEquals(fillsAfterWarmup, doc.geometrySnapshotFillCount(),
                    "repeat document geometry getters must not re-query native");
        }
    }

    @Test
    void boxSetterInvalidatesPageAndDocCaches() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            try (PdfPage page = doc.page(0)) {
                PageBoxes beforePage = page.boxes();
                PageBoxes beforeDoc = doc.getPageBoxes(0);
                assertTrue(beforePage.cropBox().isEmpty());

                Rect crop = new Rect(10, 20, 300, 400);
                page.setCropBox(crop);
                assertEquals(crop, page.getCropBox().orElseThrow());
                assertEquals(crop, page.boxes().cropBox().orElseThrow());
                assertEquals(crop, doc.getPageBoxes(0).cropBox().orElseThrow());
                assertNotSame(beforePage, page.boxes());
                assertNotSame(beforeDoc, doc.getPageBoxes(0));

                Rect bleed = new Rect(40, 40, 420, 520);
                Rect trim = new Rect(60, 60, 380, 480);
                Rect art = new Rect(70, 70, 360, 460);
                Rect media = new Rect(0, 0, 700, 900);
                page.setBleedBox(bleed);
                page.setTrimBox(trim);
                page.setArtBox(art);
                page.setMediaBox(media);

                assertEquals(bleed, page.getBleedBox().orElseThrow());
                assertEquals(trim, page.getTrimBox().orElseThrow());
                assertEquals(art, page.getArtBox().orElseThrow());
                assertEquals(media, page.getMediaBox());
                assertEquals(page.boxes(), doc.getPageBoxes(0));

                PageBoxes settled = page.boxes();
                int fills = doc.geometrySnapshotFillCount();
                assertSame(settled, page.boxes());
                assertEquals(fills, doc.geometrySnapshotFillCount());
            }
        }
    }

    @Test
    void rotationSetterViaGeometryInvalidatesCaches() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            try (PdfPage page = doc.page(0)) {
                assertEquals(0, page.rotation());
                assertEquals(0, doc.getPageRotation(0));

                PdfPageGeometry.setRotation(doc, 0, 90);
                assertEquals(1, page.rotation(), "open page handle observes the rotation dict edit");
                assertEquals(90, doc.getPageRotation(0));
                assertEquals(90, PdfPageGeometry.getRotation(doc, 0));

                PdfPageGeometry.setRotation(doc, 0, 0);
                assertEquals(0, page.rotation());
                assertEquals(0, doc.getPageRotation(0));
            }
        }
    }

    @Test
    void retainedSegmentBoxSetterInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            try (PdfPage page = doc.page(0)) {
                assertTrue(page.getCropBox().isEmpty());
                MemorySegment retained = page.rawHandleForRead();
                Rect crop = new Rect(5, 5, 100, 100);
                PdfPageBoxes.setCropBox(retained, crop);
                assertEquals(crop, page.getCropBox().orElseThrow(),
                        "global geometry epoch must drop the page snapshot");
                assertEquals(crop, doc.getPageBoxes(0).cropBox().orElseThrow(),
                        "global geometry epoch must drop the document cache entry");
            }
        }
    }

    @Test
    void retainedSegmentRotationSetterInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            try (PdfPage page = doc.page(0)) {
                assertEquals(0, page.rotation());
                assertEquals(0, doc.getPageRotation(0));
                MemorySegment retained = page.rawHandleForRead();
                PdfPageEditor.setRotation(retained, 2);
                assertEquals(2, page.rotation());
                assertEquals(180, doc.getPageRotation(0));
                PdfPageEditor.setRotation(retained, 0);
                assertEquals(0, page.rotation());
                assertEquals(0, doc.getPageRotation(0));
            }
        }
    }

    @Test
    void cropPageInvalidatesDocCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            assertTrue(doc.getPageBoxes(0).cropBox().isEmpty());
            Rect crop = new Rect(1, 2, 300, 400);
            doc.cropPage(0, crop);
            assertEquals(crop, doc.getPageBoxes(0).cropBox().orElseThrow());
            try (PdfPage page = doc.page(0)) {
                assertEquals(crop, page.getCropBox().orElseThrow());
            }
        }
    }

    @Test
    void closedPageAndDocumentDoNotServeCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(1);
        PdfDocument doc = PdfDocument.open(pdfBytes);
        PdfPage page = doc.page(0);
        page.boxes();
        doc.getPageBoxes(0);
        page.close();
        assertThrows(IllegalStateException.class, page::boxes);
        assertThrows(IllegalStateException.class, page::rotation);
        assertThrows(IllegalStateException.class, page::getUserUnit);
        doc.close();
        assertThrows(IllegalStateException.class, () -> doc.getPageBoxes(0));
        assertThrows(IllegalStateException.class, () -> doc.getPageRotation(0));
        assertThrows(IllegalStateException.class, () -> doc.getPageUserUnit(0));
    }

    @Test
    void docCacheIsBoundedToMostRecentlyUsedPages() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "Page geometry requires real PDFium native library");
        byte[] pdfBytes = SyntheticPdfFactory.createDiverse(18);
        try (PdfDocument doc = PdfDocument.open(pdfBytes)) {
            PageBoxes firstPage0 = doc.getPageBoxes(0);
            PageBoxes lastPage = null;
            for (int i = 1; i < 18; i++) {
                lastPage = doc.getPageBoxes(i);
            }
            int fills = doc.geometrySnapshotFillCount();
            assertSame(lastPage, doc.getPageBoxes(17));
            assertEquals(fills, doc.geometrySnapshotFillCount(), "recently used page must be retained");

            PageBoxes recomputed = doc.getPageBoxes(0);
            assertEquals(firstPage0, recomputed);
            assertNotSame(firstPage0, recomputed);
            assertTrue(doc.geometrySnapshotFillCount() > fills, "evicted page must re-query native");
        }
    }
}
