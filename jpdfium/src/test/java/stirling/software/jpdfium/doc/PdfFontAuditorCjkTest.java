package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;

class PdfFontAuditorCjkTest {

    private static final Path FIXTURES = Path.of("src/test/resources/pdfs/general");

    private static PdfFontAuditor.FontResource resource(String baseName, String encoding) {
        return new PdfFontAuditor.FontResource(baseName, "Type0", encoding, true, true, true,
                true, true, "", Set.of(0), "1 0");
    }

    // --- subset tags (pure) ---

    @Test
    void subsetTagParsing() {
        assertEquals("QWERTY", PdfFontAuditor.subsetTagOf("QWERTY+HiraginoSansW3"));
        assertEquals("HiraginoSansW3", PdfFontAuditor.strippedBaseNameOf("QWERTY+HiraginoSansW3"));
        assertEquals("ABCDEF", PdfFontAuditor.subsetTagOf("ABCDEF+A+B"));
        assertEquals("A+B", PdfFontAuditor.strippedBaseNameOf("ABCDEF+A+B"));

        assertEquals("", PdfFontAuditor.subsetTagOf("HiraginoSansW3"));
        assertEquals("", PdfFontAuditor.subsetTagOf("ABCDE+Name"));
        assertEquals("", PdfFontAuditor.subsetTagOf("ABCDEFG+Name"));
        assertEquals("", PdfFontAuditor.subsetTagOf("abcdef+Name"));
        assertEquals("", PdfFontAuditor.subsetTagOf("ABCDEF+"));
        assertEquals("", PdfFontAuditor.subsetTagOf("*Arial-68771-Identity-H"));
        assertEquals("", PdfFontAuditor.subsetTagOf(null));
        assertEquals("HiraginoSansW3", PdfFontAuditor.strippedBaseNameOf("HiraginoSansW3"));
    }

    @Test
    void fontInfoSubsetAccessors() {
        PdfFontAuditor.FontInfo subset = new PdfFontAuditor.FontInfo(
                "ZXCVBN+HeitiTCMedium", "Heiti TC", true, 400, 32, 0, 10, Set.of(0));
        assertTrue(subset.isSubset());
        assertEquals("ZXCVBN", subset.subsetTag());
        assertEquals("HeitiTCMedium", subset.strippedBaseName());
        // The pre-existing 8-component form leaves the CJK fields unknown, not zero-valued.
        assertTrue(Float.isNaN(subset.ascent()));
        assertTrue(Float.isNaN(subset.descent()));
        assertEquals("", subset.subtype());
        assertEquals("", subset.encoding());
        assertFalse(subset.cid());
        assertEquals("", subset.collectionLanguage());
        assertFalse(subset.isVerticalWriting());
    }

    // --- collection language / vertical derivation from predefined CMap names (pure) ---

    @Test
    void collectionLanguageFromEncoding() {
        assertEquals("Japan1", resource("F", "UniJIS-UTF16-V").collectionOrdering());
        assertEquals("ja", resource("F", "UniJIS-UTF16-V").collectionLanguage());
        assertEquals("ja", resource("F", "90ms-RKSJ-H").collectionLanguage());
        assertEquals("zh-CN", resource("F", "GB-EUC-V").collectionLanguage());
        assertEquals("GB1", resource("F", "UniGB-UCS2-H").collectionOrdering());
        assertEquals("zh-TW", resource("F", "UniCNS-UTF16-H").collectionLanguage());
        assertEquals("CNS1", resource("F", "B5pc-H").collectionOrdering());
        assertEquals("ko", resource("F", "UniKS-UTF16-H").collectionLanguage());
        assertEquals("Korea1", resource("F", "KSC-EUC-H").collectionOrdering());

        assertEquals("", resource("F", "Identity-H").collectionOrdering());
        assertEquals("", resource("F", "Identity-H").collectionLanguage());
        assertEquals("", resource("F", "WinAnsiEncoding").collectionLanguage());
        assertEquals("", resource("F", "").collectionLanguage());
    }

    @Test
    void verticalWritingFromEncoding() {
        assertTrue(resource("F", "UniJIS-UTF16-V").isVerticalWriting());
        assertTrue(resource("F", "90ms-RKSJ-V").isVerticalWriting());
        assertTrue(resource("F", "GB-EUC-V").isVerticalWriting());
        assertFalse(resource("F", "UniJIS-UTF16-H").isVerticalWriting());
        assertFalse(resource("F", "Identity-H").isVerticalWriting());
        assertFalse(resource("F", "").isVerticalWriting());
    }

    @Test
    void realCidOrderingBeatsEncodingInference() {
        PdfFontAuditor.FontResource ros = new PdfFontAuditor.FontResource(
                "ABCDEF+FakeJP", "Type0", "Identity-H", true, true, true, true, true, "",
                Set.of(0), "1 0", "CIDFontType2", "Adobe", "Japan1", 7, true);
        assertEquals("Japan1", ros.collectionOrdering());
        assertEquals("ja", ros.collectionLanguage());
        assertEquals("CIDFontType2", ros.descendantSubtype());
        assertEquals(7, ros.cidSupplement());
        assertTrue(ros.hasVerticalMetrics());
    }

    @Test
    void inventoryJsonDescendantFieldsParseWhenPresent() {
        String json = "[{\"object\":\"6 0\",\"baseFont\":\"QWERTY+HiraginoSansW3\","
                + "\"subtype\":\"Type0\",\"encoding\":\"UniJIS-UTF16-V\",\"descriptor\":true,"
                + "\"program\":true,\"cid\":true,\"toUnicode\":true,\"cidToGid\":\"\","
                + "\"pages\":\"0\",\"descendantSubtype\":\"CIDFontType0\",\"cidRegistry\":\"Adobe\","
                + "\"cidOrdering\":\"Japan1\",\"cidSupplement\":7,\"verticalMetrics\":true}]";
        List<PdfFontAuditor.FontResource> parsed = PdfFontAuditor.parseInventory(json);
        assertEquals(1, parsed.size());
        PdfFontAuditor.FontResource r = parsed.get(0);
        assertEquals("CIDFontType0", r.descendantSubtype());
        assertEquals("Adobe", r.cidRegistry());
        assertEquals("Japan1", r.cidOrdering());
        assertEquals(7, r.cidSupplement());
        assertTrue(r.hasVerticalMetrics());
        assertEquals("QWERTY", r.subsetTag());
    }

    @Test
    void inventoryJsonWithoutDescendantFieldsStaysUnknown() {
        String json = "[{\"object\":\"5 0\",\"baseFont\":\"FreeSans\",\"subtype\":\"Type0\","
                + "\"encoding\":\"Identity-H\",\"descriptor\":true,\"program\":false,\"cid\":true,"
                + "\"toUnicode\":true,\"cidToGid\":\"Identity\",\"pages\":\"0\"}]";
        PdfFontAuditor.FontResource r = PdfFontAuditor.parseInventory(json).get(0);
        assertEquals("", r.descendantSubtype());
        assertEquals("", r.cidOrdering());
        assertEquals(-1, r.cidSupplement());
        assertFalse(r.hasVerticalMetrics());
        assertEquals("", r.collectionLanguage());
    }

    // --- integration: synthetic embedded CJK fixtures vs PDFBox ---

    private PdfDocument openFixture(String name) throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit not in this native build");
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        return PdfDocument.open(Files.readAllBytes(FIXTURES.resolve(name)));
    }

    @Test
    void japaneseVerticalSubsetFontExposesTagMetricsAndLanguage() throws Exception {
        byte[] pdf = Files.readAllBytes(FIXTURES.resolve("fd683-jp-vertical-japan1.pdf"));
        try (PdfDocument doc = openFixture("fd683-jp-vertical-japan1.pdf")) {
            List<PdfFontAuditor.FontInfo> fonts = PdfFontAuditor.audit(doc).fonts();
            assertEquals(1, fonts.size());
            PdfFontAuditor.FontInfo fi = fonts.get(0);
            assertTrue(fi.embedded());
            assertEquals("QWERTY+HiraginoSansW3", fi.baseName());
            assertEquals("QWERTY", fi.subsetTag());
            assertEquals("HiraginoSansW3", fi.strippedBaseName());
            // Glyph-space ascent/descent, matching the descriptor (880 / -120).
            assertEquals(880f, fi.ascent(), 0.01f);
            assertEquals(-120f, fi.descent(), 0.01f);

            PdfFontAuditor.FontResource res = PdfFontAuditor.inventory(doc).get(0);
            assertEquals("Type0", res.subtype());
            assertEquals("UniJIS-UTF16-V", res.encoding());
            assertTrue(res.cid());
            assertTrue(res.isVerticalWriting());
            assertEquals("ja", res.collectionLanguage());

            PdfFontAuditor.FontInfo all = PdfFontAuditor.auditAll(doc).fonts().get(0);
            assertEquals("Type0", all.subtype());
            assertEquals("UniJIS-UTF16-V", all.encoding());
            assertTrue(all.cid());
            assertEquals("ja", all.collectionLanguage());
            assertTrue(all.isVerticalWriting());
            assertEquals(880f, all.ascent(), 0.01f);
        }
        // PDFBox agrees on the subset tag, verticality and descriptor metrics.
        try (PDDocument pb = Loader.loadPDF(pdf)) {
            var resources = pb.getDocumentCatalog().getPages().get(0).getResources();
            PDType0Font f0 = null;
            for (var name : resources.getFontNames()) {
                if (resources.getFont(name) instanceof PDType0Font t0) f0 = t0;
            }
            assertTrue(f0 != null, "PDFBox found no Type0 font");
            assertEquals("QWERTY+HiraginoSansW3", f0.getName());
            assertTrue(f0.isVertical());
            assertEquals(880f, f0.getFontDescriptor().getAscent(), 0.01f);
            assertEquals(-120f, f0.getFontDescriptor().getDescent(), 0.01f);
            assertEquals("Japan1", f0.getDescendantFont().getCIDSystemInfo().getOrdering());
        }
    }

    @Test
    void chineseGb1VerticalAndKoreanKorea1Fonts() throws Exception {
        try (PdfDocument doc = openFixture("fd683-zh-gb1-vertical.pdf")) {
            PdfFontAuditor.FontResource res = PdfFontAuditor.inventory(doc).get(0);
            assertEquals("GB-EUC-V", res.encoding());
            assertEquals("zh-CN", res.collectionLanguage());
            assertTrue(res.isVerticalWriting());
            assertEquals("ZXCVBN", res.subsetTag());
            PdfFontAuditor.FontInfo fi = PdfFontAuditor.audit(doc).fonts().get(0);
            assertEquals(860f, fi.ascent(), 0.01f);
            assertEquals(-140f, fi.descent(), 0.01f);
        }
        try (PdfDocument doc = openFixture("fd683-kr-korea1-horiz.pdf")) {
            PdfFontAuditor.FontResource res = PdfFontAuditor.inventory(doc).get(0);
            assertEquals("UniKS-UTF16-H", res.encoding());
            assertEquals("ko", res.collectionLanguage());
            assertFalse(res.isVerticalWriting());
            assertEquals(900f, PdfFontAuditor.audit(doc).fonts().get(0).ascent(), 0.01f);
        }
        try (PdfDocument doc = openFixture("fd683-jp-horiz-japan1-notag.pdf")) {
            PdfFontAuditor.FontInfo fi = PdfFontAuditor.audit(doc).fonts().get(0);
            assertFalse(fi.isSubset());
            assertEquals("HiraginoSansW3", fi.strippedBaseName());
            assertEquals("ja", PdfFontAuditor.inventory(doc).get(0).collectionLanguage());
        }
    }

    @Test
    void sameNameHorizontalAndVerticalType0FontsStaySeparateInAuditAll() throws Exception {
        try (PdfDocument doc = openFixture("cjk-dual-writing-mode.pdf")) {
            List<PdfFontAuditor.FontResource> inv = PdfFontAuditor.inventory(doc);
            assertTrue(inv.stream().anyMatch(r -> r.encoding().equals("90ms-RKSJ-H")
                    && !r.isVerticalWriting()));
            assertTrue(inv.stream().anyMatch(r -> r.encoding().equals("90ms-RKSJ-V")
                    && r.isVerticalWriting() && r.collectionLanguage().equals("ja")));

            List<PdfFontAuditor.FontInfo> all = PdfFontAuditor.auditAll(doc).fonts();
            List<PdfFontAuditor.FontInfo> gothic = all.stream()
                    .filter(f -> f.baseName().equals("MS-Gothic")).toList();
            assertEquals(2, gothic.size(),
                    "horizontal and vertical MS-Gothic must not collapse: " + all);
            assertTrue(gothic.stream().anyMatch(f -> f.encoding().equals("90ms-RKSJ-V")
                    && f.isVerticalWriting() && f.cid() && f.subtype().equals("Type0")));
            assertTrue(gothic.stream().anyMatch(f -> f.encoding().equals("90ms-RKSJ-H")
                    && !f.isVerticalWriting()));
        }
    }

    @Test
    void identityHeightFontHasUnknownCollectionLanguage() throws Exception {
        try (PdfDocument doc = openFixture("p6-cid-identity-h-no-program.pdf")) {
            PdfFontAuditor.FontResource res = PdfFontAuditor.inventory(doc).get(0);
            assertEquals("Identity-H", res.encoding());
            assertTrue(res.cid());
            assertFalse(res.embedded());
            // Identity CMaps name no collection; the ordering lives only on the descendant,
            // which this native inventory does not report yet.
            assertEquals("", res.collectionLanguage());
            assertEquals("", res.cidOrdering());
        }
    }
}
