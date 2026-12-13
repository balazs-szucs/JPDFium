package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import stirling.software.jpdfium.doc.PageContentSummary;
import stirling.software.jpdfium.doc.PageObject;
import stirling.software.jpdfium.doc.PageObjectType;
import stirling.software.jpdfium.doc.PdfPageObjects;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.PageEditBindings;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;

/**
 * The per-page page-object snapshot behind {@link PdfPage#pageObjects()} and
 * {@link PdfPage#contentSummary()}: identical to a fresh native marshal, safe
 * against caller mutation, and invalidated by generation bumps, explicit
 * mutator hooks and native count changes. No wall-clock assertions: cache
 * hits are observed by instance identity.
 */
class PageObjectEnumerationCacheTest {

    private static byte[] synthPdf() throws Exception {
        try (PDDocument doc = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                for (int i = 0; i < 60; i++) {
                    float x = 20f + (i % 20) * 25f;
                    float y = 20f + (i / 20) * 40f;
                    cs.setNonStrokingColor((i % 256) / 255f, ((i * 7) % 256) / 255f, ((i * 13) % 256) / 255f);
                    cs.addRect(x, y, 10f, 20f);
                    cs.fill();
                }
                PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
                for (int i = 0; i < 45; i++) {
                    float x = 20f + (i % 15) * 35f;
                    float y = 700f - (i / 15) * 25f;
                    cs.beginText();
                    cs.setFont(font, 8);
                    cs.newLineAtOffset(x, y);
                    cs.showText("obj-" + i);
                    cs.endText();
                }
            }
            doc.save(out);
            return out.toByteArray();
        }
    }

    @Test
    void repeatedEnumerationMatchesFreshMarshal() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf()); PdfPage page = doc.page(0)) {
            List<PageObject> cached = page.pageObjects();
            assertEquals(105, cached.size());
            assertObjectsEqual(PdfPageObjects.list(page.rawHandleForRead()), cached);

            PageContentSummary summary = page.contentSummary();
            assertEquals(PdfPageObjects.summarize(page.rawHandleForRead()), summary);
            assertEquals(105, summary.totalObjects());

            for (int i = 0; i < 50; i++) {
                assertSame(cached, page.pageObjects());
                assertSame(summary, page.contentSummary());
            }
            assertObjectsEqual(PdfPageObjects.list(page.rawHandleForRead()), page.pageObjects());
        }
    }

    @Test
    void callerMutationCannotPoisonCache() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf()); PdfPage page = doc.page(0)) {
            List<PageObject> cached = page.pageObjects();
            PageObject first = cached.get(0);
            assertThrows(UnsupportedOperationException.class, () -> cached.add(first));
            assertThrows(UnsupportedOperationException.class, () -> cached.remove(0));
            assertThrows(UnsupportedOperationException.class, cached::clear);
            assertThrows(UnsupportedOperationException.class, () -> first.markTags().add("x"));

            float original = first.matrix()[0];
            float[] escaped = first.matrix();
            escaped[0] = original + 999f;
            assertEquals(original, first.matrix()[0]);
            assertEquals(original, page.pageObjects().get(0).matrix()[0]);
            assertSame(cached, page.pageObjects());
        }

        // Construction itself copies its mutable inputs.
        float[] matrix = {1f, 2f, 3f, 4f, 5f, 6f};
        List<String> marks = new ArrayList<>(List.of("P"));
        PageObject built = new PageObject(0, PageObjectType.PATH, new Rect(0, 0, 1, 1), matrix,
                false, 0, 0, 0, 0, 0, 0, 0, 0, 0f, marks, MemorySegment.NULL);
        matrix[0] = 99f;
        marks.add("Span");
        assertEquals(1f, built.matrix()[0]);
        assertEquals(List.of("P"), built.markTags());
        assertThrows(UnsupportedOperationException.class, () -> built.markTags().add("x"));
    }

    @Test
    void typedEditInvalidatesCacheViaGeneration() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf()); PdfPage page = doc.page(0)) {
            List<PageObject> before = page.pageObjects();
            PageContentSummary summaryBefore = page.contentSummary();

            page.setCropBox(new Rect(0, 0, 500, 700));

            List<PageObject> after = page.pageObjects();
            assertNotSame(before, after);
            assertObjectsEqual(PdfPageObjects.list(page.rawHandleForRead()), after);
            assertNotSame(summaryBefore, page.contentSummary());
            assertEquals(PdfPageObjects.summarize(page.rawHandleForRead()), page.contentSummary());
        }
    }

    @Test
    void retainedSegmentInsertInvalidatesCacheViaCount() throws Throwable {
        try (PdfDocument doc = PdfDocument.open(synthPdf()); PdfPage page = doc.page(0)) {
            List<PageObject> before = page.pageObjects();
            MemorySegment raw = page.rawHandleForRead();
            MemorySegment rect = (MemorySegment) PageEditBindings.FPDFPageObj_CreateNewRect
                    .invokeExact(200f, 300f, 25f, 15f);
            PageEditBindings.FPDFPage_InsertObject.invokeExact(raw, rect);
            int generated = (int) PageEditBindings.FPDFPage_GenerateContent.invokeExact(raw);
            assertTrue(generated != 0);

            List<PageObject> after = page.pageObjects();
            assertNotSame(before, after);
            assertEquals(before.size() + 1, after.size());
            assertObjectsEqual(PdfPageObjects.list(page.rawHandleForRead()), after);
            assertEquals(PdfPageObjects.summarize(page.rawHandleForRead()), page.contentSummary());
        }
    }

    @Test
    void applyRedactionsInvalidatesCache() throws Exception {
        try (PdfDocument doc = PdfDocument.open(synthPdf()); PdfPage page = doc.page(0)) {
            page.pageObjects();
            page.markRedactRegion(new Rect(0, 0, 612, 792), 0xFF000000);
            List<PageObject> before = page.pageObjects();

            assertTrue(page.applyRedactions());

            List<PageObject> after = page.pageObjects();
            assertNotSame(before, after);
            assertObjectsEqual(PdfPageObjects.list(page.rawHandleForRead()), after);
            assertEquals(PdfPageObjects.summarize(page.rawHandleForRead()), page.contentSummary());
        }
    }

    @Test
    void closedPageDoesNotServeCache() throws Exception {
        PdfDocument doc = PdfDocument.open(synthPdf());
        PdfPage page = doc.page(0);
        try {
            page.pageObjects();
            page.close();
            assertThrows(IllegalStateException.class, page::pageObjects);
            assertThrows(IllegalStateException.class, page::contentSummary);
        } finally {
            doc.close();
        }
    }

    private static void assertObjectsEqual(List<PageObject> expected, List<PageObject> actual) {
        assertEquals(expected.size(), actual.size(), "object count");
        for (int i = 0; i < expected.size(); i++) {
            PageObject e = expected.get(i);
            PageObject a = actual.get(i);
            String at = "object " + i;
            assertEquals(e.index(), a.index(), at + " index");
            assertEquals(e.type(), a.type(), at + " type");
            assertEquals(e.bounds(), a.bounds(), at + " bounds");
            assertArrayEquals(e.matrix(), a.matrix(), at + " matrix");
            assertEquals(e.hasTransparency(), a.hasTransparency(), at + " transparency");
            assertEquals(e.fillR(), a.fillR(), at + " fillR");
            assertEquals(e.fillG(), a.fillG(), at + " fillG");
            assertEquals(e.fillB(), a.fillB(), at + " fillB");
            assertEquals(e.fillA(), a.fillA(), at + " fillA");
            assertEquals(e.strokeR(), a.strokeR(), at + " strokeR");
            assertEquals(e.strokeG(), a.strokeG(), at + " strokeG");
            assertEquals(e.strokeB(), a.strokeB(), at + " strokeB");
            assertEquals(e.strokeA(), a.strokeA(), at + " strokeA");
            assertEquals(e.strokeWidth(), a.strokeWidth(), at + " strokeWidth");
            assertEquals(e.markTags(), a.markTags(), at + " markTags");
        }
    }
}
