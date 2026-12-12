package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.PdfDocument;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfFontAuditorTruthTest {

    private static byte[] fixture(String name) throws Exception {
        Path p = Path.of("src/test/resources/pdfs/general").resolve(name);
        if (!Files.exists(p)) {
            try (var in = PdfFontAuditorTruthTest.class.getResourceAsStream("/pdfs/general/" + name)) {
                return in.readAllBytes();
            }
        }
        return Files.readAllBytes(p);
    }

    @Test
    void auditAllKeepsSubsetPrefixAndPageFlagsForEmbeddedSubsets() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] input = fixture("irs_1099m.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            var pageAudit = PdfFontAuditor.audit(doc);
            var pageRow = pageAudit.fonts().stream()
                    .filter(f -> f.baseName().equals("Arial-BoldMT")).findFirst().orElseThrow();
            assertTrue(pageRow.fontDataSize() > 0, "page audit must find the embedded program");

            var all = PdfFontAuditor.auditAll(doc);
            var row = all.fonts().stream()
                    .filter(f -> f.baseName().equals("PFYAOO+Arial-BoldMT")).findFirst().orElseThrow(
                            () -> new AssertionError("subset-prefixed row missing: " + all.fonts()));
            assertTrue(row.embedded());
            assertEquals(pageRow.flags(), row.flags(), "flags must survive the page/inventory join");
            assertEquals(pageRow.fontDataSize(), row.fontDataSize(), "size must survive the join");
            assertEquals(pageRow.weight(), row.weight());
        }
    }

    @Test
    void listFontsReportsExactNamesWithSubtypes() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] input = fixture("irs_1099m.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            var listed = PdfFontAuditor.listFonts(doc);
            var row = listed.stream()
                    .filter(f -> f.name().equals("PFYAOO+Arial-BoldMT")).findFirst().orElseThrow();
            assertTrue(row.embedded());
            assertFalse(row.type().isEmpty(), "subtype must be populated");
            assertEquals(PdfFontAuditor.auditAll(doc).totalFontCount(), listed.size());
        }
    }

    @Test
    void unnamedType3SurvivesAuditAll() throws Exception {
        byte[] input = fixture("type3-structure-of-matter.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            var all = PdfFontAuditor.auditAll(doc);
            assertEquals(2, all.totalFontCount(), "Times-Roman plus the unnamed Type 3: " + all.fonts());
            assertTrue(all.fonts().stream().anyMatch(f -> f.embedded() && f.baseName().isEmpty()),
                    "embedded page-only Type 3 must be appended: " + all.fonts());
            assertTrue(all.nonEmbeddedFonts().stream()
                    .anyMatch(f -> f.baseName().equals("Times-Roman")));
        }
    }

    @Test
    void pdfiumFallbackFontStaysOutOfAuditAll() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] input = fixture("basic_ResourceDictInheritanceDemo.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            var names = PdfFontAuditor.auditAll(doc).nonEmbeddedFonts().stream()
                    .map(PdfFontAuditor.FontInfo::baseName).toList();
            assertEquals(List.of("Times-Roman"), names,
                    "PDFium's synthetic Helvetica fallback is not a document resource");
        }
    }

    @Test
    void sameNameDictionariesWithDifferentEmbeddingStaySeparate() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] program = PdfFontEmbedder.bundledProgram("LiberationSans-Regular.ttf.xz");
        byte[] input = sameNamePdf(program);
        try (PdfDocument doc = PdfDocument.open(input)) {
            var resources = PdfFontAuditor.inventory(doc);
            assertEquals(2, resources.stream().filter(r -> r.baseName().equals("Helvetica")).count(),
                    "inventory: " + resources);
            var all = PdfFontAuditor.auditAll(doc);
            var helveticas = all.fonts().stream().filter(f -> f.baseName().equals("Helvetica")).toList();
            assertEquals(2, helveticas.size(), "auditAll must not merge unlike dictionaries: " + all.fonts());
            assertEquals(1, helveticas.stream().filter(PdfFontAuditor.FontInfo::embedded).count());
            var plain = helveticas.stream().filter(f -> !f.embedded()).findFirst().orElseThrow();
            assertEquals(0, plain.fontDataSize(), "non-embedded size contract");
            var embedded = helveticas.stream().filter(PdfFontAuditor.FontInfo::embedded).findFirst().orElseThrow();
            assertTrue(embedded.fontDataSize() > 0, "embedded program size must be reported");
        }
    }

    @Test
    void nonEmbeddedPageFontReportsZeroSizeAndUnknownWeight() throws Exception {
        byte[] input = sameNamePdf(new byte[0]);
        try (PdfDocument doc = PdfDocument.open(input)) {
            var helvetica = PdfFontAuditor.audit(doc).fonts().stream()
                    .filter(f -> f.baseName().equals("Helvetica") && !f.embedded()).findFirst().orElseThrow();
            assertEquals(0, helvetica.fontDataSize(),
                    "PDFium substitute program size must not leak into FontInfo");
            assertEquals(-1, helvetica.weight(), "PDFium weight 0 means unknown");
        }
    }

    @Test
    void resourceOnlyFontHasUnknownFlagsNotZero() throws Exception {
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory not in this native build");
        byte[] input = std14Pdf();
        try (PdfDocument doc = PdfDocument.open(input)) {
            var all = PdfFontAuditor.auditAll(doc);
            var courier = all.fonts().stream().filter(f -> f.baseName().equals("Courier")).findFirst()
                    .orElseThrow(() -> new AssertionError("resource-only Courier missing: " + all.fonts()));
            assertFalse(courier.embedded());
            assertEquals(-1, courier.flags(), "no page data: flags unknown, not 0 (no descriptor flags)");
            assertEquals(-1, courier.weight());
            assertEquals(0, courier.fontDataSize());
        }
    }


    private static byte[] sameNamePdf(byte[] program) {
        String widths = "600 ".repeat(95).trim();
        String ops1 = "/F1 24 Tf 72 720 Td (Page one plain) Tj";
        String ops2 = "/F1 24 Tf 72 720 Td (Page two embedded) Tj";
        java.util.List<byte[]> objs = new java.util.ArrayList<>();
        objs.add(ascii("<< /Type /Catalog /Pages 2 0 R >>"));
        objs.add(ascii("<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>"));
        objs.add(ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 5 0 R "
                + "/Resources << /Font << /F1 7 0 R >> >> >>"));
        objs.add(ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 6 0 R "
                + "/Resources << /Font << /F1 8 0 R >> >> >>"));
        objs.add(stream(ascii("BT " + ops1), null));
        objs.add(stream(ascii("BT " + ops2), null));
        objs.add(ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"));
        objs.add(ascii("<< /Type /Font /Subtype /TrueType /BaseFont /Helvetica /Encoding /WinAnsiEncoding "
                + "/FirstChar 32 /LastChar 126 /Widths [" + widths + "] /FontDescriptor 9 0 R >>"));
        objs.add(ascii("<< /Type /FontDescriptor /FontName /Helvetica /Flags 32 /FontBBox [0 -200 1000 900] "
                + "/Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 /FontFile2 10 0 R >>"));
        objs.add(stream(program, null));
        return assemble(objs);
    }

    private static byte[] std14Pdf() {
        String ops = "/F1 24 Tf 72 720 Td (Hello Helvetica) Tj";
        java.util.List<byte[]> objs = new java.util.ArrayList<>();
        objs.add(ascii("<< /Type /Catalog /Pages 2 0 R >>"));
        objs.add(ascii("<< /Type /Pages /Kids [3 0 R] /Count 1 >>"));
        objs.add(ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
                + "/Resources << /Font << /F1 5 0 R /F2 6 0 R >> >> >>"));
        objs.add(stream(ascii("BT " + ops), null));
        objs.add(ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"));
        objs.add(ascii("<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding /WinAnsiEncoding >>"));
        return assemble(objs);
    }

    private static byte[] ascii(String s) {
        return s.getBytes(StandardCharsets.US_ASCII);
    }

    private static byte[] stream(byte[] data, Object unused) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ascii("<< /Length " + data.length + " >>\nstream\n"));
        out.writeBytes(data);
        out.writeBytes(ascii("\nendstream"));
        return out.toByteArray();
    }

    private static byte[] assemble(List<byte[]> objs) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ascii("%PDF-1.4\n"));
        long[] offsets = new long[objs.size()];
        for (int i = 0; i < objs.size(); i++) {
            offsets[i] = out.size();
            out.writeBytes(ascii((i + 1) + " 0 obj\n"));
            out.writeBytes(objs.get(i));
            out.writeBytes(ascii("\nendobj\n"));
        }
        long xref = out.size();
        StringBuilder tail = new StringBuilder();
        tail.append("xref\n0 ").append(objs.size() + 1).append("\n0000000000 65535 f \n");
        for (long o : offsets) tail.append(String.format("%010d 00000 n \n", o));
        tail.append("trailer\n<< /Size ").append(objs.size() + 1).append(" /Root 1 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        out.writeBytes(ascii(tail.toString()));
        return out.toByteArray();
    }
}
