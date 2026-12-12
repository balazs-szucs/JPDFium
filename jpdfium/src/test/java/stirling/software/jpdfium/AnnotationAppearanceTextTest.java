package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.doc.AnnotationText;
import stirling.software.jpdfium.doc.AnnotationType;
import stirling.software.jpdfium.text.PdfTextExtractor;

/* Annotations without an appearance stream carry visible text in {@code /Contents} (FreeText) or {@code /V} (text widget) that viewers synthesise but page-content extraction drops. {@link PdfTextExtractor#extractAnnotationTexts} surfaces exactly those texts; annotations with an appearance stream are excluded because their text lives in the appearance. Ported from Stirling-Office-Convert's {@code fix/annotation-appearance-text}. */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class AnnotationAppearanceTextTest {

    @TempDir Path dir;

    // Object layout: 1 catalog, 2 pages, 3 page (heading text + 3 annots), 4 content, 5 font, 6 FreeText /Contents, no /AP        -> text included 7 Widget /V, no /AP                 -> text included 8 Widget /V + /AP stream (obj 9)    -> excluded (different /V) 9 appearance stream for obj 8
    private static byte[] annotationsPdf() throws Exception {
        String content = "BT /F1 16 Tf 72 720 Td (Annotation appearance fixtures) Tj ET";
        String appearance = "BT /F1 12 Tf 4 4 Td (Shown appearance text) Tj ET";
        List<String> objects = List.of(
                "<< /Type /Catalog /Pages 2 0 R >>",
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R"
                        + " /Resources << /Font << /F1 5 0 R >> >> /Annots [6 0 R 7 0 R 8 0 R] >>",
                stream(content, null),
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                "<< /Type /Annot /Subtype /FreeText /Rect [72 600 320 650]"
                        + " /Contents (Mountain Lion) /DA (/F1 12 Tf 0 g) >>",
                "<< /Type /Annot /Subtype /Widget /Rect [72 500 320 530] /FT /Tx"
                        + " /V (Typed widget value) /DA (/F1 12 Tf 0 g) >>",
                "<< /Type /Annot /Subtype /Widget /Rect [72 440 320 470] /FT /Tx"
                        + " /V (Different field value) /DA (/F1 12 Tf 0 g) /AP << /N 9 0 R >> >>",
                stream(appearance,
                        " /Type /XObject /Subtype /Form /BBox [0 0 248 30]"
                                + " /Resources << /Font << /F1 5 0 R >> >>"));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write("%PDF-1.5\n".getBytes(StandardCharsets.ISO_8859_1));
        long[] offsets = new long[objects.size() + 1];
        for (int i = 0; i < objects.size(); i++) {
            offsets[i + 1] = out.size();
            out.write(((i + 1) + " 0 obj\n" + objects.get(i) + "\nendobj\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
        }
        long xrefAt = out.size();
        StringBuilder xref = new StringBuilder("xref\n0 " + (objects.size() + 1) + "\n");
        xref.append("0000000000 65535 f \n");
        for (int i = 1; i < offsets.length; i++) {
            xref.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        xref.append("trailer\n<< /Size ").append(objects.size() + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xrefAt).append("\n%%EOF\n");
        out.write(xref.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static String stream(String body, String extraDict) {
        return "<< /Length " + body.getBytes(StandardCharsets.ISO_8859_1).length
                + (extraDict != null ? extraDict : "") + " >>\nstream\n" + body + "\nendstream";
    }

    @Test
    void annotationTextsWithoutAppearanceAreSurfaced() throws Exception {
        try (PdfDocument doc = PdfDocument.open(annotationsPdf())) {
            List<AnnotationText> texts = PdfTextExtractor.extractAnnotationTexts(doc, 0);
            assertEquals(2, texts.size(), texts.toString());
            assertEquals(AnnotationType.FREETEXT, texts.get(0).type());
            assertEquals("Mountain Lion", texts.get(0).text());
            assertEquals(AnnotationType.WIDGET, texts.get(1).type());
            assertEquals("Typed widget value", texts.get(1).text());
        }
    }

    @Test
    void pageContentExtractionStillExcludesAnnotationText() throws Exception {
        try (PdfDocument doc = PdfDocument.open(annotationsPdf())) {
            String plain = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertTrue(plain.contains("Annotation appearance fixtures"), plain);
            assertFalse(plain.contains("Mountain Lion"), plain);
            assertFalse(plain.contains("Typed widget value"), plain);
        }
    }

    @Test
    void cliTextOperationIncludesAnnotationTexts() throws Exception {
        Path in = dir.resolve("annotations.pdf");
        Path out = dir.resolve("annotations.txt");
        Files.write(in, annotationsPdf());
        int rc = JpdfiumCli.run(new String[] {"text", in.toString(), out.toString(), "--quiet"});
        assertEquals(0, rc);
        String text = Files.readString(out, StandardCharsets.UTF_8);
        assertTrue(text.contains("Annotation appearance fixtures"), text);
        assertTrue(text.contains("Mountain Lion"), text);
        assertTrue(text.contains("Typed widget value"), text);
        assertFalse(text.contains("Different field value"), text);
    }
}
