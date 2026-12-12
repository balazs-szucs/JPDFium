package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.lang.foreign.MemorySegment;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.PageEditBindings;

class PdfPageEditorSharedFontTest {

    @Test
    void textObjectsCanShareOneFontAcrossPages() throws Exception {
        assumeTrue(PageEditBindings.FPDFPageObj_CreateTextObj != null,
                "FPDFPageObj_CreateTextObj not in this native build");

        try (PdfDocument doc = PdfDocument.createEmpty()) {
            MemorySegment rawDoc = doc.rawHandle();

            // Prototype by-name object supplies the shared font handle.
            MemorySegment rawPage0 = PdfPageEditor.newPage(rawDoc, 0, 612, 792);
            MemorySegment proto = PdfPageEditor.createTextObject(rawDoc, "Helvetica", 12);
            MemorySegment font = PdfPageEditor.getFont(proto);
            assertNotNull(font, "prototype text object must expose its font");

            assertTrue(PdfPageEditor.setText(proto, "shared font page one"));
            PdfPageEditor.transform(proto, 1, 0, 0, 1, 72, 720);
            PdfPageEditor.insertObject(rawPage0, proto);
            assertTrue(PdfPageEditor.generateContent(rawPage0));
            closePage(rawPage0);

            MemorySegment rawPage1 = PdfPageEditor.newPage(rawDoc, 1, 612, 792);
            MemorySegment second = PdfPageEditor.createTextObject(rawDoc, font, 12);
            assertNotEquals(MemorySegment.NULL, second);
            assertTrue(PdfPageEditor.setText(second, "shared font page two"));
            PdfPageEditor.transform(second, 1, 0, 0, 1, 72, 720);
            PdfPageEditor.insertObject(rawPage1, second);
            assertTrue(PdfPageEditor.generateContent(rawPage1));
            closePage(rawPage1);

            byte[] saved;
            try (PdfDocument reopened = PdfDocument.open(doc.saveBytes())) {
                assertTrue(reopened.pageCount() == 2);
                try (var page = reopened.page(0)) {
                    assertTrue(page.extractText().contains("shared font page one"));
                }
                try (var page = reopened.page(1)) {
                    assertTrue(page.extractText().contains("shared font page two"));
                }
                saved = reopened.saveBytes();
            }
            assertTrue(saved.length > 0);
        }
    }

    private static void closePage(MemorySegment rawPage) {
        try {
            PageEditBindings.FPDF_ClosePage.invokeExact(rawPage);
        } catch (Throwable t) {
            throw new AssertionError("FPDF_ClosePage failed", t);
        }
    }
}
