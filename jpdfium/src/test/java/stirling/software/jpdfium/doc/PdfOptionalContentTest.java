package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for {@link PdfOptionalContent}; no native library is loaded. */
class PdfOptionalContentTest {

    private static final String FIXTURE_DIR = "/synth/ocg-catalog-reader/";

    @Test
    void readsFixtureBytesAndPathAgainstGoldenReport() throws Exception {
        URL url = PdfOptionalContentTest.class.getResource(FIXTURE_DIR + "input.pdf");
        assertNotNull(url, "fixture input.pdf must exist");
        Path path = Path.of(url.toURI());
        byte[] bytes = Files.readAllBytes(path);
        String expected = readResource(FIXTURE_DIR + "expected.txt");

        PdfOptionalContent.OcProperties fromBytes = PdfOptionalContent.read(bytes);
        PdfOptionalContent.OcProperties fromPath = PdfOptionalContent.read(path);

        assertEquals(fromBytes, fromPath);
        assertEquals(expected, render(fromBytes));
        assertEquals(PdfOptionalContent.Status.OK, fromBytes.status());
        assertEquals(PdfOptionalContent.BaseState.OFF, fromBytes.baseState());
        assertEquals("AllPages", fromBytes.listMode().orElseThrow());
        assertTrue(fromBytes.note().isEmpty());

        List<PdfOptionalContent.Ocg> groups = fromBytes.groups();
        assertEquals(4, groups.size());
        assertEquals("Background", groups.get(0).name());
        assertTrue(groups.get(0).defaultVisible());
        assertFalse(groups.get(0).locked());
        assertEquals(List.of("View"), groups.get(0).intents());
        PdfOptionalContent.OcgUsage usage = groups.get(0).usage();
        assertEquals("Acme Layout Tool", usage.creator().orElseThrow());
        assertEquals("en-US", usage.language().orElseThrow());
        assertEquals("OFF", usage.exportState().orElseThrow());
        assertEquals("OFF", usage.printState().orElseThrow());
        assertEquals("ON", usage.viewState().orElseThrow());
        assertEquals(50.0, usage.zoomMin().orElseThrow());
        assertEquals(400.0, usage.zoomMax().orElseThrow());

        assertEquals("Layer \u2014 \u65e5\u672c\u8a9e", groups.get(1).name());
        assertFalse(groups.get(1).defaultVisible());
        assertFalse(groups.get(1).locked());
        assertEquals(List.of("View"), groups.get(1).intents());

        assertEquals("Foreground (Layer)", groups.get(2).name());
        assertEquals(List.of("View", "Design"), groups.get(2).intents());
        assertFalse(groups.get(2).defaultVisible());

        assertEquals("Locked Annotation", groups.get(3).name());
        assertTrue(groups.get(3).locked());
        assertFalse(groups.get(3).defaultVisible());
        assertEquals("ja-JP", groups.get(3).usage().language().orElseThrow());

        List<PdfOptionalContent.OrderNode> order = fromBytes.order();
        assertEquals(3, order.size());
        assertEquals(new PdfOptionalContent.OcgRef(10, 0), order.get(0).ocg().orElseThrow());
        assertEquals("Group (One)", order.get(1).label().orElseThrow());
        assertTrue(order.get(1).ocg().isEmpty());
        assertEquals(2, order.get(1).children().size());
        assertEquals(new PdfOptionalContent.OcgRef(11, 0),
                order.get(1).children().get(0).ocg().orElseThrow());
        assertEquals("Nested", order.get(1).children().get(1).label().orElseThrow());
        assertEquals(new PdfOptionalContent.OcgRef(12, 0),
                order.get(1).children().get(1).children().get(0).ocg().orElseThrow());
        assertEquals(new PdfOptionalContent.OcgRef(13, 0), order.get(2).ocg().orElseThrow());

        assertEquals(
                List.of(List.of(
                        new PdfOptionalContent.OcgRef(10, 0),
                        new PdfOptionalContent.OcgRef(12, 0))),
                fromBytes.radioButtonGroups());

        List<PdfOptionalContent.UsageApplicationEvent> events = fromBytes.usageEvents();
        assertEquals(2, events.size());
        assertEquals("Print", events.get(0).event());
        assertEquals(
                List.of(new PdfOptionalContent.OcgRef(10, 0), new PdfOptionalContent.OcgRef(12, 0)),
                events.get(0).ocgs());
        assertEquals(List.of("Print"), events.get(0).categories());
        assertEquals("View", events.get(1).event());
    }

    @Test
    void incrementalRevisionOverridesDVisibilityAndOcgName() {
        Map<Integer, String> baseObjects = Map.of(
                1, "<< /Type /Catalog /OCProperties 3 0 R >>",
                3, "<< /OCGs [10 0 R 11 0 R] /D 20 0 R >>",
                10, "<< /Type /OCG /Name (One) >>",
                11, "<< /Type /OCG /Name (Two) >>",
                20, "<< /BaseState /ON /OFF [10 0 R] >>");
        BuiltPdf base = buildBase(baseObjects, "");

        PdfOptionalContent.OcProperties before = PdfOptionalContent.read(base.bytes());
        assertEquals(PdfOptionalContent.Status.OK, before.status());
        assertFalse(before.groups().get(0).defaultVisible());
        assertTrue(before.groups().get(1).defaultVisible());

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(base.bytes());
        Map<Integer, String> updated = Map.of(
                10, "<< /Type /OCG /Name (One updated) >>",
                20, "<< /BaseState /ON /ON [10 0 R] /OFF [11 0 R] >>");
        appendRevision(out, updated, 21, base.xrefOffset());

        PdfOptionalContent.OcProperties after =
                PdfOptionalContent.read(out.toByteArray());
        assertEquals(PdfOptionalContent.Status.OK, after.status());
        assertEquals("One updated", after.groups().get(0).name());
        assertTrue(after.groups().get(0).defaultVisible());
        assertFalse(after.groups().get(1).defaultVisible());
    }

    @Test
    void absentWhenCatalogHasNoOcProperties() {
        byte[] pdf = buildBase(
                Map.of(1, "<< /Type /Catalog >>"),
                "").bytes();
        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(pdf);
        assertEquals(PdfOptionalContent.Status.ABSENT, props.status());
        assertEquals(PdfOptionalContent.BaseState.ON, props.baseState());
        assertTrue(props.groups().isEmpty());
        assertTrue(props.order().isEmpty());
        assertTrue(props.radioButtonGroups().isEmpty());
        assertTrue(props.usageEvents().isEmpty());
        assertTrue(props.listMode().isEmpty());
        assertTrue(props.note().isPresent());
    }

    @Test
    void encryptedWhenTrailerCarriesEncrypt() {
        byte[] pdf = buildBase(
                Map.of(1, "<< /Type /Catalog >>"),
                "/Encrypt 99 0 R ").bytes();
        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(pdf);
        assertEquals(PdfOptionalContent.Status.ENCRYPTED, props.status());
        assertTrue(props.groups().isEmpty());
        assertTrue(props.note().orElseThrow().contains("/Encrypt"));
    }

    @Test
    void xrefStreamIsDeclinedWithExplanatoryNote() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeText(out, "%PDF-1.7\n");
        int objectOffset = out.size();
        writeText(out, """
                1 0 obj
                << /Type /XRef /Size 2 /W [1 2 1] /Root 2 0 R >>
                stream
                """);
        out.writeBytes(new byte[] {0, 0, 0, 0});
        writeText(out, "\nendstream\nendobj\nstartxref\n" + objectOffset + "\n%%EOF\n");

        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(out.toByteArray());
        assertEquals(PdfOptionalContent.Status.UNSUPPORTED_XREF, props.status());
        assertTrue(props.note().orElseThrow().contains("XRef stream"));
    }

    @Test
    void cyclicPrevChainFailsCleanly() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeText(out, "%PDF-1.7\n");
        int objectOffset = out.size();
        writeText(out, "1 0 obj\n<< /Type /Catalog >>\nendobj\n");
        int xrefOffset = out.size();
        writeText(out, "xref\n0 2\n0000000000 65535 f \n"
                + pad10(objectOffset) + " 00000 n \n"
                + "trailer\n<< /Size 2 /Root 1 0 R /Prev " + xrefOffset + " >>\n"
                + "startxref\n" + xrefOffset + "\n%%EOF\n");

        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(out.toByteArray());
        assertEquals(PdfOptionalContent.Status.UNSUPPORTED_XREF, props.status());
        assertTrue(props.note().orElseThrow().contains("Cyclic /Prev"));
    }

    @Test
    void malformedPrevIsDeclinedAndDoesNotLoop() {
        byte[] pdf = buildBase(
                Map.of(1, "<< /Type /Catalog >>"),
                "/Prev (not-an-integer) ").bytes();
        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(pdf);
        assertEquals(PdfOptionalContent.Status.UNSUPPORTED_XREF, props.status());
        assertTrue(props.note().orElseThrow().contains("/Prev"));

        byte[] outOfRange = buildBase(
                Map.of(1, "<< /Type /Catalog >>"),
                "/Prev 999999999 ").bytes();
        PdfOptionalContent.OcProperties second = PdfOptionalContent.read(outOfRange);
        assertEquals(PdfOptionalContent.Status.UNSUPPORTED_XREF, second.status());
        assertTrue(second.note().orElseThrow().contains("outside"));
    }

    @Test
    void cyclicIndirectReferenceIsDeclined() {
        byte[] pdf = buildBase(
                Map.of(
                        1, "<< /Type /Catalog /OCProperties 5 0 R >>",
                        5, "6 0 R",
                        6, "5 0 R"),
                "").bytes();
        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(pdf);
        assertEquals(PdfOptionalContent.Status.UNSUPPORTED_XREF, props.status());
        assertTrue(props.note().orElseThrow().contains("Cyclic indirect"));
    }

    @Test
    void cyclicOrderReferenceIsDeclined() {
        byte[] pdf = buildBase(
                Map.of(
                        1, "<< /Type /Catalog /OCProperties 3 0 R >>",
                        3, "<< /OCGs [] /D 20 0 R >>",
                        20, "<< /Order 30 0 R >>",
                        30, "[30 0 R]"),
                "").bytes();
        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(pdf);
        assertEquals(PdfOptionalContent.Status.UNSUPPORTED_XREF, props.status());
        assertTrue(props.note().orElseThrow().contains("/Order"));
    }

    @Test
    void decodesPdfDocEncodingAndIgnoresComments() {
        byte[] pdf = buildBase(
                Map.of(
                        1, "<< /Type /Catalog /OCProperties 3 0 R >>",
                        3, "<< /OCGs [10 0 R] /D 20 0 R >>",
                        20, "<< /BaseState /OFF /ON [10 0 R] >>",
                        10, "<< % comment with ) >> ] [ <<\n"
                                + " /Type /OCG /Name (Caf\u00E9 \u0080) "
                                + "/Intent [/View /Design] >>"),
                "").bytes();
        PdfOptionalContent.OcProperties props = PdfOptionalContent.read(pdf);
        assertEquals(PdfOptionalContent.Status.OK, props.status());
        assertEquals(PdfOptionalContent.BaseState.OFF, props.baseState());
        assertEquals("Caf\u00E9 \u2022", props.groups().get(0).name());
        assertTrue(props.groups().get(0).defaultVisible());
        assertEquals(List.of("View", "Design"), props.groups().get(0).intents());
    }

    @Test
    void nullAndEmptyInputsAreHandledHonestly() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfOptionalContent.read((byte[]) null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfOptionalContent.read((Path) null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfOptionalContent.read((PdfDocument) null));

        PdfOptionalContent.OcProperties empty = PdfOptionalContent.read(new byte[0]);
        assertEquals(PdfOptionalContent.Status.UNSUPPORTED_XREF, empty.status());
        assertTrue(empty.note().isPresent());
    }

    private static String render(PdfOptionalContent.OcProperties props) {
        StringBuilder text = new StringBuilder();
        text.append("status=").append(props.status().name()).append('\n');
        text.append("baseState=").append(props.baseState().name()).append('\n');
        text.append("listMode=").append(optionalText(props.listMode())).append('\n');
        text.append("note=").append(optionalText(props.note())).append('\n');
        text.append("groups:\n");
        for (PdfOptionalContent.Ocg group : props.groups()) {
            PdfOptionalContent.OcgUsage usage = group.usage();
            text.append("  group ").append(formatRef(group.ref()))
                    .append(" name=\"").append(group.name()).append('"')
                    .append(" intents=").append(group.intents())
                    .append(" defaultVisible=").append(group.defaultVisible())
                    .append(" locked=").append(group.locked())
                    .append(" usage=creator=").append(quotedOptional(usage.creator()))
                    .append(", language=").append(quotedOptional(usage.language()))
                    .append(", exportState=").append(quotedOptional(usage.exportState()))
                    .append(", printState=").append(quotedOptional(usage.printState()))
                    .append(", viewState=").append(quotedOptional(usage.viewState()))
                    .append(", zoomMin=").append(optionalDouble(usage.zoomMin()))
                    .append(", zoomMax=").append(optionalDouble(usage.zoomMax()))
                    .append('\n');
        }
        text.append("order:\n");
        for (PdfOptionalContent.OrderNode node : props.order()) {
            appendOrder(text, node, 1);
        }
        text.append("rbGroups:\n");
        for (List<PdfOptionalContent.OcgRef> group : props.radioButtonGroups()) {
            text.append("  ");
            appendRefs(text, group);
            text.append('\n');
        }
        text.append("usageEvents:\n");
        for (PdfOptionalContent.UsageApplicationEvent event : props.usageEvents()) {
            text.append("  event=").append(event.event())
                    .append(" ocgs=");
            appendRefs(text, event.ocgs());
            text.append(" categories=").append(event.categories()).append('\n');
        }
        return text.toString();
    }

    private static void appendOrder(
            StringBuilder text, PdfOptionalContent.OrderNode node, int depth) {
        text.append("  ".repeat(depth));
        if (node.label().isPresent()) {
            text.append("[label=\"").append(node.label().get()).append("\"]\n");
        } else if (node.ocg().isPresent()) {
            text.append("[ocg=").append(formatRef(node.ocg().get())).append("]\n");
        } else {
            text.append("[]\n");
        }
        for (PdfOptionalContent.OrderNode child : node.children()) {
            appendOrder(text, child, depth + 1);
        }
    }

    private static void appendRefs(
            StringBuilder text, List<PdfOptionalContent.OcgRef> refs) {
        text.append('[');
        for (int i = 0; i < refs.size(); i++) {
            if (i > 0) text.append(", ");
            text.append(formatRef(refs.get(i)));
        }
        text.append(']');
    }

    private static String formatRef(PdfOptionalContent.OcgRef ref) {
        return ref.objNum() + ":" + ref.gen();
    }

    private static String optionalText(Optional<String> value) {
        return value.orElse("<empty>");
    }

    private static String quotedOptional(Optional<String> value) {
        return value.map(text -> "\"" + text + "\"").orElse("<empty>");
    }

    private static String optionalDouble(Optional<Double> value) {
        return value.map(String::valueOf).orElse("<empty>");
    }

    private static String readResource(String path) throws Exception {
        try (InputStream stream = PdfOptionalContentTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "test resource missing: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private record BuiltPdf(byte[] bytes, int xrefOffset) {}

    private static BuiltPdf buildBase(Map<Integer, String> objects, String trailerExtra) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeText(out, "%PDF-1.7\n");
        Map<Integer, Integer> offsets = new TreeMap<>();
        int maxObj = 0;
        for (Map.Entry<Integer, String> entry : new TreeMap<>(objects).entrySet()) {
            int num = entry.getKey();
            maxObj = Math.max(maxObj, num);
            offsets.put(num, out.size());
            writeText(out, num + " 0 obj\n" + entry.getValue() + "\nendobj\n");
        }
        int xref = out.size();
        writeText(out, "xref\n0 " + (maxObj + 1) + "\n");
        writeText(out, "0000000000 65535 f \n");
        for (int num = 1; num <= maxObj; num++) {
            Integer offset = offsets.get(num);
            if (offset == null) {
                writeText(out, "0000000000 65535 f \n");
            } else {
                writeText(out, pad10(offset) + " 00000 n \n");
            }
        }
        writeText(out, "trailer\n<< /Size " + (maxObj + 1) + " /Root 1 0 R "
                + trailerExtra + ">>\nstartxref\n" + xref + "\n%%EOF\n");
        return new BuiltPdf(out.toByteArray(), xref);
    }

    private static void appendRevision(
            ByteArrayOutputStream out,
            Map<Integer, String> updated,
            int size,
            int prevXref) {
        Map<Integer, Integer> offsets = new TreeMap<>();
        for (Map.Entry<Integer, String> entry : new TreeMap<>(updated).entrySet()) {
            offsets.put(entry.getKey(), out.size());
            writeText(out, entry.getKey() + " 0 obj\n" + entry.getValue() + "\nendobj\n");
        }
        int xref = out.size();
        writeText(out, "xref\n");
        for (Map.Entry<Integer, Integer> entry : offsets.entrySet()) {
            writeText(out, entry.getKey() + " 1\n");
            writeText(out, pad10(entry.getValue()) + " 00000 n \n");
        }
        writeText(out, "trailer\n<< /Size " + size + " /Root 1 0 R /Prev "
                + prevXref + " >>\nstartxref\n" + xref + "\n%%EOF\n");
    }

    private static void writeText(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String pad10(int value) {
        String digits = Integer.toString(value);
        return "0".repeat(10 - digits.length()) + digits;
    }
}
