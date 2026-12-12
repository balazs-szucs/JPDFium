package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Leapfrog port of Stirling-Office-Convert's HeaderFooter furniture
 * detection (simplified, opt-in), including the sole-line-page guard from
 * SOC's shared-font-xobject fix.
 */
class RunningHeadDetectorTest {

    private static final float W = 612f;
    private static final float H = 792f;

    private static TextLine line(String text, float x, float y) {
        List<TextChar> chars = new ArrayList<>();
        float cx = x;
        for (int i = 0; i < text.length(); i++) {
            int cp = text.charAt(i);
            chars.add(new TextChar(chars.size(), cp, cx, y, 6f, 10f, "Helvetica", 12f));
            cx += 6f;
        }
        var word = new TextWord(chars, x, y, 6f * text.length(), 10f);
        return new TextLine(List.of(word), x, y, 6f * text.length(), 10f);
    }

    private static PageText page(int index, TextLine... lines) {
        List<TextChar> chars = new ArrayList<>();
        for (TextLine l : lines) {
            for (TextWord w : l.words()) chars.addAll(w.chars());
        }
        return new PageText(index, List.of(lines), chars);
    }

    @Test
    void repeatedHeaderAndFooterAreStripped() {
        List<PageText> pages = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            pages.add(page(i,
                    line("ACME Corp", 72, 760),
                    line("Body page number " + i + " text", 72, 600),
                    line("" + (i + 1), 300, 30)));
        }
        var stripped = RunningHeadDetector.strip(pages, W, H);
        for (int i = 0; i < 5; i++) {
            String text = stripped.get(i).plainText();
            assertFalse(text.contains("ACME"), text);
            assertTrue(text.contains("Body page number " + i), text);
            assertEquals(1, stripped.get(i).lines().size(), text);
        }
    }

    @Test
    void soleLinePagesKeepTheirOnlyLine() {
        // qpdf shared-font-xobject shape: the only line on each page signs
        // alike ("page #") once digits fold - it is content, not furniture.
        List<PageText> pages = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            pages.add(page(i, line("page " + (i + 1), 72, 760)));
        }
        var stripped = RunningHeadDetector.strip(pages, W, H);
        for (int i = 0; i < 4; i++) {
            assertEquals("page " + (i + 1), stripped.get(i).plainText());
        }
    }

    @Test
    void singlePageDocumentIsNotSampledAsRunning() {
        var pages = List.of(page(0, line("ACME Corp", 72, 760), line("Only body", 72, 600)));
        var stripped = RunningHeadDetector.strip(pages, W, H);
        assertEquals(2, stripped.get(0).lines().size());
    }

    @Test
    void signatureFoldsDigitsAndRomanNumerals() {
        assertEquals(RunningHeadDetector.normalize("Page 12 of 300"),
                RunningHeadDetector.normalize("page 3 of 4"));
        assertEquals(RunningHeadDetector.normalize("iv"), RunningHeadDetector.normalize("XII"));
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void runningHeadsStrippedFromRealPdf() throws Exception {
        Path pdf = Files.createTempFile("leapfrog-running-heads", ".pdf");
        Files.write(pdf, runningHeadPdf(4));
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertTrue(PdfTextExtractor.extractAll(doc).get(0).plainText().contains("ACME Corp"));

            var stripped = PdfTextExtractor.extractAllWithoutRunningHeads(doc);
            assertEquals(4, stripped.size());
            for (int i = 0; i < 4; i++) {
                String text = stripped.get(i).plainText();
                assertFalse(text.contains("ACME"), text);
                assertTrue(text.contains("Body page " + (i + 1) + " text"), text);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void sharedFontSoleLinesSurviveRealExtraction() throws Exception {
        var url = getClass().getResource("/pdfs/leapfrog/shared-font-xobject.pdf");
        assertNotNull(url, "missing shared-font-xobject fixture");
        try (PdfDocument doc = PdfDocument.open(Path.of(url.toURI()))) {
            var stripped = PdfTextExtractor.extractAllWithoutRunningHeads(doc);
            assertEquals(4, stripped.size());
            for (int i = 0; i < 4; i++) {
                assertEquals("page " + (i + 1), stripped.get(i).plainText());
            }
        }
    }

    /** Hand-built 4-page PDF: running head, body line, page-number footer per page. */
    private static byte[] runningHeadPdf(int pageCount) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        offsets.add(0);
        out.write("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII));

        List<String> kids = new ArrayList<>();
        for (int i = 0; i < pageCount; i++) kids.add((3 + i * 2) + " 0 R");
        int fontObj = 3 + pageCount * 2;
        int firstContentObj = fontObj + 1;

        writeObj(out, offsets, 1, "<< /Type /Catalog /Pages 2 0 R >>");
        writeObj(out, offsets, 2, "<< /Type /Pages /Kids [" + String.join(" ", kids)
                + "] /Count " + pageCount + " >>");
        for (int i = 0; i < pageCount; i++) {
            int pageObj = 3 + i * 2;
            writeObj(out, offsets, pageObj, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]"
                    + " /Contents " + (firstContentObj + i) + " 0 R"
                    + " /Resources << /Font << /F1 " + fontObj + " 0 R >> >> >>");
        }
        writeObj(out, offsets, fontObj,
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        for (int i = 0; i < pageCount; i++) {
            String content = "BT /F1 12 Tf 72 750 Td (ACME Corp) Tj ET\n"
                    + "BT /F1 12 Tf 72 620 Td (Body page " + (i + 1) + " text) Tj ET\n"
                    + "BT /F1 12 Tf 300 40 Td (" + (i + 1) + ") Tj ET\n";
            writeObj(out, offsets, firstContentObj + i,
                    "<< /Length " + content.length() + " >>\nstream\n" + content + "endstream");
        }

        int xref = out.size();
        int total = fontObj + pageCount + 1;
        StringBuilder tail = new StringBuilder("xref\n0 " + total + "\n0000000000 65535 f \n");
        for (int i = 1; i < total; i++) {
            tail.append(String.format("%010d 00000 n \n", offsets.get(i)));
        }
        tail.append("trailer\n<< /Size ").append(total).append(" /Root 1 0 R >>\n")
                .append("startxref\n").append(xref).append("\n%%EOF\n");
        out.write(tail.toString().getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static void writeObj(ByteArrayOutputStream out, List<Integer> offsets, int num, String body)
            throws Exception {
        while (offsets.size() <= num) offsets.add(0);
        offsets.set(num, out.size());
        out.write((num + " 0 obj\n" + body + "\nendobj\n").getBytes(StandardCharsets.US_ASCII));
    }
}
