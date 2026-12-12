package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.text.PdfTextExtractor;

/**
 * PG07: the garbage-prefix acceptance boundary of the rp06 headerless recovery.
 *
 * <p>Leading garbage before the {@code %PDF-} header is accepted by design, but
 * only up to a bounded prefix (the first PDF anchor must lie in the first
 * megabyte) and never silently: every acceptance records a warning in
 * {@link PdfDocument#openWarnings()} stating how many bytes were skipped, when
 * those bytes carry a recognizable non-PDF signature (ZIP, ELF, ...), when
 * extra {@code %PDF-} markers appear in the leading megabyte, and when the
 * header/xref had to be synthesized or regenerated. A prefix whose first PDF
 * structure sits beyond the window fails with the original open error instead
 * of triggering a whole-file salvage scan.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PrefixGarbageBoundaryTest {

    private static final String TEXT = "PG07BOUNDARY";

    /** Minimal valid one-page PDF carrying {@code text} (offsets computed here). */
    private static byte[] buildPdf(String text) {
        String stream = "BT /F1 24 Tf 100 700 Td (" + text + ") Tj ET";
        String[] objs = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                    + "/Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
            "<< /Length " + stream.length() + " >>\nstream\n" + stream + "\nendstream",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
        };
        StringBuilder doc = new StringBuilder("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n");
        int[] offsets = new int[objs.length];
        for (int i = 0; i < objs.length; i++) {
            offsets[i] = doc.toString().getBytes(StandardCharsets.ISO_8859_1).length;
            doc.append(i + 1).append(" 0 obj\n").append(objs[i]).append("\nendobj\n");
        }
        int xrefAt = doc.toString().getBytes(StandardCharsets.ISO_8859_1).length;
        doc.append("xref\n0 ").append(objs.length + 1).append("\n0000000000 65535 f \n");
        for (int off : offsets) {
            doc.append(String.format("%010d 00000 n \n", off));
        }
        doc.append("trailer\n<< /Size ").append(objs.length + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xrefAt).append("\n%%EOF\n");
        return doc.toString().getBytes(StandardCharsets.ISO_8859_1);
        // Note: the \u00E2.. escapes above are characters, not raw bytes; each is
        // a single ISO-8859-1 byte, so offsets computed via getBytes stay exact.
    }

    /** Deterministic printable junk: letters and newlines only (no markers/objects). */
    private static byte[] garbage(int nbytes) {
        byte[] out = new byte[nbytes];
        for (int i = 0; i < nbytes; i++) {
            out[i] = (i % 73 == 72) ? (byte) '\n' : (byte) ('A' + (i % 26));
        }
        return out;
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] p : parts) total += p.length;
        byte[] out = new byte[total];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    private static byte[] zipBytes() throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bos)) {
            zip.putNextEntry(new ZipEntry("hidden.txt"));
            zip.write("ZIP-ONLY-CONTENT not part of the PDF page\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        return bos.toByteArray();
    }

    private static String pageText(PdfDocument doc) throws Exception {
        return PdfTextExtractor.extractPage(doc, 0).plainText().replaceAll("\\s+", " ").strip();
    }

    private static void assertWarningContains(PdfDocument doc, String fragment) {
        assertTrue(doc.openWarnings().stream().anyMatch(w -> w.contains(fragment)),
                "expected warning containing '" + fragment + "' in " + doc.openWarnings());
    }

    @Test
    void cleanFileOpensWithoutWarnings() throws Exception {
        try (PdfDocument doc = PdfDocument.open(buildPdf(TEXT))) {
            assertEquals(1, doc.pageCount());
            assertEquals(TEXT, pageText(doc));
            assertTrue(doc.openWarnings().isEmpty(), "clean open must not warn: " + doc.openWarnings());
        }
    }

    @Test
    void smallPrefixesOpenWithSkippedBytesWarning() throws Exception {
        byte[] base = buildPdf(TEXT);
        for (int prefix : new int[] {100, 1024}) {
            try (PdfDocument doc = PdfDocument.open(concat(garbage(prefix), base))) {
                assertEquals(TEXT, pageText(doc));
                assertWarningContains(doc, "Skipped " + prefix + " leading byte(s)");
            }
        }
    }

    @Test
    void prefixJustInsideTheWindowOpensWithWarning() throws Exception {
        int prefix = (1 << 20) - 100;
        try (PdfDocument doc = PdfDocument.open(concat(garbage(prefix), buildPdf(TEXT)))) {
            assertEquals(TEXT, pageText(doc));
            assertWarningContains(doc, "Skipped " + prefix + " leading byte(s)");
        }
    }

    @Test
    void prefixAtOrBeyondTheWindowFails() throws Exception {
        byte[] base = buildPdf(TEXT);
        // %PDF- at offset 1 MiB is outside the search window, and no object
        // header anchors inside it either: recovery must decline (the original
        // failure stands) rather than salvage-scan an unbounded prefix.
        assertThrows(JPDFiumException.class,
                () -> PdfDocument.open(concat(garbage(1 << 20), base)).close());
        assertThrows(JPDFiumException.class,
                () -> PdfDocument.open(concat(garbage(2 << 20), base)).close());
    }

    @Test
    void zipPrefixOpensPdfAndNamesTheZipSignature() throws Exception {
        try (PdfDocument doc = PdfDocument.open(concat(zipBytes(), buildPdf(TEXT)))) {
            assertEquals(TEXT, pageText(doc));
            assertWarningContains(doc, "ZIP signature");
        }
    }

    @Test
    void fakeHeaderMarkersInPrefixAreReported() throws Exception {
        byte[] fakes = ("%PDF-1.4\n% fake\n%PDF-1.4\n% fake\n%PDF-1.4\n% fake\n")
                .getBytes(StandardCharsets.ISO_8859_1);
        try (PdfDocument doc = PdfDocument.open(concat(fakes, buildPdf(TEXT)))) {
            assertEquals(TEXT, pageText(doc));
            assertWarningContains(doc, "Additional %PDF- marker(s)");
        }
    }

    @Test
    void prependedCompletePdfIsFlaggedEvenThoughItWins() throws Exception {
        // A complete second document in the prefix is parser-ambiguous (the
        // first document wins); JP keeps that semantics but must say so.
        byte[] data = concat(buildPdf("FAKEDOC"), garbage(37), buildPdf(TEXT));
        try (PdfDocument doc = PdfDocument.open(data)) {
            assertEquals(1, doc.pageCount());
            assertWarningContains(doc, "Additional %PDF- marker(s)");
        }
    }

    @Test
    void headerlessFixtureReportsSynthesizedHeader() throws Exception {
        URL url = PrefixGarbageBoundaryTest.class.getResource(
                "/pdfs/repair/headerless/headerless-same-length.pdf");
        assertNotNull(url, "headerless fixture missing");
        byte[] damaged = Files.readAllBytes(Path.of(url.toURI()));
        try (PdfDocument doc = PdfDocument.open(damaged)) {
            assertEquals(1, doc.pageCount());
            assertWarningContains(doc, "synthesized");
        }
    }

    @Test
    void pathAndStreamOpensCarryTheSameWarning() throws Exception {
        byte[] data = concat(garbage(100), buildPdf(TEXT));
        Path tmp = Files.createTempFile("pg07-prefix-", ".pdf");
        try {
            Files.write(tmp, data);
            try (PdfDocument doc = PdfDocument.open(tmp)) {
                assertWarningContains(doc, "Skipped 100 leading byte(s)");
            }
            try (PdfDocument doc = PdfDocument.open(new ByteArrayInputStream(data))) {
                assertWarningContains(doc, "Skipped 100 leading byte(s)");
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void unrecoverableGarbageStillFails() {
        assertThrows(JPDFiumException.class, () -> PdfDocument.open(garbage(4096)).close());
    }
}
