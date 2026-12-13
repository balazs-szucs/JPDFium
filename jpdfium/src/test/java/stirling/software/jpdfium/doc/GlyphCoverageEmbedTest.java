package stirling.software.jpdfium.doc;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Drawn-glyph coverage for the CID remap guard in font embedding.
 *
 * <p>The guard refuses a CIDToGIDMap remap when a drawn CID has no donor glyph
 * or no /ToUnicode entry. "Drawn" must include every stream that can paint
 * text with the font, not only page content: annotation appearance streams
 * and Type 3 CharProcs included. Synth trio in {@code synth/glyph-coverage/}:
 * an Identity CID font whose page draws CID 1 while an annotation /AP stream
 * draws CID 2 (mapped to U+FFFF, in no donor), the same font reached from a
 * Type 3 CharProc drawing CID 2, and a simple-font positive control used only
 * inside a conforming annotation appearance stream.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class GlyphCoverageEmbedTest {

    @Test
    void annotApDrawnCidWithoutDonorGlyphBlocksRemap(@TempDir Path temp) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] input = synth("annot-ap-cid.pdf");
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            assertTrue(page.extractText().contains("A"), "fixture page text must extract");
        }

        PdfFontEmbedder.Result result =
                PdfFontEmbedder.embedMissing(input, arialDonorDir(temp));
        assertTrue(result.embedded().isEmpty(),
                "AP-drawn CID 2 has no donor glyph; the remap must be refused: " + result);
        assertEquals(List.of("ArialMT"), result.unresolved());
        assertArrayEquals(input, result.pdf(), "a refused remap must leave the document untouched");
    }

    @Test
    void type3CharProcDrawnCidWithoutDonorGlyphBlocksRemap(@TempDir Path temp) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] input = synth("type3-charproc-cid.pdf");

        PdfFontEmbedder.Result result =
                PdfFontEmbedder.embedMissing(input, arialDonorDir(temp));
        assertTrue(result.embedded().isEmpty(),
                "CharProc-drawn CID 2 has no donor glyph; the remap must be refused: " + result);
        assertEquals(List.of("ArialMT"), result.unresolved());
        assertArrayEquals(input, result.pdf(), "a refused remap must leave the document untouched");
    }

    @Test
    void simpleFontUsedOnlyInAnnotationAppearanceEmbedsAndRenders(@TempDir Path temp)
            throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] input = synth("simple-font-ap.pdf");
        Path donorDir = liberationSansDir(temp);
        long donorLength = Files.size(donorDir.resolve("LiberationSans-Regular.ttf"));

        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(input, donorDir);
        assertEquals(List.of("Helvetica"), result.embedded(), result.unresolved().toString());

        try (PDDocument pdf = Loader.loadPDF(result.pdf())) {
            COSDictionary font = (COSDictionary) pdf.getPage(0).getResources()
                    .getCOSObject().getCOSDictionary(COSName.FONT)
                    .getDictionaryObject(COSName.getPDFName("F2"));
            COSDictionary descriptor = font.getCOSDictionary(COSName.FONT_DESC);
            assertNotNull(descriptor, "embedded font must gain a descriptor");
            COSStream program = (COSStream) descriptor.getDictionaryObject(COSName.FONT_FILE2);
            assertNotNull(program, "embedded font must carry a program");
            try (InputStream in = program.createInputStream()) {
                long embeddedLength = in.readAllBytes().length;
                // Subsetting to the reachable WinAnsi codes is attempted, but
                // the verified fallback keeps the whole donor program; either
                // way the AP glyphs must survive (checked by render below).
                assertTrue(embeddedLength > 0 && embeddedLength <= donorLength,
                        "embedded program must be present and no larger than the donor: "
                                + embeddedLength + " vs " + donorLength);
            }
        }

        try (PdfDocument before = PdfDocument.open(input);
             PdfDocument after = PdfDocument.open(result.pdf());
             PdfPage pageBefore = before.page(0);
             PdfPage pageAfter = after.page(0)) {
            assertEquals(pageBefore.extractText(), pageAfter.extractText(),
                    "text extraction must be identical after embedding");
            // AP Rect [72 640 272 680] on a 612x792 page, rendered at 72 dpi.
            assertTrue(darkPixels(pageBefore.renderImage(72), 72, 112, 272, 152) > 50,
                    "source AP text must render");
            assertTrue(darkPixels(pageAfter.renderImage(72), 72, 112, 272, 152) > 50,
                    "embedded AP text must still render");
        }
    }

    private static byte[] synth(String name) throws Exception {
        URL url = GlyphCoverageEmbedTest.class.getResource("/synth/glyph-coverage/" + name);
        assertNotNull(url, "synth fixture missing: " + name);
        return Files.readAllBytes(Path.of(url.toURI()));
    }

    private static int darkPixels(BufferedImage image, int x0, int y0, int x1, int y1) {
        int dark = 0;
        for (int y = y0; y < y1 && y < image.getHeight(); y++) {
            for (int x = x0; x < x1 && x < image.getWidth(); x++) {
                int rgb = image.getRGB(x, y);
                if (((rgb >> 16) & 0xFF) + ((rgb >> 8) & 0xFF) + (rgb & 0xFF) < 600) dark++;
            }
        }
        return dark;
    }

    /** Directory holding the ArialMT donor extracted from the basic-text fixture. */
    private static Path arialDonorDir(Path temp) throws Exception {
        byte[] data = embeddedArialProgram();
        Path dir = Files.createDirectories(temp.resolve("arial"));
        Files.write(dir.resolve("ArialMT.ttf"), data);
        return dir;
    }

    private static byte[] embeddedArialProgram() throws Exception {
        byte[] fixture = Files.readAllBytes(Path.of(GlyphCoverageEmbedTest.class
                .getResource("/pdfs/general/basic-text.pdf").toURI()));
        try (PDDocument pdf = Loader.loadPDF(fixture)) {
            PDResources resources = pdf.getPage(0).getResources();
            for (COSName name : resources.getFontNames()) {
                PDFont font = resources.getFont(name);
                String fontName = font.getName();
                if (fontName.length() > 7 && fontName.charAt(6) == '+') {
                    fontName = fontName.substring(7);
                }
                if (!"ArialMT".equals(fontName)) continue;
                var descriptor = font.getFontDescriptor();
                assertNotNull(descriptor);
                assertNotNull(descriptor.getFontFile2(), "fixture must embed ArialMT");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (var in = descriptor.getFontFile2().createInputStream()) {
                    in.transferTo(out);
                }
                assertFalse(out.toByteArray().length == 0, "fixture ArialMT program must not be empty");
                return out.toByteArray();
            }
        }
        throw new AssertionError("basic-text.pdf fixture must contain ArialMT");
    }

    private static Path liberationSansDir(Path temp) throws IOException {
        Path dir = Files.createDirectories(temp.resolve("fonts"));
        try (InputStream font = PDDocument.class.getResourceAsStream(
                "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            assertNotNull(font, "PDFBox no longer bundles LiberationSans");
            Files.copy(font, dir.resolve("LiberationSans-Regular.ttf"));
        }
        return dir;
    }
}
