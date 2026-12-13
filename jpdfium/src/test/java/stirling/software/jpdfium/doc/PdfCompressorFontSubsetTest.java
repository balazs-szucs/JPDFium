package stirling.software.jpdfium.doc;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont;
import org.apache.pdfbox.pdmodel.font.encoding.WinAnsiEncoding;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.text.PdfTextExtractor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Opt-in font-subset pass of {@link PdfCompressor}: a fully embedded TrueType
 * program must shrink to its used glyphs while extracted text, page count,
 * rendering, and embedding status survive; CID documents must be left alone.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfCompressorFontSubsetTest {

    private static final String SAMPLE_TEXT = "Hello FD619 subset fonts";

    /** A one-page PDF embedding the full (unsubsetted) DejaVuSerif program. */
    private static byte[] fullFontPdf() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "native font inventory unavailable");
        Path ttf = Path.of("src/test/resources/fonts/DejaVuSerif.ttf");
        assumeTrue(Files.exists(ttf), "DejaVuSerif.ttf test font missing");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            PDTrueTypeFont font;
            try (InputStream in = Files.newInputStream(ttf)) {
                font = PDTrueTypeFont.load(doc, in, WinAnsiEncoding.INSTANCE);
            }
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(font, 18);
                content.newLineAtOffset(72, 720);
                content.showText(SAMPLE_TEXT);
                content.endText();
            }
            doc.save(out);
        }
        return out.toByteArray();
    }

    private static String extractedText(byte[] pdf) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            StringBuilder text = new StringBuilder();
            for (var pageText : PdfTextExtractor.extractAll(doc)) {
                text.append(pageText.plainText()).append('\n');
            }
            return text.toString();
        }
    }

    private static boolean fontStillEmbedded(byte[] pdf, String namePart) {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return PdfFontAuditor.inventory(doc).stream()
                    .anyMatch(r -> r.embedded() && r.baseName().contains(namePart));
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean hasVisibleInk(byte[] pdf) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            BufferedImage image = doc.renderImage(0, 72);
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (image.getRGB(x, y) != 0xFFFFFFFF) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    @Test
    void subsetFontsShrinksFullEmbeddedFontAndKeepsText() throws Exception {
        byte[] input = fullFontPdf();
        assertTrue(fontStillEmbedded(input, "DejaVuSerif"),
                "fixture must embed the full font program");
        String beforeText = extractedText(input);
        assertTrue(beforeText.contains(SAMPLE_TEXT), beforeText);

        PdfCompressor.CompressResultWithBytes noSubset;
        PdfCompressor.CompressResultWithBytes subset;
        try (PdfDocument doc = PdfDocument.open(input)) {
            noSubset = PdfCompressor.compress(doc,
                    CompressOptions.builder().subsetFonts(false).build());
        }
        try (PdfDocument doc = PdfDocument.open(input)) {
            subset = PdfCompressor.compress(doc,
                    CompressOptions.builder().subsetFonts(true).build());
        }

        assertTrue(subset.result().actions().stream().anyMatch(a -> a.startsWith("Subset")),
                "font-subset action expected: " + subset.result().actions()
                        + subset.result().warnings());
        // Size win attributable to the font pass alone (same options otherwise).
        assertTrue(subset.bytes().length < noSubset.bytes().length,
                "subset output (" + subset.bytes().length + ") must be smaller than "
                        + "unsubsetted output (" + noSubset.bytes().length + ")");
        assertTrue(subset.bytes().length < input.length,
                "subset output must be smaller than the input");
        // Text identity.
        assertEquals(beforeText, extractedText(subset.bytes()));
        // Validity trio: pages, rendering, embedding status.
        try (PdfDocument doc = PdfDocument.open(subset.bytes())) {
            assertEquals(1, doc.pageCount());
        }
        assertTrue(hasVisibleInk(subset.bytes()), "subset output must still render text");
        assertTrue(fontStillEmbedded(subset.bytes(), "DejaVuSerif"),
                "subsetted font must remain embedded");
    }

    @Test
    void subsetFontsIsOffByDefault() throws Exception {
        byte[] input = fullFontPdf();
        try (PdfDocument doc = PdfDocument.open(input)) {
            var result = PdfCompressor.compress(doc, CompressOptions.builder().build());
            assertFalse(result.result().actions().stream().anyMatch(a -> a.startsWith("Subset")),
                    "no preset or default may subset fonts: " + result.result().actions());
            assertEquals(input.length, result.result().originalSize());
        }
    }

    @Test
    void subsetFontsSkipsCidDocuments() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "native font inventory unavailable");
        Path source = Path.of(
                "src/test/resources/pdfs/general/basic-text.pdf");
        assumeTrue(Files.exists(source), "basic-text.pdf fixture missing");
        byte[] input = Files.readAllBytes(source);
        String beforeText = extractedText(input);
        try (PdfDocument doc = PdfDocument.open(input)) {
            var result = PdfCompressor.compress(doc,
                    CompressOptions.builder().subsetFonts(true).build());
            assertFalse(result.result().actions().stream().anyMatch(a -> a.startsWith("Subset")),
                    "CID fonts must never be subset by this pass");
            assertTrue(result.result().warnings().stream()
                            .anyMatch(w -> w.contains("font subsetting skipped")),
                    "expected a skip warning: " + result.result().warnings());
            assertEquals(beforeText, extractedText(result.bytes()));
        }
    }
}
