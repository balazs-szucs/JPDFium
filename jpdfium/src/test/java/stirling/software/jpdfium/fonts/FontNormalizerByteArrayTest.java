package stirling.software.jpdfium.fonts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.TestResources;
import stirling.software.jpdfium.doc.PdfFontAuditor;
import stirling.software.jpdfium.doc.PdfFontEmbedder;
import stirling.software.jpdfium.exception.FontNormalizationException;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.text.PageText;
import stirling.software.jpdfium.text.PdfTextExtractor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The byte-array normalization pass: re-subsetting through
 * {@link FontNormalizer} subset + embed, with the live-document entry points
 * refusing instead of reporting a fabricated zero result.
 */
class FontNormalizerByteArrayTest {

    @BeforeEach
    void requireFullNative() {
        assumeTrue(NativeRuntime.isFull(), "byte[] normalization requires the real native library");
        assumeTrue(PdfFontEmbedder.isAvailable(), "byte[] normalization requires qpdf font embedding");
    }

    private static byte[] minimal() throws IOException {
        return TestResources.read(FontNormalizerByteArrayTest.class, "/pdfs/general/minimal.pdf");
    }

    private static byte[] basicText() throws IOException {
        return TestResources.read(FontNormalizerByteArrayTest.class, "/pdfs/general/basic-text.pdf");
    }

    private static List<String> pageTexts(byte[] pdf) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return PdfTextExtractor.extractAll(doc).stream().map(PageText::plainText).toList();
        }
    }

    private static long fontDataSize(byte[] pdf, String baseName) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return PdfFontAuditor.audit(doc).fonts().stream()
                    .filter(font -> font.baseName().equals(baseName))
                    .mapToLong(PdfFontAuditor.FontInfo::fontDataSize)
                    .findFirst()
                    .orElse(-1);
        }
    }

    /** minimal.pdf with its Helvetica replaced by a full (unsubsetted) substitute program. */
    private static byte[] fullFontPdf() throws Exception {
        PdfFontEmbedder.Result embedded = PdfFontEmbedder.embedMissing(minimal());
        assumeTrue(embedded.embedded().contains("Helvetica"),
                "no Helvetica substitute installed: " + embedded.unresolved());
        return embedded.pdf();
    }

    @Test
    void liveDocumentEntryPointsRefuse() throws Exception {
        try (PdfDocument doc = PdfDocument.open(minimal())) {
            assertThrows(FontNormalizationException.class,
                    () -> FontNormalizer.normalizePage(doc, 0));
            assertThrows(FontNormalizationException.class,
                    () -> FontNormalizer.normalizeAll(doc));
        }
    }

    @Test
    void normalizeAllResubsetsFullEmbeddedFont() throws Exception {
        byte[] full = fullFontPdf();
        long beforeSize = fontDataSize(full, "Helvetica");
        assertTrue(beforeSize > 0, "fixture font must be embedded with a readable program");

        FontNormalizer.Outcome outcome = FontNormalizer.normalizeAll(full);

        assertTrue(outcome.result().resubset() >= 1,
                "full font must be re-subsetted: " + outcome.result());
        assertEquals(0, outcome.result().toUnicodeFixed());
        assertEquals(0, outcome.result().widthsRepaired());
        assertEquals(0, outcome.result().type1Converted());
        long afterSize = fontDataSize(outcome.pdf(), "Helvetica");
        assertTrue(afterSize > 0 && afterSize < beforeSize,
                "re-subset must shrink the embedded program: " + beforeSize + " -> " + afterSize);
        assertEquals(pageTexts(full), pageTexts(outcome.pdf()),
                "re-subsetting must not change extracted text");
    }

    @Test
    void normalizePageLeavesSharedFontAlone() throws Exception {
        byte[] full = fullFontPdf();

        FontNormalizer.Outcome outcome = FontNormalizer.normalizePage(full, 0);

        // Helvetica is drawn on every page; subsetting it to page 0 would drop
        // glyphs the other pages still draw, so the pass must leave it unchanged.
        assertEquals(0, outcome.result().resubset());
        assertSame(full, outcome.pdf());
    }

    @Test
    void normalizeAllLeavesCidSubsetsAlone() throws Exception {
        byte[] pdf = basicText();

        FontNormalizer.Outcome outcome = FontNormalizer.normalizeAll(pdf);

        assertEquals(3, outcome.result().fontsProcessed());
        assertEquals(0, outcome.result().resubset(),
                "CID fonts keep their glyph order and are never re-subsetted here");
        assertSame(pdf, outcome.pdf());
        assertEquals(pageTexts(pdf), pageTexts(outcome.pdf()));
    }

    @Test
    void pageIndexOutOfRangeIsRejected() throws Exception {
        byte[] pdf = basicText();
        assertThrows(IllegalArgumentException.class, () -> FontNormalizer.normalizePage(pdf, 5));
        assertThrows(IllegalArgumentException.class, () -> FontNormalizer.normalizePage(pdf, -1));
    }

    @Test
    void emptyAndCorruptBytesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> FontNormalizer.normalizeAll(new byte[0]));
        assertThrows(FontNormalizationException.class,
                () -> FontNormalizer.normalizeAll("not a pdf".getBytes(StandardCharsets.UTF_8)));
    }
}
