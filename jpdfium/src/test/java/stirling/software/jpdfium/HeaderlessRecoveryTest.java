package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.text.PdfTextExtractor;

/**
 * rp06 / pdf.js bug1606566: a PDF whose {@code %PDF-} header line is destroyed must
 * still open (pdfinfo and mutool both recover such files). Fixtures in
 * {@code pdfs/repair/headerless/} are synthetic damage applied to one valid
 * one-page PDF:
 *
 * <ul>
 *   <li>{@code headerless-same-length.pdf} - the {@code %PDF-1.5} bytes are replaced
 *       by same-length junk; every xref offset stays correct, only the version
 *       marker is gone.</li>
 *   <li>{@code headerless-shifted.pdf} - junk bytes are prepended before {@code %PDF-},
 *       shifting every object while the header itself survives displaced.</li>
 *   <li>{@code headerless-mangled-zeroed-xref.pdf} - same-length mangled header plus
 *       a syntactically valid xref table whose offsets are all zero (combined
 *       damage; recovered by the fresh-header retry or, failing that, the
 *       salvage scan's regenerated xref).</li>
 * </ul>
 *
 * <p>All variants must open through the {@code byte[]}, {@code Path} and stream
 * entry points and extract the text in {@code output.txt}. Recovery is layered
 * (see {@code PdfDocument} header recovery): trim to a displaced {@code %PDF-},
 * else a fresh header for PDFium's own xref rebuild, else the salvage scan's
 * regenerated xref for files where PDFium trusts the stale xref.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class HeaderlessRecoveryTest {

    private static final List<String> VARIANTS = List.of(
            "headerless-same-length.pdf",
            "headerless-shifted.pdf",
            "headerless-mangled-zeroed-xref.pdf");

    private static Path fixture(String name) throws Exception {
        URL url = HeaderlessRecoveryTest.class.getResource("/pdfs/repair/headerless/" + name);
        assertNotNull(url, "fixture missing: " + name);
        return Path.of(url.toURI());
    }

    private static String expectedText() throws Exception {
        return Files.readString(fixture("output.txt"), StandardCharsets.UTF_8).strip();
    }

    private static void assertConverts(PdfDocument doc) throws Exception {
        assertEquals(1, doc.pageCount(), "recovered document must keep its page");
        String text = PdfTextExtractor.extractPage(doc, 0).plainText().strip();
        assertEquals(expectedText(), text, "extracted text must match output.txt");
    }

    @Test
    void sameLengthJunkHeaderOpensFromBytes() throws Exception {
        byte[] damaged = Files.readAllBytes(fixture("headerless-same-length.pdf"));
        try (PdfDocument doc = PdfDocument.open(damaged)) {
            assertConverts(doc);
        }
    }

    @Test
    void shiftedJunkPrefixOpensFromBytes() throws Exception {
        byte[] damaged = Files.readAllBytes(fixture("headerless-shifted.pdf"));
        try (PdfDocument doc = PdfDocument.open(damaged)) {
            assertConverts(doc);
        }
    }

    @Test
    void bothVariantsOpenFromPath() throws Exception {
        for (String variant : VARIANTS) {
            try (PdfDocument doc = PdfDocument.open(fixture(variant))) {
                assertConverts(doc);
            }
        }
    }

    @Test
    void bothVariantsOpenFromStream() throws Exception {
        for (String variant : VARIANTS) {
            byte[] damaged = Files.readAllBytes(fixture(variant));
            try (PdfDocument doc = PdfDocument.open(new ByteArrayInputStream(damaged))) {
                assertConverts(doc);
            }
        }
    }

    @Test
    void salvageRebuildProducesOpenablePdf() throws Exception {
        // Direct stage-3 check: end-to-end fixtures are rescued by earlier
        // stages, so verify the salvage scan's regenerated xref on its own.
        for (String variant : VARIANTS) {
            byte[] damaged = Files.readAllBytes(fixture(variant));
            byte[] rebuilt = PdfDocument.salvageRebuild(damaged);
            assertNotNull(rebuilt, "salvageRebuild must produce bytes for " + variant);
            assertTrue(new String(rebuilt, 0, 5, StandardCharsets.ISO_8859_1).startsWith("%PDF-"),
                    "rebuilt bytes must carry a fresh header: " + variant);
            try (PdfDocument doc = PdfDocument.open(rebuilt)) {
                assertConverts(doc);
            }
        }
        // No objects and no /Root: salvage declines.
        assertNull(PdfDocument.salvageRebuild(new byte[] {'n', 'o', 'p', 'e'}));
    }

    @Test
    void unrecoverableGarbageStillFails() throws Exception {
        // Recovery must not turn arbitrary junk into a document: no %PDF- marker
        // and no scannable objects means the original failure stands.
        byte[] garbage = new byte[4096];
        for (int i = 0; i < garbage.length; i++) {
            garbage[i] = (byte) ('A' + (i % 23));
        }
        assertThrows(JPDFiumException.class, () -> PdfDocument.open(garbage).close());
    }
}
