package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.QpdfLib;

class PdfFontInventoryTest {

    private static final Path FIXTURES = Path.of("src/test/resources/pdfs/general");

    private static List<PdfFontAuditor.FontResource> inventory(String fixture) throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        try (PdfDocument doc = PdfDocument.open(Files.readAllBytes(FIXTURES.resolve(fixture)))) {
            return PdfFontAuditor.inventory(doc);
        }
    }

    private static Map<String, PdfFontAuditor.FontResource> byName(
            List<PdfFontAuditor.FontResource> resources) {
        return resources.stream()
                .collect(Collectors.toMap(
                        PdfFontAuditor.FontResource::baseName,
                        Function.identity(),
                        (a, b) -> a));
    }

    @Test
    void type3WithDirectFontResourcesDoesNotCrashInventory() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] input = Files.readAllBytes(FIXTURES.resolve("p1-type3-direct-fonts.pdf"));
        for (int i = 0; i < 50; i++) {
            String json = QpdfLib.inspectFonts(input);
            assertTrue(json != null && json.startsWith("["), "inventory failed on run " + i);
            assertTrue(json.contains("Inner0"), "direct Type 3 resource font missing: " + json);
        }
    }

    @Test
    void fontDictionaryWithoutTypeKeyIsInventoried() throws Exception {
        Map<String, PdfFontAuditor.FontResource> fonts =
                byName(inventory("p2-font-without-type.pdf"));
        assertTrue(fonts.containsKey("Helvetica"), "font without /Type missing: " + fonts.keySet());
        assertFalse(fonts.get("Helvetica").embedded());
    }

    @Test
    void inlinePageAndAcroFormFontDictionariesAreInventoried() throws Exception {
        Map<String, PdfFontAuditor.FontResource> fonts = byName(inventory("inline-font-resources.pdf"));

        assertTrue(fonts.containsKey("Times-Roman"), "inline page font missing: " + fonts.keySet());
        assertEquals(Set.of(0), fonts.get("Times-Roman").pages());
        assertEquals("", fonts.get("Times-Roman").object());

        assertTrue(fonts.containsKey("Helvetica"), "inline AcroForm font missing: " + fonts.keySet());
        assertTrue(fonts.get("Helvetica").resourceOnly());
        assertEquals("", fonts.get("Helvetica").object());
    }

    @Test
    void checkboxAppearanceStateDictionaryIsInventoried() throws Exception {
        Map<String, PdfFontAuditor.FontResource> fonts = byName(inventory("checkbox-zadb-appearance.pdf"));

        assertTrue(fonts.containsKey("ZapfDingbats"), "state appearance font missing: " + fonts.keySet());
        assertEquals(Set.of(0), fonts.get("ZapfDingbats").pages());
    }

    @Test
    void nestedType3ResourcesAreInventoriedInReverseObjectOrder() throws Exception {
        Map<String, PdfFontAuditor.FontResource> fonts =
                byName(inventory("nested-type3-reverse-order.pdf"));

        assertTrue(fonts.containsKey("Helvetica"), "nested Type 3 font missing: " + fonts.keySet());
    }

    @Test
    void pageRangesSerializeCompactly() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] input = Files.readAllBytes(FIXTURES.resolve("three-pages-shared-font.pdf"));

        assertEquals(Set.of(0, 1, 2), byName(PdfFontAuditor.inventoryBytes(input)).get("Helvetica").pages());
        String json = QpdfLib.inspectFonts(input);
        assertTrue(json.contains("\"pages\":\"0-2\""), json);
    }

    @Test
    void nonAsciiBaseFontIsValidUtf8() throws Exception {
        Map<String, PdfFontAuditor.FontResource> fonts = byName(inventory("pdfjs_SimFang-variant.pdf"));

        assertTrue(fonts.containsKey("ºÚÌå"), "mojibake name missing: " + fonts.keySet());
        assertFalse(fonts.keySet().stream().anyMatch(name -> name.indexOf('\uFFFD') >= 0));
    }

    @Test
    void validUtf8FontNameBytesStayReversible() throws Exception {
        Map<String, PdfFontAuditor.FontResource> fonts = byName(inventory("utf8-name-font.pdf"));

        // The PDF name bytes are C3 A9, which are also valid UTF-8. The inventory
        // must expose them as Latin-1 so the original bytes remain recoverable.
        assertTrue(fonts.containsKey("Caf\u00c3\u00a9"), "name bytes were not preserved: "
                + fonts.keySet());
    }

    @Test
    void inventoryUsesCurrentDocumentAfterInMemoryEdit() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] emptyDocBytes;
        try (PdfDocument empty = PdfDocument.createEmpty()) {
            emptyDocBytes = empty.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(emptyDocBytes)) {
            assertEquals(0, PdfFontAuditor.inventory(doc).size(), "initial document has no fonts");
            MemorySegment rawPage = PdfPageEditor.newPage(doc.rawHandle(), 0, 612, 792);
            try {
                MemorySegment text = PdfPageEditor.createTextObject(doc.rawHandle(), "Helvetica", 12);
                assertTrue(PdfPageEditor.setText(text, "inventory current state"));
                PdfPageEditor.insertObject(rawPage, text);
                assertTrue(PdfPageEditor.generateContent(rawPage));
            } finally {
                try {
                    PageEditBindings.FPDF_ClosePage.invokeExact(rawPage);
                } catch (Throwable t) {
                    throw new AssertionError("FPDF_ClosePage failed", t);
                }
            }

            Map<String, PdfFontAuditor.FontResource> fonts =
                    byName(PdfFontAuditor.inventory(doc));
            assertTrue(
                    fonts.containsKey("Helvetica"),
                    "inventory still reads the open-time bytes: " + fonts.keySet());
        }
    }

    // --- Synth multi-descendant / duplicate-BaseFont Type 0 documents ---

    private static byte[] stream(String data) {
        byte[] body = data.getBytes(StandardCharsets.ISO_8859_1);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(("<< /Length " + body.length + " >>\nstream\n").getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(body);
        out.writeBytes("\nendstream".getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static byte[] assemble(Map<Integer, byte[]> objects) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("%PDF-1.5\n".getBytes(StandardCharsets.ISO_8859_1));
        Map<Integer, Integer> offsets = new TreeMap<>();
        for (Map.Entry<Integer, byte[]> e : new TreeMap<>(objects).entrySet()) {
            offsets.put(e.getKey(), out.size());
            out.writeBytes((e.getKey() + " 0 obj\n").getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes(e.getValue());
            out.writeBytes("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }
        int xref = out.size();
        int count = offsets.keySet().stream().mapToInt(Integer::intValue).max().orElse(0) + 1;
        StringBuilder tail = new StringBuilder();
        tail.append("xref\n0 ").append(count).append('\n').append("0000000000 65535 f \n");
        for (int i = 1; i < count; i++) {
            tail.append(String.format("%010d 00000 n \n", offsets.get(i)));
        }
        tail.append("trailer\n<< /Size ").append(count)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.writeBytes(tail.toString().getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    private static String cidFont(String base, int descriptor, String gidMap) {
        return "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /" + base
                + " /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >>"
                + " /FontDescriptor " + descriptor + " 0 R /DW 1000 " + gidMap + " >>";
    }

    private static String descriptor(String name, Integer fontFile) {
        return "<< /Type /FontDescriptor /FontName /" + name + " /Flags 4"
                + " /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80"
                + (fontFile == null ? "" : " /FontFile2 " + fontFile + " 0 R") + " >>";
    }

    private static String type0(String base, String descendants, int toUnicode) {
        return "<< /Type /Font /Subtype /Type0 /BaseFont /" + base
                + " /Encoding /Identity-H /DescendantFonts [" + descendants + "]"
                + " /ToUnicode " + toUnicode + " 0 R >>";
    }

    private static final String TO_UNICODE =
            "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
            + "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
            + "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
            + "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n"
            + "2 beginbfchar\n<0001> <0041>\n<0002> <0042>\nendbfchar\n"
            + "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n";

    /** Two Type 0 fonts, each with two CIDFont descendants in reverse object order. */
    private static byte[] multiDescendantPdf() throws Exception {
        Map<Integer, byte[]> o = new TreeMap<>();
        o.put(1, "<< /Type /Catalog /Pages 2 0 R >>".getBytes(StandardCharsets.ISO_8859_1));
        o.put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".getBytes(StandardCharsets.ISO_8859_1));
        o.put(3, ("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]"
                + " /Resources << /Font << /F1 6 0 R /F2 12 0 R >> >> /Contents 4 0 R >>")
                .getBytes(StandardCharsets.ISO_8859_1));
        o.put(4, stream("BT /F2 24 Tf 72 720 Td <0002> Tj ET\nBT /F1 24 Tf 72 680 Td <0001> Tj ET\n"));
        o.put(5, stream("FD600GID"));
        // Alpha: descendant[0] is obj 9 (stream CIDToGIDMap, no program);
        // descendant[1] is obj 7 (Identity, embedded). First-descendant rollup wins.
        o.put(6, type0("FD600Alpha", "9 0 R 7 0 R", 8).getBytes(StandardCharsets.ISO_8859_1));
        o.put(7, cidFont("FD600Alpha", 10, "/CIDToGIDMap /Identity").getBytes(StandardCharsets.ISO_8859_1));
        o.put(8, stream(TO_UNICODE));
        o.put(9, cidFont("FD600Alpha", 11, "/CIDToGIDMap 5 0 R").getBytes(StandardCharsets.ISO_8859_1));
        o.put(10, descriptor("FD600Alpha", 13).getBytes(StandardCharsets.ISO_8859_1));
        o.put(11, descriptor("FD600Alpha", null).getBytes(StandardCharsets.ISO_8859_1));
        o.put(12, type0("FD600Beta", "14 0 R 15 0 R", 8).getBytes(StandardCharsets.ISO_8859_1));
        o.put(13, stream("FD600FONT"));
        // Beta: descendant[0] is obj 14 (Identity, embedded); descendant[1] is obj 15 (stream, none).
        o.put(14, cidFont("FD600Beta", 18, "/CIDToGIDMap /Identity").getBytes(StandardCharsets.ISO_8859_1));
        o.put(15, cidFont("FD600Beta", 19, "/CIDToGIDMap 16 0 R").getBytes(StandardCharsets.ISO_8859_1));
        o.put(16, stream("FD600GID"));
        o.put(17, stream("FD600FONT"));
        o.put(18, descriptor("FD600Beta", 17).getBytes(StandardCharsets.ISO_8859_1));
        o.put(19, descriptor("FD600Beta", null).getBytes(StandardCharsets.ISO_8859_1));
        return assemble(o);
    }

    /** Two distinct Type 0 objects sharing /BaseFont; only the first descendant is embedded. */
    private static byte[] duplicateBaseFontPdf() throws Exception {
        Map<Integer, byte[]> o = new TreeMap<>();
        o.put(1, "<< /Type /Catalog /Pages 2 0 R >>".getBytes(StandardCharsets.ISO_8859_1));
        o.put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>".getBytes(StandardCharsets.ISO_8859_1));
        o.put(3, ("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]"
                + " /Resources << /Font << /F1 6 0 R /F2 9 0 R >> >> /Contents 4 0 R >>")
                .getBytes(StandardCharsets.ISO_8859_1));
        o.put(4, stream("BT /F1 24 Tf 72 720 Td <0001> Tj ET\nBT /F2 24 Tf 72 680 Td <0002> Tj ET\n"));
        o.put(5, stream(TO_UNICODE));
        o.put(6, type0("FD600Same", "7 0 R", 5).getBytes(StandardCharsets.ISO_8859_1));
        o.put(7, cidFont("FD600Same", 8, "/CIDToGIDMap /Identity").getBytes(StandardCharsets.ISO_8859_1));
        o.put(8, descriptor("FD600Same", 11).getBytes(StandardCharsets.ISO_8859_1));
        o.put(9, type0("FD600Same", "10 0 R", 5).getBytes(StandardCharsets.ISO_8859_1));
        o.put(10, cidFont("FD600Same", 12, "/CIDToGIDMap /Identity").getBytes(StandardCharsets.ISO_8859_1));
        o.put(11, stream("FD600FONT"));
        o.put(12, descriptor("FD600Same", null).getBytes(StandardCharsets.ISO_8859_1));
        return assemble(o);
    }

    @Test
    void multiDescendantType0RollsUpFirstDescendantInInventoryOrder() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        try (PdfDocument doc = PdfDocument.open(multiDescendantPdf())) {
            List<PdfFontAuditor.FontResource> resources = PdfFontAuditor.inventory(doc);
            assertEquals(2, resources.size(), "one row per Type 0: " + resources);
            assertEquals("FD600Alpha", resources.get(0).baseName());
            assertEquals("6 0", resources.get(0).object());
            assertFalse(resources.get(0).embedded(), "Alpha descendant[0] carries no program");
            assertTrue(resources.get(0).cid());
            assertEquals("stream", resources.get(0).cidToGidMap());
            assertEquals("FD600Beta", resources.get(1).baseName());
            assertEquals("12 0", resources.get(1).object());
            assertTrue(resources.get(1).embedded(), "Beta descendant[0] carries the program");
            assertEquals("Identity", resources.get(1).cidToGidMap());
        }
    }

    @Test
    void auditAllKeepsDistinctType0ObjectsSharingBaseFontSeparate() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        try (PdfDocument doc = PdfDocument.open(duplicateBaseFontPdf())) {
            List<PdfFontAuditor.FontResource> resources = PdfFontAuditor.inventory(doc);
            assertEquals(2, resources.size());
            assertTrue(resources.get(0).embedded());
            assertFalse(resources.get(1).embedded());

            PdfFontAuditor.AuditReport report = PdfFontAuditor.auditAll(doc);
            assertEquals(2, report.totalFontCount(), "fonts: " + report.fonts());
            assertEquals(2, report.fonts().size());
            assertTrue(report.fonts().stream().allMatch(f -> f.baseName().equals("FD600Same")));
            assertTrue(report.fonts().get(0).embedded(), "obj 6 descendant is embedded");
            assertFalse(report.fonts().get(1).embedded(), "obj 9 descendant has no program");
            assertEquals(1, report.embeddedCount());
            assertEquals(1, report.nonEmbeddedCount());
            assertEquals(1, report.nonEmbeddedFonts().size());
        }
    }
}
