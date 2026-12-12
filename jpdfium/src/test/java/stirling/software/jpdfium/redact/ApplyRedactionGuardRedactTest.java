package stirling.software.jpdfium.redact;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.RedactedSaveException;
import stirling.software.jpdfium.panama.NativeRuntime;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class ApplyRedactionGuardRedactTest {

    private static final String FIXTURE = "/pdfs/redact/issue-190-adobe-redact-ro.pdf";

    @Test
    void incrementalSaveRefusedAfterApplyRedactionsOnPreexistingMarks() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium native library");
        byte[] input = fixtureWithText();
        try (PdfDocument document = PdfDocument.open(input)) {
            try (PdfPage page = document.page(0)) {
                assertTrue(page.applyRedactions(), "pre-existing marks must apply");
            }
            assertThrows(RedactedSaveException.class, document::saveBytesIncremental,
                    "incremental save after applyRedactions must be refused");
            byte[] out = document.saveBytes();
            try (PdfDocument reopened = PdfDocument.open(out);
                 PdfPage page = reopened.page(0)) {
                String text = page.extractText();
                assertFalse(text.contains("SECRET"), "redacted text extractable: " + text);
                assertTrue(text.contains("KEEP"), "survivor lost: " + text);
            }
        }
    }

    @Test
    void incrementalSaveRefusedAfterApplyRedactionOnPreexistingMark() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium native library");
        byte[] input = fixtureWithText();
        try (PdfDocument document = PdfDocument.open(input)) {
            try (PdfPage page = document.page(0)) {
                page.applyRedaction(firstRedactIndex(page));
            }
            assertThrows(RedactedSaveException.class, document::saveBytesIncremental,
                    "incremental save after applyRedaction must be refused");
        }
    }

    @Test
    void sanitizeStageRunsAfterApplyRedactionsWhenOptedIn() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium native library");
        byte[] input = fixtureWithText();
        String report;
        try (PdfDocument document = PdfDocument.open(input)) {
            document.setSanitizeOnSave(true);
            try (PdfPage page = document.page(0)) {
                assertTrue(page.applyRedactions(), "pre-existing marks must apply");
            }
            document.saveBytes();
            report = document.sanitizeReport();
        }
        assertNotNull(report);
        assertFalse(report.isEmpty(), "sanitize stage must run after applyRedactions");
        assertFalse(report.contains("\"error\""), "sanitize failed: " + report);
    }

    private static int firstRedactIndex(PdfPage page) {
        String json = page.pendingRedactionsJson();
        var matcher = java.util.regex.Pattern.compile("\"idx\":(\\d+)").matcher(json);
        assertTrue(matcher.find(), "fixture must contain a redact annotation: " + json);
        return Integer.parseInt(matcher.group(1));
    }

    private static byte[] fixtureWithText() throws Exception {
        byte[] fixture;
        try (InputStream is = ApplyRedactionGuardRedactTest.class.getResourceAsStream(FIXTURE)) {
            assertNotNull(is, "issue-190 fixture must be present");
            fixture = is.readAllBytes();
        }
        try (PDDocument pdf = Loader.loadPDF(fixture)) {
            PDPage page = pdf.getPage(0);
            try (PDPageContentStream content = new PDPageContentStream(pdf, page,
                    PDPageContentStream.AppendMode.APPEND, true, true)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 10);
                content.newLineAtOffset(85, 640);
                content.showText("SECRET");
                content.newLineAtOffset(200, 200);
                content.showText("KEEP");
                content.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }
}
