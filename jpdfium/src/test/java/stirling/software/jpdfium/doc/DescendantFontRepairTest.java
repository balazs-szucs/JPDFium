package stirling.software.jpdfium.doc;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Discrimination trio for {@link DescendantFontRepair} (rp09): a synthetic
 * Type0/CIDFont PDF whose descendant object is deleted.
 *
 * <ol>
 * <li>control - intact descendant: text extracts.</li>
 * <li>damaged - descendant object replaced by {@code null} (and a second
 * variant where the object is absent altogether): text extraction fails.</li>
 * <li>repaired - {@link DescendantFontRepair#repair(byte[])} appends a
 * CIDFontType2 stand-in: the same text extracts again via the surviving
 * {@code /ToUnicode} CMap.</li>
 * </ol>
 *
 * <p>Extraction uses PDFBox, an independent parser, so the trio does not
 * depend on the native bridge. The hand-built PDF keeps its xref correct in
 * both variants - the only damage is the descendant body - so any recovery
 * is attributable to the stand-in, not to xref rebuilding.
 */
class DescendantFontRepairTest {

    private static final String MARKER = "RP09DESCENDANT";
    private static final int TYPE0 = 4;
    private static final int DESCENDANT = 5;
    private static final int TO_UNICODE = 6;
    private static final int CONTENT = 7;
    private static final int FONT_DESCRIPTOR = 8;

    @Test
    void controlIntactDescendantExtractsText() throws Exception {
        byte[] valid = buildPdf(true);
        assertEquals(0, DescendantFontRepair.countMissingDescendants(valid));
        Optional<String> text = extract(valid);
        assertTrue(text.isPresent(), "control PDF must extract");
        assertTrue(text.get().contains(MARKER),
                "control text must contain marker, got: " + text.get());
    }

    @Test
    void deletedDescendantFailsExtraction() {
        byte[] damagedNull = buildPdf(false);
        assertEquals(1, DescendantFontRepair.countMissingDescendants(damagedNull));
        assertExtractionFails(damagedNull, "null descendant");

        byte[] damagedAbsent = buildPdfAbsent();
        assertEquals(1, DescendantFontRepair.countMissingDescendants(damagedAbsent));
        assertExtractionFails(damagedAbsent, "absent descendant");
    }

    @Test
    void standInRepairRecoversText() throws Exception {
        for (byte[] damaged : new byte[][] {buildPdf(false), buildPdfAbsent()}) {
            DescendantFontRepair.Outcome outcome = DescendantFontRepair.repair(damaged);
            assertTrue(outcome.changed(), "repair must report a change: " + outcome.details());
            assertEquals(1, outcome.repairedFonts());
            assertTrue(outcome.pdf().length > damaged.length,
                    "repair must append an incremental update");
            // Original bytes are an untouched prefix of the repair.
            assertArrayEquals(damaged,
                    java.util.Arrays.copyOf(outcome.pdf(), damaged.length));

            String repairedText = new String(outcome.pdf(), StandardCharsets.ISO_8859_1);
            assertTrue(repairedText.contains("/Subtype /CIDFontType2"),
                    "stand-in must be a CIDFontType2 descendant");
            assertTrue(repairedText.contains("/DW 1000"),
                    "stand-in must carry the default width DW 1000");

            Optional<String> text = extract(outcome.pdf());
            assertTrue(text.isPresent(),
                    "repaired PDF must extract: " + outcome.details());
            assertTrue(text.get().contains(MARKER),
                    "repaired text must recover the marker, got: " + text.get());

            // Repair is idempotent: the stand-in is a valid descendant now.
            assertEquals(0, DescendantFontRepair.countMissingDescendants(outcome.pdf()));
            DescendantFontRepair.Outcome second = DescendantFontRepair.repair(outcome.pdf());
            assertEquals(0, second.repairedFonts());
            assertArrayEquals(outcome.pdf(), second.pdf());
        }
    }

    @Test
    void intactPdfIsByteIdenticalNoOp() {
        byte[] valid = buildPdf(true);
        DescendantFontRepair.Outcome outcome = DescendantFontRepair.repair(valid);
        assertEquals(0, outcome.repairedFonts());
        assertArrayEquals(valid, outcome.pdf());
    }

    @Test
    void nullAndGarbageInputsAreNoOp() {
        assertEquals(0, DescendantFontRepair.repair(null).repairedFonts());
        assertEquals(0, DescendantFontRepair.repair(new byte[0]).repairedFonts());
        byte[] garbage = "not a pdf".getBytes(StandardCharsets.ISO_8859_1);
        DescendantFontRepair.Outcome outcome = DescendantFontRepair.repair(garbage);
        assertEquals(0, outcome.repairedFonts());
        assertArrayEquals(garbage, outcome.pdf());
    }

    @Test
    void pdfRepairBuilderExposesOptInFlag() {
        var repair = PdfRepair.builder()
                .input(buildPdf(true))
                .repairMissingDescendantFonts(true)
                .build();
        assertNotNull(repair);
    }

    /** Extraction failure = exception, or text that lost the marker. */
    private static void assertExtractionFails(byte[] pdf, String label) {
        Optional<String> text = extract(pdf);
        assertTrue(text.isEmpty() || !text.get().contains(MARKER),
                label + ": extraction must fail to recover the marker, got: " + text);
    }

    private static Optional<String> extract(byte[] pdf) {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return Optional.of(new PDFTextStripper().getText(doc));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    /** Type0 PDF with descendant intact ({@code true}) or nulled ({@code false}). */
    private static byte[] buildPdf(boolean descendantIntact) {
        Map<Integer, String> objects = baseObjects();
        objects.put(DESCENDANT, descendantIntact ? descendantBody() : "null");
        return assemble(objects);
    }

    /** Type0 PDF with no descendant object at all (free xref entry, dangling ref). */
    private static byte[] buildPdfAbsent() {
        Map<Integer, String> objects = baseObjects();
        objects.remove(DESCENDANT);
        return assemble(objects);
    }

    private static Map<Integer, String> baseObjects() {
        Map<Integer, String> objects = new LinkedHashMap<>();
        objects.put(1, "<< /Type /Catalog /Pages 2 0 R >>");
        objects.put(2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objects.put(3, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]"
                + " /Resources << /Font << /F1 " + TYPE0 + " 0 R >> >>"
                + " /Contents " + CONTENT + " 0 R >>");
        objects.put(TYPE0, "<< /Type /Font /Subtype /Type0 /BaseFont /RP09Test"
                + " /Encoding /Identity-H /DescendantFonts [" + DESCENDANT + " 0 R]"
                + " /ToUnicode " + TO_UNICODE + " 0 R >>");
        objects.put(FONT_DESCRIPTOR, "<< /Type /FontDescriptor /FontName /RP09Test"
                + " /Flags 4 /FontBBox [-100 -300 900 1100] /ItalicAngle 0"
                + " /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 >>");
        objects.put(TO_UNICODE, toUnicodeStream());
        objects.put(CONTENT, contentStream());
        return objects;
    }

    private static String descendantBody() {
        return "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /RP09Test"
                + " /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >>"
                + " /FontDescriptor " + FONT_DESCRIPTOR + " 0 R /DW 1000 >>";
    }

    private static String toUnicodeStream() {
        StringBuilder cmap = new StringBuilder();
        cmap.append("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n");
        cmap.append("/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n");
        cmap.append("/CMapName /Adobe-Identity-UCS def /CMapType 2 def\n");
        cmap.append("1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n");
        cmap.append(MARKER.length()).append(" beginbfchar\n");
        for (int i = 0; i < MARKER.length(); i++) {
            cmap.append(String.format("<%04X> <%04X>%n", i + 1, (int) MARKER.charAt(i)));
        }
        cmap.append("endbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend end");
        return stream(cmap.toString());
    }

    private static String contentStream() {
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i < MARKER.length(); i++) {
            hex.append(String.format("%04X", i + 1));
        }
        return stream("BT /F1 24 Tf 100 700 Td <" + hex + "> Tj ET");
    }

    private static String stream(String data) {
        return "<< /Length " + data.length() + " >>\nstream\n" + data + "\nendstream";
    }

    /** Assemble objects 1..max with a correct classic xref table. */
    private static byte[] assemble(Map<Integer, String> objects) {
        int max = objects.keySet().stream().mapToInt(Integer::intValue).max().orElse(0);
        // Absent-descendant variant still spans up to the FontDescriptor number.
        max = Math.max(max, FONT_DESCRIPTOR);
        StringBuilder out = new StringBuilder("%PDF-1.4\n");
        Map<Integer, Integer> offsets = new LinkedHashMap<>();
        for (int n = 1; n <= max; n++) {
            String body = objects.get(n);
            if (body == null) {
                continue;
            }
            offsets.put(n, out.length());
            out.append(n).append(" 0 obj\n").append(body).append("\nendobj\n");
        }
        int xrefPos = out.length();
        out.append("xref\n0 ").append(max + 1).append('\n');
        out.append("0000000000 65535 f \n");
        for (int n = 1; n <= max; n++) {
            Integer off = offsets.get(n);
            out.append(off == null
                    ? "0000000000 65535 f \n"
                    : String.format("%010d 00000 n %n", off));
        }
        out.append("trailer\n<< /Size ").append(max + 1).append(" /Root 1 0 R >>\n");
        out.append("startxref\n").append(xrefPos).append("\n%%EOF");
        return out.toString().getBytes(StandardCharsets.ISO_8859_1);
    }
}
