package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSNumber;
import org.apache.pdfbox.io.RandomAccessReadBuffer;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDFontDescriptor;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.text.PdfTextExtractor;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * /MissingWidth and width-less-program fallback in the font embedder.
 * The synth trio under synth/missing-width/ carries four fonts (partial widths
 * without a descriptor, no widths, standard-14 Helvetica receiving a
 * width-less program, and a CID descendant with neither /W nor /DW); see its
 * README for the probe findings behind each assertion.
 */
class MissingWidthFallbackTest {

    private static final COSName MISSING_WIDTH = COSName.getPDFName("MissingWidth");

    /** Width facts copied out of a font dictionary while its document is open. */
    private record FontFacts(
            int firstChar, List<Integer> widths, Integer missingWidth, boolean hasW, boolean hasDW) {

        int widthAt(int code) {
            return widths.get(code - firstChar);
        }
    }

    @Test
    void synthMissingWidthPdfEmbedsToExpectedPlainText() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        byte[] input;
        String expected;
        try (InputStream in = MissingWidthFallbackTest.class.getResourceAsStream(
                "/synth/missing-width/input.pdf")) {
            assertNotNull(in, "synth/missing-width/input.pdf missing from test resources");
            input = in.readAllBytes();
        }
        try (InputStream in = MissingWidthFallbackTest.class.getResourceAsStream(
                "/synth/missing-width/output.txt")) {
            assertNotNull(in, "synth/missing-width/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        // Before embedding, F1 codes outside its partial /Widths collapse to
        // the spec-default MissingWidth 0 and extraction drops the repeats.
        try (PdfDocument doc = PdfDocument.open(input)) {
            String before = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertNotEquals(expected.replace("\r\n", "\n"), before.replace("\r\n", "\n"),
                    "pre-embed extraction must differ (uncovered codes collapse)");
            assertTrue(before.contains("ABABAB"), "covered codes extract before embedding");
            assertFalse(before.contains("CCCCCC"), "uncovered codes collapse before embedding");
        }

        byte[] good = arialProgram();
        byte[] embedded = PdfFontEmbedder.embed(
                input,
                Map.of(
                        "PartialArial", good,
                        "PlainArial", good,
                        "Helvetica", broken(good),
                        "FakeCID", good));
        try (PdfDocument doc = PdfDocument.open(embedded)) {
            String actual = PdfTextExtractor.extractPage(doc, 0).plainText();
            assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
        }

        FontFacts partial;
        FontFacts plain;
        FontFacts helvetica;
        FontFacts cidDescendant;
        try (PDDocument doc = Loader.loadPDF(new RandomAccessReadBuffer(embedded))) {
            partial = factsOf(doc, "PartialArial");
            plain = factsOf(doc, "PlainArial");
            helvetica = factsOf(doc, "Helvetica");
            cidDescendant = factsOf(doc, "FakeCID");
        }

        // F1: existing partial widths kept verbatim; the new descriptor
        // records /MissingWidth from the program (.notdef advance 750), so
        // uncovered codes now advance instead of collapsing.
        assertEquals(65, partial.firstChar());
        assertEquals(List.of(1000, 200), partial.widths());
        assertEquals(750, partial.missingWidth());

        // F2: widths synthesized from the good program (ArialMT 'A' is 666),
        // with the same /MissingWidth recorded on the new descriptor.
        assertEquals(256, plain.widths().size());
        assertEquals(666, plain.widthAt(65));
        assertEquals(750, plain.missingWidth());

        // F3: the width-less program paints glyphs whose advances are all
        // zero. Inked codes record the 1000 fallback instead of cementing
        // zeros; the legitimately empty space glyph keeps its 0.
        assertEquals(1000, helvetica.widthAt(65));
        assertEquals(1000, helvetica.widthAt(105));
        assertEquals(0, helvetica.widthAt(32));
        assertEquals(1000, helvetica.missingWidth());

        // F4: a CID descendant gains neither /W nor /DW from embedding; its
        // layout stays DW-driven (spec default 1000), as before embedding.
        assertFalse(cidDescendant.hasW(), "no /W synthesized for CID fonts");
        assertFalse(cidDescendant.hasDW(), "no /DW synthesized for CID fonts");
    }

    private static FontFacts factsOf(PDDocument doc, String baseName) {
        for (var object : doc.getDocument().getObjectsByType(COSName.FONT)) {
            if (!(object.getObject() instanceof COSDictionary font)) continue;
            String subtype = font.getNameAsString(COSName.SUBTYPE);
            String name = font.getNameAsString(COSName.BASE_FONT);
            if (name == null || !name.replaceFirst("^[A-Z]{6}\\+", "").equals(baseName)) continue;
            if ("CIDFontType0".equals(subtype) || "CIDFontType2".equals(subtype)) continue;
            COSDictionary target = font;
            boolean hasW = false;
            boolean hasDW = false;
            if ("Type0".equals(subtype)) {
                COSArray descendants = (COSArray) font.getDictionaryObject(COSName.DESCENDANT_FONTS);
                target = (COSDictionary) descendants.getObject(0);
                hasW = target.containsKey(COSName.W);
                hasDW = target.containsKey(COSName.DW);
            }
            List<Integer> widths = new ArrayList<>();
            int firstChar = 0;
            if (target.getDictionaryObject(COSName.WIDTHS) instanceof COSArray array) {
                firstChar = intOf(target, COSName.FIRST_CHAR);
                for (int i = 0; i < array.size(); i++) {
                    widths.add(((COSNumber) array.getObject(i)).intValue());
                }
            }
            Integer missingWidth = null;
            if (target.getDictionaryObject(COSName.FONT_DESC) instanceof COSDictionary descriptor
                    && descriptor.getDictionaryObject(MISSING_WIDTH) instanceof COSNumber number) {
                missingWidth = number.intValue();
            }
            return new FontFacts(firstChar, widths, missingWidth, hasW, hasDW);
        }
        throw new IllegalStateException("font not found: " + baseName);
    }

    private static int intOf(COSDictionary dict, COSName name) {
        return ((COSNumber) dict.getDictionaryObject(name)).intValue();
    }

    private static byte[] arialProgram() throws Exception {
        byte[] pdf = Files.readAllBytes(Path.of(
                MissingWidthFallbackTest.class.getResource("/pdfs/general/basic-text.pdf").toURI()));
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            for (PDPage page : doc.getPages()) {
                PDResources resources = page.getResources();
                if (resources == null) continue;
                for (COSName name : resources.getFontNames()) {
                    PDFont font = resources.getFont(name);
                    String fontName = font.getName();
                    if (fontName == null) continue;
                    if (!fontName.replaceFirst("^[A-Z]{6}\\+", "").equals("ArialMT")) continue;
                    PDFontDescriptor descriptor = font.getFontDescriptor();
                    if (descriptor == null || descriptor.getFontFile2() == null) continue;
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    try (var in = descriptor.getFontFile2().createInputStream()) {
                        in.transferTo(out);
                    }
                    return out.toByteArray();
                }
            }
        }
        throw new IllegalStateException("ArialMT program not found in basic-text.pdf");
    }

    /** A copy of the program with every hmtx advance zeroed: it paints, but lacks widths. */
    private static byte[] broken(byte[] ttf) {
        byte[] copy = ttf.clone();
        ByteBuffer buffer = ByteBuffer.wrap(copy);
        int numTables = buffer.getShort(4) & 0xFFFF;
        int hmtxOffset = -1;
        int hheaOffset = -1;
        for (int i = 0; i < numTables; i++) {
            int record = 12 + 16 * i;
            int tag = buffer.getInt(record);
            if (tag == 0x686D7478) hmtxOffset = buffer.getInt(record + 8);
            if (tag == 0x68686561) hheaOffset = buffer.getInt(record + 8);
        }
        assertTrue(hmtxOffset >= 0 && hheaOffset >= 0, "fixture program must carry hmtx/hhea");
        int numMetrics = buffer.getShort(hheaOffset + 34) & 0xFFFF;
        for (int i = 0; i < numMetrics; i++) {
            buffer.putShort(hmtxOffset + 4 * i, (short) 0);
        }
        return copy;
    }
}
