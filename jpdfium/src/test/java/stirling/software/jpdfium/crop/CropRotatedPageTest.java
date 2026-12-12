package stirling.software.jpdfium.crop;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.PdfAutoCrop;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.transform.PdfPageGeometry;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Crop on rotated pages (/Rotate 90). The crop rect and all geometry are in
 * UNROTATED page space, so a left-half crop must keep the word at unrotated
 * x=100 and drop the word at unrotated x=400 without shifting content - the
 * Ghostscript "rotated/translated page" crop regression class, verified through
 * PDFBox (an independent parser).
 *
 * <p>Run: {@code ./gradlew :jpdfium:integrationTest --tests "stirling.software.jpdfium.crop.*"}
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class CropRotatedPageTest {

    private static final Rect LEFT_HALF = new Rect(0, 0, 306, 792);

    @Test
    void rotatedPageCropRemovesOnlyUnrotatedOutOfRectContent() throws Exception {
        byte[] output;
        try (PdfDocument doc = PdfDocument.open(CropTestPdfGenerator.rotatedTextPdf())) {
            PdfPageGeometry.cropAndRemoveContent(doc, 0, LEFT_HALF);
            output = doc.saveBytes();
        }

        try (PDDocument doc = Loader.loadPDF(output)) {
            assertEquals(1, doc.getNumberOfPages(), "page count changed");
            PDPage page = doc.getPage(0);
            assertEquals(90, page.getRotation(), "page rotation must survive the crop");

            // Page boxes live in unrotated space and must equal the crop rect.
            // Both sides go through fmt() so the comparison is locale-proof
            // (String.format follows the default decimal separator).
            PDRectangle expected = new PDRectangle(0, 0, 306, 792);
            assertEquals(fmt(expected), fmt(page.getMediaBox()), "MediaBox");
            assertEquals(fmt(page.getMediaBox()), fmt(page.getCropBox()),
                    "CropBox must equal MediaBox");

            // PDFTextStripper emits rotated glyphs one per line, so strip all
            // whitespace before checking presence.
            String text = new PDFTextStripper().getText(doc).replaceAll("\\s+", "");
            assertTrue(text.contains("KEEP"), "kept word must survive: " + text);
            assertFalse(text.contains("DROP"), "dropped word must be gone: " + text);
        }
    }

     /**
      * Bitmap auto-crop renders in display space but must report boxes in
      * unrotated user space. Text sits at user (100..175, 700..725); for every
      * /Rotate the detected bounds and crop box must contain (135, 712).
      */
    @Test
    void autoCropBitmapOnRotatedPageKeepsTextInUserSpace() {
        for (int rotate : new int[] {0, 90, 180, 270}) {
            try (PdfDocument doc = PdfDocument.open(rotatedHelloPdf(rotate))) {
                Rect bounds = PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 10f);
                assertTrue(bounds != null, "rotate=" + rotate + ": no content detected");
                assertContains(bounds, 135, 712, "rotate=" + rotate + " detected bounds");
                assertTrue(bounds.x() >= 0 && bounds.y() >= 0
                                && bounds.x() + bounds.width() <= 612
                                && bounds.y() + bounds.height() <= 792,
                        "rotate=" + rotate + ": bounds escape the page: " + bounds);

                assertEquals(1, PdfAutoCrop.cropAll(doc, 10f, true),
                        "rotate=" + rotate + ": page not cropped");
                Rect cropBox;
                try (PdfPage page = doc.page(0)) {
                    cropBox = page.getCropBox().orElseThrow();
                }
                assertContains(cropBox, 135, 712, "rotate=" + rotate + " crop box");
                assertTrue(PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 0f) != null,
                        "rotate=" + rotate + ": text lost after crop");
            }
        }
    }

    private static void assertContains(Rect r, float x, float y, String what) {
        assertTrue(r.x() <= x && x <= r.x() + r.width() && r.y() <= y && y <= r.y() + r.height(),
                what + " must contain (" + x + "," + y + "): " + r);
    }

    /** Minimal one-page PDF: "HELLO" at user-space (100, 700) on 612x792, given /Rotate. */
    private static byte[] rotatedHelloPdf(int rotate) {
        String content = "BT /F1 24 Tf 100 700 Td (HELLO) Tj ET";
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R >>");
        objs.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Rotate " + rotate
                + " /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>");
        objs.add("<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream");
        objs.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
        StringBuilder sb = new StringBuilder("%PDF-1.4\n");
        List<Integer> offsets = new ArrayList<>();
        offsets.add(0);
        for (int i = 0; i < objs.size(); i++) {
            offsets.add(sb.length());
            sb.append(i + 1).append(" 0 obj\n").append(objs.get(i)).append("\nendobj\n");
        }
        int xref = sb.length();
        sb.append("xref\n0 ").append(objs.size() + 1).append("\n0000000000 65535 f \n");
        for (int i = 1; i <= objs.size(); i++) {
            sb.append(String.format(Locale.ROOT, "%010d 00000 n \n", offsets.get(i)));
        }
        sb.append("trailer\n<< /Size ").append(objs.size() + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String fmt(PDRectangle r) {
        return String.format(Locale.ROOT, "[%.1f,%.1f,%.1f,%.1f]", r.getLowerLeftX(),
                r.getLowerLeftY(), r.getUpperRightX(), r.getUpperRightY());
    }
}
