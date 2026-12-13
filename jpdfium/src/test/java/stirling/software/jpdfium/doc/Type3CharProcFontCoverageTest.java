package stirling.software.jpdfium.doc;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.common.PDStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A font referenced only from a Type3 CharProc (never from a page, form or
 * pattern content stream) must still count as drawn wherever glyph coverage
 * decides whether a font program may be substituted or subsetted.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class Type3CharProcFontCoverageTest {

    /** Donor ArialMT embedded in basic-text.pdf provides the substitute program. */
    private record Donor(String baseName, byte[] data) {}

    private static Donor donor() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        byte[] fixture = Files.readAllBytes(
                Path.of(Type3CharProcFontCoverageTest.class
                        .getResource("/pdfs/general/basic-text.pdf").toURI()));
        try (PDDocument doc = Loader.loadPDF(fixture)) {
            PDResources resources = doc.getPage(0).getResources();
            for (COSName name : resources.getFontNames()) {
                PDFont font = resources.getFont(name);
                String fontName = font.getName();
                if (fontName.length() > 7 && fontName.charAt(6) == '+') {
                    fontName = fontName.substring(7);
                }
                if (!"ArialMT".equals(fontName)) continue;
                var descriptor = font.getFontDescriptor();
                if (descriptor == null || descriptor.getFontFile2() == null) continue;
                try (InputStream in = descriptor.getFontFile2().createInputStream()) {
                    return new Donor("ArialMT", in.readAllBytes());
                }
            }
        }
        throw new AssertionError("fixture must contain ArialMT");
    }

    private static Path donorDir(Donor donor) throws IOException {
        Path dir = Files.createTempDirectory("jpdfium-type3-charproc");
        Files.write(dir.resolve(donor.baseName() + ".ttf"), donor.data());
        return dir;
    }

    private static void deleteDir(Path dir) throws IOException {
        if (dir == null) return;
        try (var files = Files.list(dir)) {
            for (Path file : files.toList()) Files.deleteIfExists(file);
        }
        Files.deleteIfExists(dir);
    }

    @Test
    void drawnCidWithoutDonorGlyphInType3CharProcLeavesCidFontUnresolved() throws Exception {
        Donor donor = donor();
        Path dir = donorDir(donor);
        try {
            byte[] input = type3CharProcCidPdf(donor.baseName(),
                    "<0001> <0041>\n<0002> <FFFF>",
                    "1000 0 0 0 1000 1000 d1 BT /F1 12 Tf <00010002> Tj ET");
            PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(input, dir);
            assertTrue(result.embedded().isEmpty(),
                    "drawn-in-CharProc CID without donor glyph must not remap: " + result);
            assertTrue(result.unresolved().contains(donor.baseName()), result.unresolved().toString());
            assertArrayEquals(input, result.pdf(),
                    "a rejected substitute must leave the document untouched");
        } finally {
            deleteDir(dir);
        }
    }

    @Test
    void coveredCidDrawnInType3CharProcStillRemaps() throws Exception {
        Donor donor = donor();
        Path dir = donorDir(donor);
        try {
            byte[] input = type3CharProcCidPdf(donor.baseName(),
                    "<0001> <0041>",
                    "1000 0 0 0 1000 1000 d1 BT /F1 12 Tf <0001> Tj ET");
            PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(input, dir);
            assertTrue(result.embedded().contains(donor.baseName()),
                    "covered CharProc-drawn CID must remap: " + result.unresolved());
            try (PDDocument pdf = Loader.loadPDF(result.pdf())) {
                COSDictionary type3 = type3Font(pdf);
                COSDictionary inner = innerFont(type3, "F1");
                COSArray descendants = (COSArray) inner.getDictionaryObject(COSName.DESCENDANT_FONTS);
                COSDictionary descendant = (COSDictionary) descendants.getObject(0);
                COSDictionary descriptor = (COSDictionary) descendant.getDictionaryObject(COSName.FONT_DESC);
                assertNotNull(descriptor);
                assertTrue(descriptor.containsKey(COSName.FONT_FILE2),
                        "the substitute program must be installed");
                COSBase mapping = descendant.getDictionaryObject(COSName.CID_TO_GID_MAP);
                assertTrue(mapping instanceof COSStream,
                        "a differing glyph order must produce a /CIDToGIDMap stream");
            }
        } finally {
            deleteDir(dir);
        }
    }

    @Test
    void simpleFontReferencedOnlyFromType3CharProcIsEmbedded() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        Path dir = Files.createTempDirectory("jpdfium-type3-simple");
        try {
            try (InputStream font = PDDocument.class.getResourceAsStream(
                    "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
                assertNotNull(font, "PDFBox no longer bundles LiberationSans");
                Files.copy(font, dir.resolve("LiberationSans-Regular.ttf"));
            }
            byte[] input = type3CharProcSimplePdf(
                    "1000 0 0 0 1000 1000 d1 BT /F1 12 Tf (Hello) Tj ET");
            PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(input, dir);
            assertTrue(result.embedded().contains("Helvetica"),
                    "CharProc-only simple font must be embedded: " + result.unresolved());
        } finally {
            deleteDir(dir);
        }
    }

    @Test
    void charProcOnlyFontIsInventoried() throws Exception {
        Donor donor = donor();
        byte[] input = type3CharProcCidPdf(donor.baseName(), "<0001> <0041>",
                "1000 0 0 0 1000 1000 d1 BT /F1 12 Tf <0001> Tj ET");
        List<PdfFontAuditor.FontResource> inventory = PdfFontAuditor.inventoryBytes(input);
        assertTrue(inventory.stream().anyMatch(r -> donor.baseName().equals(r.baseName())
                        && "Type0".equals(r.subtype())),
                "CharProc-only CID font must be inventoried: " + inventory);
    }

    @Test
    void removeUnreferencedResourcesKeepsType3CharProcFont() throws Exception {
        Donor donor = donor();
        byte[] input = type3CharProcCidPdf(donor.baseName(), "<0001> <0041>",
                "1000 0 0 0 1000 1000 d1 BT /F1 12 Tf <0001> Tj ET");
        byte[] optimized = PdfOptimizer.removeUnreferencedResources(input);
        assertNotNull(optimized, "qpdf optimize must produce output");
        try (PDDocument pdf = Loader.loadPDF(optimized)) {
            COSDictionary type3 = type3Font(pdf);
            assertNotNull(type3, "Type3 font must survive resource cleanup");
            COSDictionary inner = innerFont(type3, "F1");
            assertNotNull(inner, "CharProc-only font must stay in the Type3 resources");
            assertTrue(inner.containsKey(COSName.SUBTYPE), "inner font dict must keep its subtype");
        }
    }

    // ---- fixture builders -------------------------------------------------

    /** CID font (/F1) moved into a Type3 font's resources; only its CharProc draws it. */
    private static byte[] type3CharProcCidPdf(String baseFont, String toUnicodeEntries,
            String charProcContent) throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            pdf.addPage(page);
            COSDictionary cidFont = identityCidFont(baseFont, toUnicodeEntries);
            COSStream charProc = procStream(pdf, charProcContent);
            COSDictionary type3 = type3Font(charProc, cidFont);
            COSDictionary fonts = new COSDictionary();
            fonts.setItem("T3", type3);
            page.setResources(new PDResources(resourcesWithFonts(fonts)));
            page.setContents(new PDStream(pdf, new ByteArrayInputStream(
                    "BT /T3 12 Tf 72 700 Td (a) Tj ET".getBytes(StandardCharsets.US_ASCII))));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    /** Simple Helvetica (/F1) moved into a Type3 font's resources; only its CharProc draws it. */
    private static byte[] type3CharProcSimplePdf(String charProcContent) throws Exception {
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            pdf.addPage(page);
            COSDictionary simple = new COSDictionary();
            simple.setItem(COSName.TYPE, COSName.FONT);
            simple.setItem(COSName.SUBTYPE, COSName.TYPE1);
            simple.setName(COSName.BASE_FONT, "Helvetica");
            simple.setItem(COSName.ENCODING, COSName.WIN_ANSI_ENCODING);
            COSStream charProc = procStream(pdf, charProcContent);
            COSDictionary type3 = type3Font(charProc, simple);
            COSDictionary fonts = new COSDictionary();
            fonts.setItem("T3", type3);
            page.setResources(new PDResources(resourcesWithFonts(fonts)));
            page.setContents(new PDStream(pdf, new ByteArrayInputStream(
                    "BT /T3 12 Tf 72 700 Td (a) Tj ET".getBytes(StandardCharsets.US_ASCII))));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            pdf.save(out);
            return out.toByteArray();
        }
    }

    private static COSStream procStream(PDDocument pdf, String content) throws IOException {
        COSStream stream = new COSStream();
        try (OutputStream out = stream.createOutputStream()) {
            out.write(content.getBytes(StandardCharsets.US_ASCII));
        }
        return stream;
    }

    private static COSDictionary type3Font(COSStream charProc,
            COSDictionary innerFont) {
        COSDictionary procs = new COSDictionary();
        procs.setItem("a", charProc);
        COSDictionary encoding = new COSDictionary();
        encoding.setItem(COSName.TYPE, COSName.getPDFName("Encoding"));
        COSArray differences = new COSArray();
        differences.add(COSInteger.get(97));
        differences.add(COSName.getPDFName("a"));
        encoding.setItem(COSName.DIFFERENCES, differences);
        COSDictionary innerFonts = new COSDictionary();
        innerFonts.setItem("F1", innerFont);
        COSDictionary resources = resourcesWithFonts(innerFonts);
        COSDictionary type3 = new COSDictionary();
        type3.setItem(COSName.TYPE, COSName.FONT);
        type3.setItem(COSName.SUBTYPE, COSName.TYPE3);
        type3.setName(COSName.NAME, "T3");
        COSArray bbox = new COSArray();
        for (int v : new int[] {0, 0, 1000, 1000}) bbox.add(COSInteger.get(v));
        type3.setItem(COSName.getPDFName("FontBBox"), bbox);
        COSArray matrix = new COSArray();
        for (float v : new float[] {0.001f, 0, 0, 0.001f, 0, 0}) {
            matrix.add(new COSFloat(v));
        }
        type3.setItem(COSName.getPDFName("FontMatrix"), matrix);
        type3.setItem(COSName.getPDFName("CharProcs"), procs);
        type3.setItem(COSName.ENCODING, encoding);
        type3.setInt(COSName.FIRST_CHAR, 97);
        type3.setInt(COSName.LAST_CHAR, 97);
        COSArray widths = new COSArray();
        widths.add(COSInteger.get(1000));
        type3.setItem(COSName.WIDTHS, widths);
        type3.setItem(COSName.RESOURCES, resources);
        return type3;
    }

    private static COSDictionary resourcesWithFonts(COSDictionary fonts) {
        COSDictionary resources = new COSDictionary();
        resources.setItem(COSName.FONT, fonts);
        return resources;
    }

    private static COSDictionary identityCidFont(String baseFont, String toUnicodeEntries)
            throws Exception {
        COSDictionary descriptor = new COSDictionary();
        descriptor.setItem(COSName.TYPE, COSName.FONT_DESC);
        descriptor.setName(COSName.FONT_NAME, baseFont);
        descriptor.setInt(COSName.FLAGS, 4);
        descriptor.setItem(COSName.FONT_BBOX, new COSArray());
        descriptor.setInt(COSName.ITALIC_ANGLE, 0);
        descriptor.setInt(COSName.ASCENT, 900);
        descriptor.setInt(COSName.DESCENT, -200);
        descriptor.setInt(COSName.CAP_HEIGHT, 700);
        descriptor.setInt(COSName.STEM_V, 80);
        COSDictionary cidSystemInfo = new COSDictionary();
        cidSystemInfo.setString(COSName.REGISTRY, "Adobe");
        cidSystemInfo.setString(COSName.ORDERING, "Identity");
        cidSystemInfo.setInt(COSName.SUPPLEMENT, 0);
        COSDictionary descendant = new COSDictionary();
        descendant.setItem(COSName.TYPE, COSName.FONT);
        descendant.setItem(COSName.SUBTYPE, COSName.CID_FONT_TYPE2);
        descendant.setName(COSName.BASE_FONT, baseFont);
        descendant.setItem(COSName.CIDSYSTEMINFO, cidSystemInfo);
        descendant.setInt(COSName.DW, 1000);
        descendant.setItem(COSName.FONT_DESC, descriptor);
        COSArray descendants = new COSArray();
        descendants.add(descendant);
        COSDictionary font = new COSDictionary();
        font.setItem(COSName.TYPE, COSName.FONT);
        font.setItem(COSName.SUBTYPE, COSName.TYPE0);
        font.setName(COSName.BASE_FONT, baseFont);
        font.setItem(COSName.ENCODING, COSName.IDENTITY_H);
        font.setItem(COSName.DESCENDANT_FONTS, descendants);
        String entries = toUnicodeEntries.strip();
        String body = ("%d beginbfchar\n%s\nendbfchar")
                .formatted(entries.split("\\s*\n\\s*").length, entries);
        COSStream toUnicode = new COSStream();
        try (OutputStream out = toUnicode.createOutputStream()) {
            out.write(("""
                    /CIDInit /ProcSet findresource begin
                    12 dict begin
                    begincmap
                    /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                    /CMapName /Adobe-Identity-UCS def
                    /CMapType 2 def
                    1 begincodespacerange
                    <0000> <FFFF>
                    endcodespacerange
                    %s
                    endcmap
                    CMapName currentdict /CMap defineresource pop
                    end
                    end
                    """.formatted(body)).getBytes(StandardCharsets.US_ASCII));
        }
        font.setItem(COSName.TO_UNICODE, toUnicode);
        return font;
    }

    private static COSDictionary fontsOf(PDPage page) {
        return (COSDictionary) page.getResources().getCOSObject().getDictionaryObject(COSName.FONT);
    }

    private static COSDictionary type3Font(PDDocument pdf) {
        COSDictionary fonts = fontsOf(pdf.getPage(0));
        for (COSName name : fonts.keySet()) {
            COSDictionary font = (COSDictionary) fonts.getDictionaryObject(name);
            if (font != null && COSName.TYPE3.equals(font.getCOSName(COSName.SUBTYPE))) return font;
        }
        return null;
    }

    private static COSDictionary innerFont(COSDictionary type3, String name) {
        assertNotNull(type3, "Type3 font must exist");
        COSDictionary resources = type3.getCOSDictionary(COSName.RESOURCES);
        assertNotNull(resources, "Type3 font must carry its own resources");
        COSDictionary fonts = (COSDictionary) resources.getDictionaryObject(COSName.FONT);
        assertNotNull(fonts, "Type3 resources must carry a font dictionary");
        return (COSDictionary) fonts.getDictionaryObject(COSName.getPDFName(name));
    }
}
