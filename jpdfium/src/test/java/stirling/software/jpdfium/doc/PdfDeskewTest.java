package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.io.ByteArrayOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.util.Matrix;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.PdfDocument;

/**
 * Scanner-workflow deskew contracts (PS08): correction must cancel the skew
 * (not double it), and blank/solid pages must report no orientation signal
 * instead of a tie-break edge angle at confidence 1.0.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfDeskewTest {

    /** Page of horizontal bars rotated by {@code deg} degrees in PDF user space. */
    private static byte[] barsPdf(double deg) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setNonStrokingColor(Color.BLACK);
                cs.saveGraphicsState();
                double rad = Math.toRadians(deg);
                cs.transform(new Matrix((float) Math.cos(rad), (float) Math.sin(rad),
                        (float) -Math.sin(rad), (float) Math.cos(rad), 0, 0));
                for (int i = 0; i < 12; i++) {
                    float y = 80 + i * 55;
                    cs.addRect(60, y, 420, 14);
                    cs.fill();
                    cs.addRect(60, y + 20, 300, 6);
                    cs.fill();
                }
                cs.restoreGraphicsState();
            }
            return save(doc);
        }
    }

    private static byte[] blankPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            doc.addPage(new PDPage(PDRectangle.A4));
            return save(doc);
        }
    }

    private static byte[] solidPdf(boolean black) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setNonStrokingColor(black ? Color.BLACK : Color.WHITE);
                cs.addRect(0, 0, 595, 842);
                cs.fill();
            }
            return save(doc);
        }
    }

    private static byte[] save(PDDocument doc) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.save(out);
        return out.toByteArray();
    }

    @Test
    void deskewCancelsSkewedPages() throws Exception {
        for (double deg : new double[] {-3.0, 5.0}) {
            try (PdfDocument doc = PdfDocument.open(barsPdf(deg))) {
                PdfDeskew.DeskewResult applied = PdfDeskew.deskew(doc, 0, 7.0f, 0.05f, 2.0f);
                assertTrue(applied.applied(), "skew " + deg + " must be corrected");
                PdfDeskew.DeskewResult after = PdfDeskew.detectSkew(doc, 0, 7.0f, 0.05f);
                assertEquals(0f, after.angle(), 0.5f,
                        "residual skew after deskewing " + deg + " degrees");
            }
        }
    }

    @Test
    void blankPageHasNoSkewSignal() throws Exception {
        try (PdfDocument doc = PdfDocument.open(blankPdf())) {
            PdfDeskew.DeskewResult detected = PdfDeskew.detectSkew(doc, 0, 7.0f, 0.05f);
            assertEquals(0f, detected.angle(), 0.001f);
            assertEquals(0f, detected.confidence(), 0.001f);
            assertFalse(PdfDeskew.deskew(doc, 0, 7.0f, 0.05f, 0f).applied(),
                    "a blank page must never be rotated");
        }
    }

    @Test
    void solidPageHasNoSkewSignal() throws Exception {
        for (boolean black : new boolean[] {true, false}) {
            try (PdfDocument doc = PdfDocument.open(solidPdf(black))) {
                PdfDeskew.DeskewResult detected = PdfDeskew.detectSkew(doc, 0, 7.0f, 0.05f);
                assertEquals(0f, detected.angle(), 0.001f, "black=" + black);
                assertEquals(0f, detected.confidence(), 0.001f, "black=" + black);
                assertFalse(PdfDeskew.deskew(doc, 0, 7.0f, 0.05f, 0f).applied(),
                        "a solid page must never be rotated");
            }
        }
    }
}
