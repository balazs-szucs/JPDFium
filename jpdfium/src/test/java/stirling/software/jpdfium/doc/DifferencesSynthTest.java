package stirling.software.jpdfium.doc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.text.PdfTextExtractor;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * /Differences glyph-name -> Unicode completeness in the qpdf font writer.
 * Integration case uses the synth trio under synth/differences/ (DejaVuSans donor,
 * one code 0xE9 per font); the control case pins names that must stay unresolved.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class DifferencesSynthTest {

    @Test
    void synthDifferencesPdfExtractsExpectedTextAfterEmbedding(@TempDir Path empty)
            throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        byte[] input;
        String expected;
        try (InputStream in =
                DifferencesSynthTest.class.getResourceAsStream("/synth/differences/input.pdf")) {
            assertNotNull(in, "synth/differences/input.pdf missing from test resources");
            input = in.readAllBytes();
        }
        try (InputStream in =
                DifferencesSynthTest.class.getResourceAsStream("/synth/differences/output.txt")) {
            assertNotNull(in, "synth/differences/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(input, empty);
        assertTrue(
                result.embedded().contains("DejaVuSans"),
                "DejaVuSans substitute must be installed: " + result.unresolved());
        String actual;
        try (PdfDocument doc = PdfDocument.open(result.pdf())) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(
                expected.replace("\r\n", "\n").stripTrailing(),
                actual.replace("\r\n", "\n").stripTrailing());
        try (PDDocument pdf = Loader.loadPDF(result.pdf())) {
            PDResources resources = pdf.getPage(0).getResources();
            // st / longst / underscore and multi-uni ligature spellings carry the
            // presentation-form codepoint in the generated ToUnicode.
            assertTrue(toUnicodeOf(resources, "F8").contains("<E9> <FB06>"), "st -> FB06");
            assertTrue(toUnicodeOf(resources, "F9").contains("<E9> <FB05>"), "longst -> FB05");
            assertTrue(toUnicodeOf(resources, "F10").contains("<E9> <FB01>"), "f_i -> FB01");
            assertTrue(
                    toUnicodeOf(resources, "F14").contains("<E9> <FB01>"), "uni00660069 -> FB01");
            // A post-only glyph (.fina variant, no cmap entry) still gets a
            // ToUnicode entry from its base name.
            assertTrue(
                    toUnicodeOf(resources, "F19").contains("<E9> <066E>"), "uni066E.fina -> 066E");
            // Astral uXXXXX is packed as a surrogate pair.
            assertTrue(
                    toUnicodeOf(resources, "F22").contains("<E9> <D83DDE00>"), "u1F600 -> pair");
        }
    }

    @Test
    void unresolvedDifferencesNamesStayNotdef(@TempDir Path empty) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        // Controls that already resolved must keep resolving to the same glyph.
        String[][] resolved = {
            {"F1", "ff"},
            {"F2", "fi"},
            {"F3", "uniFB06"},
            {"F4", "longst"},
            {"F5", "f_i"},
            {"F6", "uni00660069"},
            {"F7", "A.swash"},
            {"F8", "uni0041"},
        };
        // Names with no single-scalar reading in the donor: custom names carry no
        // Unicode, glyphNNNNN numbers are not Unicode values (nor substitute glyph
        // ids), ft has no ligature codepoint or DejaVu glyph, and malformed or
        // lowercase-hex uXXXX / out-of-range forms are rejected by the AGL rules.
        String[][] unresolved = {
            {"G1", ".notdef"},
            {"G2", "glyph00065"},
            {"G3", "glyph123"},
            {"G4", "myglyph"},
            {"G5", "ft"},
            {"G6", "u004a"},
            {"G7", "uni41Z1"},
            {"G8", "u110000"},
        };
        byte[] input = differencesPdf(resolved, unresolved);
        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(input, empty);
        assertTrue(
                result.embedded().contains("DejaVuSans"),
                "DejaVuSans substitute must be installed: " + result.unresolved());
        try (PDDocument pdf = Loader.loadPDF(result.pdf())) {
            PDResources resources = pdf.getPage(0).getResources();
            float notdef = widthOf(resources, "G1");
            assertEquals(notdef, widthOf(resources, "G2"), "glyph00065 stays unresolved");
            assertEquals(notdef, widthOf(resources, "G3"), "glyph123 stays unresolved");
            assertEquals(notdef, widthOf(resources, "G4"), "custom names stay unresolved");
            assertEquals(notdef, widthOf(resources, "G5"), "ft has no donor glyph/codepoint");
            assertEquals(notdef, widthOf(resources, "G6"), "lowercase uXXXX stays unresolved");
            assertEquals(notdef, widthOf(resources, "G7"), "invalid uniXXXX stays unresolved");
            assertEquals(notdef, widthOf(resources, "G8"), "out-of-range uXXXXX stays unresolved");
            assertFalse(
                    toUnicodeOf(resources, "G2").contains("<E9>"),
                    "glyph00065 must not invent a ToUnicode entry");
            assertNotEquals(
                    widthOf(resources, "F3"), widthOf(resources, "F4"), "longst (FB05) != st (FB06)");
            assertNotEquals(widthOf(resources, "F4"), notdef, "longst resolves past .notdef");
            assertEquals(widthOf(resources, "F2"), widthOf(resources, "F5"), "f_i == fi glyph");
            assertEquals(
                    widthOf(resources, "F2"), widthOf(resources, "F6"), "uni00660069 == fi glyph");
            assertEquals(widthOf(resources, "F8"), widthOf(resources, "F7"), "A.swash == A glyph");
            assertNotEquals(widthOf(resources, "F1"), notdef, "ff ligature resolves");
            assertTrue(toUnicodeOf(resources, "F4").contains("<E9> <FB05>"), "longst -> FB05");
            assertTrue(toUnicodeOf(resources, "F6").contains("<E9> <FB01>"), "uni00660069 -> FB01");
        }
    }

    private static byte[] differencesPdf(String[][] first, String[][] second) throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            COSDictionary fonts = new COSDictionary();
            StringBuilder content = new StringBuilder("BT ");
            int row = 0;
            for (String[][] group : new String[][][] {first, second}) {
                for (String[] entry : group) {
                    fonts.setItem(entry[0], differencesFont(entry[1]));
                    content.append('/')
                            .append(entry[0])
                            .append(" 12 Tf 40 ")
                            .append(700 - 14 * row++)
                            .append(" Td (X) Tj ");
                }
            }
            content.append("ET");
            COSDictionary resources = new COSDictionary();
            resources.setItem(COSName.FONT, fonts);
            page.setResources(new PDResources(resources));
            page.setContents(
                    new PDStream(
                            pdf,
                            new ByteArrayInputStream(
                                    content.toString().getBytes(StandardCharsets.US_ASCII))));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private static COSDictionary differencesFont(String glyphName) {
        COSDictionary font = new COSDictionary();
        font.setItem(COSName.TYPE, COSName.FONT);
        font.setItem(COSName.SUBTYPE, COSName.TYPE1);
        font.setName(COSName.BASE_FONT, "DejaVuSans");
        COSDictionary encoding = new COSDictionary();
        COSArray differences = new COSArray();
        differences.add(COSInteger.get(0xE9));
        differences.add(COSName.getPDFName(glyphName));
        encoding.setItem(COSName.DIFFERENCES, differences);
        font.setItem(COSName.ENCODING, encoding);
        font.setItem(COSName.FONT_DESC, new COSDictionary());
        return font;
    }

    private static float widthOf(PDResources resources, String key) throws Exception {
        return resources.getFont(COSName.getPDFName(key)).getWidth(0xE9);
    }

    private static String toUnicodeOf(PDResources resources, String key) throws Exception {
        COSDictionary font = resources.getFont(COSName.getPDFName(key)).getCOSObject();
        COSStream stream = (COSStream) font.getDictionaryObject(COSName.TO_UNICODE);
        if (stream == null) {
            return "";
        }
        try (InputStream in = stream.createInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
