package stirling.software.jpdfium.fonts;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.PdfFontAuditor;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Variable-font (fvar) handling: pure-Java SFNT parsing, classification,
 * subset retention, and auditor reporting on synthetic variable-font PDFs
 * (fontTools-generated SynthVar: {@code wght} 100..900, default 400, named
 * instances Regular=400/Bold=700; see {@code fonts/variable} resources).
 */
class VariableFontTest {

    private static final Path FIXTURES = Path.of("src/test/resources/fonts/variable");
    private static final float DELTA = 0.0001f;

    // ---------- pure-Java SFNT/fvar parsing (no native library needed) ----------

    @Test
    void parsesAxesAndNamedInstances() {
        byte[] font = synth(true, false).bytes;
        assertTrue(FontNormalizer.isVariableFont(font));

        var info = FontNormalizer.variableFontInfo(font).orElseThrow();
        assertEquals(1, info.axes().size());
        var axis = info.axes().get(0);
        assertEquals("wght", axis.tag());
        assertEquals(100f, axis.minimum(), DELTA);
        assertEquals(400f, axis.defaultValue(), DELTA);
        assertEquals(900f, axis.maximum(), DELTA);
        assertEquals("Weight", axis.name(), "Windows name record wins over Macintosh");

        assertEquals(2, info.instances().size());
        assertEquals("Regular", info.instances().get(0).name());
        assertEquals(Map.of("wght", 400f), info.instances().get(0).coordinates());
        assertEquals("Bold", info.instances().get(1).name());
        assertEquals(Map.of("wght", 700f), info.instances().get(1).coordinates());
    }

    @Test
    void staticFontIsNotVariable() {
        byte[] font = synth(false, false).bytes;
        assertFalse(FontNormalizer.isVariableFont(font));
        assertTrue(FontNormalizer.variableFontInfo(font).isEmpty());
    }

    @Test
    void acceptsFirstFontOfTtc() {
        byte[] font = synth(true, true).bytes;
        assertTrue(FontNormalizer.isVariableFont(font));
        var info = FontNormalizer.variableFontInfo(font).orElseThrow();
        assertEquals("wght", info.axes().get(0).tag());
        assertEquals("Bold", info.instances().get(1).name());
    }

    @Test
    void malformedFvarIsVariableByTagButUnparseable() {
        Fixture fixture = synth(true, false);
        byte[] corrupt = fixture.bytes.clone();
        ByteBuffer.wrap(corrupt).putShort(fixture.fvarOffset + 8, (short) 999);
        assertTrue(FontNormalizer.isVariableFont(corrupt), "fvar tag still present");
        assertTrue(FontNormalizer.variableFontInfo(corrupt).isEmpty());
    }

    @Test
    void nonFontsAndEmptyInputAreNotVariable() {
        assertFalse(FontNormalizer.isVariableFont(new byte[0]));
        assertTrue(FontNormalizer.variableFontInfo(new byte[0]).isEmpty());
        byte[] junk = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12};
        assertFalse(FontNormalizer.isVariableFont(junk));
        assertTrue(FontNormalizer.variableFontInfo(junk).isEmpty());
    }

    @Test
    void nullInputRejected() {
        assertThrows(IllegalArgumentException.class, () -> FontNormalizer.isVariableFont(null));
        assertThrows(IllegalArgumentException.class, () -> FontNormalizer.variableFontInfo(null));
    }

    @Test
    void classificationRecordCarriesVariableFlag() {
        var fc = new FontNormalizer.FontClassification(
                FontType.TRUETYPE, true, true, 5, 1000, false, false, "SynthVar", true);
        assertTrue(fc.variable());
    }

    // ---------- real synthetic fonts / PDFs (pure-Java parse, no natives) ----------

    @Test
    void readsAxesAndInstancesOfSyntheticVariableFont() throws Exception {
        byte[] vf = Files.readAllBytes(FIXTURES.resolve("SynthVar.ttf"));
        var info = FontNormalizer.variableFontInfo(vf).orElseThrow();
        assertEquals(List.of("wght"), info.axes().stream().map(FontNormalizer.VariableAxis::tag).toList());
        assertEquals(100f, info.axes().get(0).minimum(), DELTA);
        assertEquals(400f, info.axes().get(0).defaultValue(), DELTA);
        assertEquals(900f, info.axes().get(0).maximum(), DELTA);
        assertEquals("Weight", info.axes().get(0).name());
        assertEquals(List.of("Regular", "Bold"),
                info.instances().stream().map(FontNormalizer.NamedInstance::name).toList());
        assertEquals(700f, info.instances().get(1).coordinates().get("wght"), DELTA);

        byte[] master = Files.readAllBytes(FIXTURES.resolve("SynthVar-Regular.ttf"));
        assertFalse(FontNormalizer.isVariableFont(master));
        assertTrue(FontNormalizer.variableFontInfo(master).isEmpty());
    }

    // ---------- native-backed APIs ----------

    @Test
    void classifyDistinguishesVariableFontFromStaticMaster() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "classify requires the real native library");
        byte[] vf = Files.readAllBytes(FIXTURES.resolve("SynthVar.ttf"));
        byte[] master = Files.readAllBytes(FIXTURES.resolve("SynthVar-Regular.ttf"));

        var variable = FontNormalizer.classify(vf);
        assertTrue(variable.variable());
        assertEquals(FontType.TRUETYPE, variable.type());
        assertEquals(5, variable.numGlyphs());

        var statik = FontNormalizer.classify(master);
        assertFalse(statik.variable());
        assertEquals(variable.family(), statik.family(),
                "otherwise indistinguishable: the flag is the only difference");
    }

    @Test
    void subsetRetainsVariationData() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "subset requires the real native library");
        byte[] vf = Files.readAllBytes(FIXTURES.resolve("SynthVar.ttf"));
        for (boolean retainGids : new boolean[] {false, true}) {
            byte[] subset = FontLib.subset(vf, new int[] {32, 65, 66}, retainGids);
            assertTrue(FontNormalizer.isVariableFont(subset), "retainGids=" + retainGids);
            var info = FontNormalizer.variableFontInfo(subset).orElseThrow();
            assertEquals("wght", info.axes().get(0).tag());
            assertEquals(List.of("Regular", "Bold"),
                    info.instances().stream().map(FontNormalizer.NamedInstance::name).toList());
            assertEquals(700f, info.instances().get(1).coordinates().get("wght"), DELTA);
            boolean[] covered = FontLib.coversText(subset, new int[] {65, 66, 90});
            assertTrue(covered[0] && covered[1], "retained glyphs covered");
            assertFalse(covered[2], "unused glyph Z dropped from the subset");
        }
    }

    @Test
    void auditorReportsVariableForSimpleAndCidEmbeddings() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "audit requires the real native library");
        assumeTrue(PdfFontAuditor.isSupported(), "font audit not supported by this build");
        long vfSize = Files.size(FIXTURES.resolve("SynthVar.ttf"));

        for (String name : new String[] {"var-simple.pdf", "var-cid.pdf"}) {
            byte[] pdf = Files.readAllBytes(FIXTURES.resolve(name));
            try (PdfDocument doc = PdfDocument.open(pdf)) {
                var report = PdfFontAuditor.audit(doc);
                assertEquals(1, report.fonts().size(), name);
                var font = report.fonts().get(0);
                assertTrue(font.embedded(), name);
                assertTrue(font.variable(), name);
                assertEquals(vfSize, font.fontDataSize(), name);
                assertEquals(400, font.weight(),
                        "weight is the default-instance OS/2 class for variable fonts");
                assertTrue(PdfFontAuditor.auditAll(doc).fonts().get(0).variable(), name);
            }
        }

        byte[] pdf = Files.readAllBytes(FIXTURES.resolve("static-simple.pdf"));
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            var font = PdfFontAuditor.audit(doc).fonts().get(0);
            assertTrue(font.embedded());
            assertFalse(font.variable());
        }
    }

    @Test
    void namedInstancesExtractableFromEmbeddedProgram() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "font extraction requires the real native library");
        byte[] pdf = Files.readAllBytes(FIXTURES.resolve("var-cid.pdf"));
        try (PdfDocument doc = PdfDocument.open(pdf);
                PdfPage page = doc.page(0)) {
            byte[] program = FontNormalizer.extractFontData(page.nativeHandle(), 0);
            var info = FontNormalizer.variableFontInfo(program).orElseThrow();
            assertEquals(List.of("Regular", "Bold"),
                    info.instances().stream().map(FontNormalizer.NamedInstance::name).toList());
            assertEquals(700f, info.instances().get(1).coordinates().get("wght"), DELTA);
        }
    }

    // ---------- hand-built minimal SFNT fixture ----------

    private record Fixture(byte[] bytes, int fvarOffset) {}

    private record NameRecord(int platform, int encoding, int language, int nameId, byte[] data) {}

    private static Fixture synth(boolean variable, boolean ttc) {
        byte[] fvar = variable ? fvarBytes() : new byte[0];
        byte[] name = nameBytes();
        int numTables = variable ? 2 : 1;
        int fontOffset = ttc ? 16 : 0;
        int directoryEnd = fontOffset + 12 + 16 * numTables;
        int fvarOffset = variable ? directoryEnd : -1;
        int nameOffset = directoryEnd + fvar.length;
        int total = nameOffset + name.length;
        ByteBuffer buf = ByteBuffer.allocate(total);
        if (ttc) {
            buf.put("ttcf".getBytes(StandardCharsets.US_ASCII));
            buf.putInt(0x0002_0000);
            buf.putInt(1);
            buf.putInt(fontOffset);
        }
        buf.position(fontOffset);
        buf.putInt(0x0001_0000);
        buf.putShort((short) numTables);
        buf.putShort((short) 0);
        buf.putShort((short) 0);
        buf.putShort((short) 0);
        if (variable) {
            putEntry(buf, "fvar", fvarOffset, fvar.length);
        }
        putEntry(buf, "name", nameOffset, name.length);
        if (variable) {
            buf.position(fvarOffset);
            buf.put(fvar);
        }
        buf.position(nameOffset);
        buf.put(name);
        return new Fixture(buf.array(), fvarOffset);
    }

    private static void putEntry(ByteBuffer buf, String tag, int offset, int length) {
        buf.put(tag.getBytes(StandardCharsets.US_ASCII));
        buf.putInt(0);
        buf.putInt(offset);
        buf.putInt(length);
    }

    private static int fixed(float value) {
        return Math.round(value * 65536f);
    }

    private static byte[] fvarBytes() {
        // header(16) + one axis(20) + two instances(subfamily,flags,coordFixed,psName=0xffff)
        ByteBuffer buf = ByteBuffer.allocate(16 + 20 + 2 * 10);
        buf.putShort((short) 1);
        buf.putShort((short) 0);
        buf.putShort((short) 16);
        buf.putShort((short) 2);
        buf.putShort((short) 1);
        buf.putShort((short) 20);
        buf.putShort((short) 2);
        buf.putShort((short) 10);
        buf.put("wght".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(fixed(100f));
        buf.putInt(fixed(400f));
        buf.putInt(fixed(900f));
        buf.putShort((short) 0);
        buf.putShort((short) 256);
        buf.putShort((short) 2);
        buf.putShort((short) 0);
        buf.putInt(fixed(400f));
        buf.putShort((short) 0xffff);
        buf.putShort((short) 257);
        buf.putShort((short) 0);
        buf.putInt(fixed(700f));
        buf.putShort((short) 0xffff);
        return buf.array();
    }

    private static byte[] nameBytes() {
        List<NameRecord> records = List.of(
                new NameRecord(3, 1, 0x0409, 256, "Weight".getBytes(StandardCharsets.UTF_16BE)),
                new NameRecord(1, 0, 0, 256, "WeightMac".getBytes(StandardCharsets.ISO_8859_1)),
                new NameRecord(3, 1, 0x0409, 2, "Regular".getBytes(StandardCharsets.UTF_16BE)),
                new NameRecord(3, 1, 0x0409, 257, "Bold".getBytes(StandardCharsets.UTF_16BE)),
                new NameRecord(1, 0, 0, 257, "BoldMac".getBytes(StandardCharsets.ISO_8859_1)));
        int stringsLength = records.stream().mapToInt(r -> r.data().length).sum();
        ByteBuffer buf = ByteBuffer.allocate(6 + 12 * records.size() + stringsLength);
        buf.putShort((short) 0);
        buf.putShort((short) records.size());
        buf.putShort((short) (6 + 12 * records.size()));
        int offset = 0;
        for (NameRecord r : records) {
            buf.putShort((short) r.platform());
            buf.putShort((short) r.encoding());
            buf.putShort((short) r.language());
            buf.putShort((short) r.nameId());
            buf.putShort((short) r.data().length);
            buf.putShort((short) offset);
            offset += r.data().length;
        }
        for (NameRecord r : records) {
            buf.put(r.data());
        }
        return buf.array();
    }
}
