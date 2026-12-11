package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.text.PdfTextExtractor;

/**
 * A PDF whose header is displaced by garbage longer than the window PDFium searches,
 * or whose header line is destroyed, must still open: {@code PdfDocument.open} retries
 * once on header-recovered bytes (trimmed to the first {@code %PDF-}, or the same bytes
 * behind a fresh header). Ported from Stirling-Office-Convert's
 * {@code fix/header-offset-recovery}.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class HeaderOffsetRecoveryTest {

    private static final String HELLO = "Hello PDF-world!";

    @TempDir Path dir;

    private static byte[] helloPdf() throws Exception {
        return helloPdf(null);
    }

    private static byte[] helloPdf(String userPassword) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(72, 700);
                cs.showText(HELLO);
                cs.endText();
            }
            if (userPassword != null) {
                StandardProtectionPolicy policy =
                        new StandardProtectionPolicy("owner-secret", userPassword, new AccessPermission());
                doc.protect(policy);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] garbage(int count) {
        byte[] junk = new byte[count];
        Arrays.fill(junk, (byte) 'G');
        for (int i = 0; i < count; i += 97) {
            junk[i] = '\n';
        }
        if (count > 2) junk[1] = 0;
        return junk;
    }

    private static byte[] prefixed(byte[] pdf, int garbageBytes) {
        byte[] junk = garbage(garbageBytes);
        byte[] out = new byte[junk.length + pdf.length];
        System.arraycopy(junk, 0, out, 0, junk.length);
        System.arraycopy(pdf, 0, out, junk.length, pdf.length);
        return out;
    }

    private static byte[] withoutHeaderLine(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int nl = text.indexOf('\n');
        return text.substring(nl + 1).getBytes(StandardCharsets.ISO_8859_1);
    }

    private static String firstPageText(PdfDocument doc) {
        return PdfTextExtractor.extractPage(doc, 0).plainText();
    }

    @Test
    void garbagePrefixBeyondNativeSearchWindowRecovers() throws Exception {
        byte[] damaged = prefixed(helloPdf(), 200_000);
        try (PdfDocument doc = PdfDocument.open(damaged)) {
            assertEquals(1, doc.pageCount());
            assertTrue(firstPageText(doc).contains(HELLO), firstPageText(doc));
        }
    }

    @Test
    void destroyedHeaderLineRecovers() throws Exception {
        byte[] damaged = withoutHeaderLine(helloPdf());
        try (PdfDocument doc = PdfDocument.open(damaged)) {
            assertEquals(1, doc.pageCount());
            assertTrue(firstPageText(doc).contains(HELLO), firstPageText(doc));
        }
    }

    @Test
    void pathOpenRecovers() throws Exception {
        Path file = dir.resolve("garbage-prefixed.pdf");
        Files.write(file, prefixed(helloPdf(), 200_000));
        try (PdfDocument doc = PdfDocument.open(file)) {
            assertEquals(1, doc.pageCount());
            assertTrue(firstPageText(doc).contains(HELLO), firstPageText(doc));
        }
    }

    @Test
    void streamOpenRecovers() throws Exception {
        byte[] damaged = prefixed(helloPdf(), 200_000);
        try (PdfDocument doc = PdfDocument.open(new ByteArrayInputStream(damaged))) {
            assertEquals(1, doc.pageCount());
            assertTrue(firstPageText(doc).contains(HELLO), firstPageText(doc));
        }
    }

    @Test
    void encryptedGarbagePrefixRecoversWithPassword() throws Exception {
        byte[] damaged = prefixed(helloPdf("user-secret"), 200_000);
        try (PdfDocument doc = PdfDocument.open(damaged, "user-secret")) {
            assertEquals(1, doc.pageCount());
            assertTrue(firstPageText(doc).contains(HELLO), firstPageText(doc));
        }
    }

    @Test
    void nonPdfGarbageIsStillRejected() {
        assertThrows(JPDFiumException.class, () -> PdfDocument.open(garbage(10_000)));
    }

    @Test
    void plainValidPdfIsUnaffected() throws Exception {
        try (PdfDocument doc = PdfDocument.open(helloPdf())) {
            assertEquals(1, doc.pageCount());
            assertTrue(firstPageText(doc).contains(HELLO), firstPageText(doc));
        }
    }
}
