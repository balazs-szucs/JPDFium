package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.doc.PdfPolyglot.Finding;

class PdfPolyglotTest {

    @TempDir Path dir;

    private static byte[] latin(String text) {
        return text.getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] pdf(String headerLine) {
        return latin(headerLine + "\n1 0 obj\n<< /Type /Catalog >>\nendobj\n%%EOF\n");
    }

    private static byte[] concat(byte[]... parts) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    @Test
    void aCleanPdfHasNoFindings() {
        PdfPolyglot.Report report = PdfPolyglot.inspect(pdf("%PDF-1.7"));
        assertEquals(0, report.headerOffset());
        assertFalse(report.isPolyglot());
    }

    @Test
    void aHeaderAtTheNativeBoundIsWithinTheWindow() {
        byte[] data = concat(latin("x".repeat(PdfPolyglot.NATIVE_HEADER_WINDOW_BYTES)), pdf("%PDF-1.7"));
        PdfPolyglot.Report report = PdfPolyglot.inspect(data);
        assertEquals(PdfPolyglot.NATIVE_HEADER_WINDOW_BYTES, report.headerOffset());
        assertEquals(EnumSet.of(Finding.HEADER_OFFSET), report.findings());
    }

    @Test
    void aHeaderPastTheNativeBoundIsReportedSeparately() {
        byte[] data = concat(latin("x".repeat(PdfPolyglot.NATIVE_HEADER_WINDOW_BYTES + 1)), pdf("%PDF-1.7"));
        assertEquals(EnumSet.of(Finding.HEADER_BEYOND_NATIVE_WINDOW), PdfPolyglot.inspect(data).findings());
    }

    @Test
    void markupBeforeTheHeaderIsReported() {
        PdfPolyglot.Report report =
                PdfPolyglot.inspect(concat(latin("<html><body>x</body></html>\n"), pdf("%PDF-1.7")));
        assertEquals(EnumSet.of(Finding.HEADER_OFFSET, Finding.HTML_PREFIX), report.findings());
    }

    @Test
    void aSecondHeaderLineIsReported() {
        PdfPolyglot.Report report = PdfPolyglot.inspect(concat(latin("%PDF-1.4\n"), pdf("%PDF-1.7")));
        assertTrue(report.findings().contains(Finding.DUAL_HEADER));
    }

    @Test
    void aMalformedHeaderIsReported() {
        assertEquals(EnumSet.of(Finding.MALFORMED_HEADER), PdfPolyglot.inspect(pdf("%PDF 1.7")).findings());
        assertEquals(EnumSet.of(Finding.MALFORMED_HEADER), PdfPolyglot.inspect(pdf("%PDF-X.Y")).findings());
    }

    @Test
    void aParasiteCommentIsNotReported() {
        PdfPolyglot.Report report = PdfPolyglot.inspect(
                latin("%PDF-1.7\n%GIF89a payload in a comment\n1 0 obj\n<<>>\nendobj\n%%EOF\n"));
        assertFalse(report.isPolyglot());
    }

    @Test
    void aZipAfterTheEndMarkerIsReported() {
        byte[] data = concat(pdf("%PDF-1.7"), new byte[] {'P', 'K', 3, 4, 0, 0});
        assertEquals(EnumSet.of(Finding.ZIP_APPENDAGE), PdfPolyglot.inspect(data).findings());
    }

    @Test
    void markupAfterTheEndMarkerIsReported() {
        byte[] data = concat(pdf("%PDF-1.7"), latin("<script>alert(1)</script>\n"));
        assertEquals(EnumSet.of(Finding.TRAILING_DATA), PdfPolyglot.inspect(data).findings());
    }

    @Test
    void noHeaderIsReportedByOffsetOnly() {
        PdfPolyglot.Report report = PdfPolyglot.inspect(latin("not a pdf at all"));
        assertEquals(-1, report.headerOffset());
        assertFalse(report.isPolyglot());
    }

    @Test
    void theFileInspectAgreesWithTheBytesInspect() throws IOException {
        Path file = Files.write(dir.resolve("appended.pdf"),
                concat(pdf("%PDF-1.7"), new byte[] {'P', 'K', 3, 4, 1}));
        assertEquals(EnumSet.of(Finding.ZIP_APPENDAGE), PdfPolyglot.inspect(file).findings());
    }
}
