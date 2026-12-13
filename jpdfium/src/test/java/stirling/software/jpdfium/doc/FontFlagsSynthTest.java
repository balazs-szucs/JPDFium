package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.text.PdfTextExtractor;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * FontDescriptor {@code /Flags} mapping (ISO 32000-1 table 123) in the
 * font audit/inventory extract and in the embedder writer. Integration case
 * uses the synth trio under {@code synth/fontflags/} (see its README); the
 * writer case uses {@code writer-input.pdf} from the same directory.
 */
class FontFlagsSynthTest {

    /** BaseFont -> descriptor /Flags as written into synth/fontflags/input.pdf. */
    private static final Map<String, Integer> DESCRIPTOR_FLAGS = Map.ofEntries(
            Map.entry("ProbeSans", 32),
            Map.entry("ProbeMono", 33),
            Map.entry("ProbeSerif", 34),
            Map.entry("ProbeSymbolic", 4),
            Map.entry("ProbeScript", 40),
            Map.entry("ProbeItalic", 96),
            Map.entry("ProbeAllCap", 32 | (1 << 16)),
            Map.entry("ProbeSmallCap", 32 | (1 << 17)),
            Map.entry("ProbeForceBold", 32 | (1 << 18)),
            Map.entry("ProbeSerifItal", 98),
            Map.entry("ProbeUnused", 34));

    private static byte[] resource(String name) throws Exception {
        try (InputStream in = FontFlagsSynthTest.class.getResourceAsStream(name)) {
            assertNotNull(in, name + " missing from test resources");
            return in.readAllBytes();
        }
    }

    @Test
    void flagConstantsMatchIso32000Table123() {
        // Bit positions are 1-based in the specification: bit n is worth
        // 1 << (n - 1). The spec's own example, Flags 262178 (Bits 2, 6, 19:
        // Serif, Nonsymbolic, ForceBold), pins the high bits.
        assertEquals(1, PdfFontAuditor.FLAG_FIXED_PITCH);
        assertEquals(2, PdfFontAuditor.FLAG_SERIF);
        assertEquals(4, PdfFontAuditor.FLAG_SYMBOLIC);
        assertEquals(8, PdfFontAuditor.FLAG_SCRIPT);
        assertEquals(32, PdfFontAuditor.FLAG_NONSYMBOLIC);
        assertEquals(64, PdfFontAuditor.FLAG_ITALIC);
        assertEquals(1 << 16, PdfFontAuditor.FLAG_ALL_CAP);
        assertEquals(1 << 17, PdfFontAuditor.FLAG_SMALL_CAP);
        assertEquals(1 << 18, PdfFontAuditor.FLAG_FORCE_BOLD);
        assertEquals(262178, PdfFontAuditor.FLAG_SERIF | PdfFontAuditor.FLAG_NONSYMBOLIC
                | PdfFontAuditor.FLAG_FORCE_BOLD);
    }

    @Test
    void synthFontFlagsPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf = resource("/synth/fontflags/input.pdf");
        String expected = new String(resource("/synth/fontflags/output.txt"), StandardCharsets.UTF_8)
                .stripTrailing();
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
    }

    @Test
    void auditAllReportsDescriptorFlagsIncludingResourceOnlyFonts() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit unavailable in this native build");
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory unavailable in this native build");
        byte[] pdf = resource("/synth/fontflags/input.pdf");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            Map<String, Integer> inventory = new java.util.LinkedHashMap<>();
            for (PdfFontAuditor.FontResource font : PdfFontAuditor.inventory(doc)) {
                inventory.put(font.baseName(), font.flags());
            }
            assertEquals(DESCRIPTOR_FLAGS, inventory, "inventory /Flags per font");

            Map<String, Integer> audited = new java.util.LinkedHashMap<>();
            for (PdfFontAuditor.FontInfo font : PdfFontAuditor.auditAll(doc).fonts()) {
                audited.put(font.baseName(), font.flags());
            }
            // Drawn fonts: descriptor flags win over PDFium's synthesized
            // fallback flags. ProbeUnused (resource-only, never drawn) used
            // to report 0 here; its descriptor carries the serif bit (34).
            assertEquals(DESCRIPTOR_FLAGS, audited, "auditAll /Flags per font");
        }
    }

    @Test
    void auditKeepsEveryDescriptorBitForDrawnFonts() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit unavailable in this native build");
        byte[] pdf = resource("/synth/fontflags/input.pdf");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            for (PdfFontAuditor.FontInfo font : PdfFontAuditor.audit(doc).fonts()) {
                int descriptor = DESCRIPTOR_FLAGS.getOrDefault(font.baseName(), 0);
                // PDFium may add its fallback face's FixedPitch bit for
                // non-embedded faces, but no descriptor bit may be lost.
                assertEquals(descriptor, font.flags() & descriptor,
                        "audit flags lost descriptor bits for " + font.baseName());
            }
        }
    }

    @Test
    void writerStampsSerifScriptAndItalicBitsFromTheProgram() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        assumeTrue(PdfFontAuditor.isSupported(), "font audit unavailable in this native build");
        byte[] pdf = resource("/synth/fontflags/writer-input.pdf");
        byte[] out = PdfFontEmbedder.embed(pdf, Map.of(
                "WriterProbeSerif", PdfFontEmbedder.bundledProgram("LiberationSerif-Regular.ttf.xz"),
                "WriterProbeMono", PdfFontEmbedder.bundledProgram("LiberationMono-Regular.ttf.xz"),
                "WriterProbeSansItalic", PdfFontEmbedder.bundledProgram("LiberationSans-Italic.ttf.xz"),
                "WriterProbeSans", PdfFontEmbedder.bundledProgram("LiberationSans-Regular.ttf.xz"),
                "WriterProbeSerifBoldItalic",
                        PdfFontEmbedder.bundledProgram("LiberationSerif-BoldItalic.ttf.xz")));
        Map<String, PdfFontAuditor.FontInfo> byName = new java.util.TreeMap<>();
        try (PdfDocument doc = PdfDocument.open(out)) {
            for (PdfFontAuditor.FontInfo font : PdfFontAuditor.audit(doc).fonts()) {
                byName.put(font.baseName(), font);
            }
        }
        PdfFontAuditor.FontInfo serif = byName.get("WriterProbeSerif");
        assertNotNull(serif, "serif writer font missing");
        assertTrue((serif.flags() & PdfFontAuditor.FLAG_SERIF) != 0, "serif face needs the Serif bit: " + serif);
        assertTrue((serif.flags() & PdfFontAuditor.FLAG_NONSYMBOLIC) != 0, serif.toString());
        assertTrue((serif.flags() & PdfFontAuditor.FLAG_ITALIC) == 0, serif.toString());

        PdfFontAuditor.FontInfo mono = byName.get("WriterProbeMono");
        assertNotNull(mono, "mono writer font missing");
        assertTrue((mono.flags() & PdfFontAuditor.FLAG_FIXED_PITCH) != 0, mono.toString());

        PdfFontAuditor.FontInfo sansItalic = byName.get("WriterProbeSansItalic");
        assertNotNull(sansItalic, "sans italic writer font missing");
        assertTrue((sansItalic.flags() & PdfFontAuditor.FLAG_ITALIC) != 0, sansItalic.toString());
        assertTrue((sansItalic.flags() & PdfFontAuditor.FLAG_SERIF) == 0, sansItalic.toString());
        assertTrue(sansItalic.italicAngle() < 0, sansItalic.toString());

        PdfFontAuditor.FontInfo serifBoldItalic = byName.get("WriterProbeSerifBoldItalic");
        assertNotNull(serifBoldItalic, "serif bold italic writer font missing");
        assertTrue((serifBoldItalic.flags() & PdfFontAuditor.FLAG_SERIF) != 0, serifBoldItalic.toString());
        assertTrue((serifBoldItalic.flags() & PdfFontAuditor.FLAG_ITALIC) != 0, serifBoldItalic.toString());
    }

    @Test
    void embedMissingResolvesNeutralNamesByDescriptorFlags(@TempDir Path empty) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        assumeTrue(PdfFontAuditor.inventoryAvailable(), "font inventory unavailable in this native build");
        byte[] pdf = resource("/synth/fontflags/input.pdf");
        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(pdf, empty);
        Map<String, PdfFontEmbedder.FontStatus> byName = new java.util.TreeMap<>();
        for (PdfFontEmbedder.FontStatus status : result.statuses()) {
            byName.put(status.baseName(), status);
        }
        assertResolved(byName, "ProbeSerif", "LiberationSerif-Regular.ttf.xz");
        assertResolved(byName, "ProbeMono", "LiberationMono-Regular.ttf.xz");
        assertResolved(byName, "ProbeItalic", "LiberationSans-Italic.ttf.xz");
        assertResolved(byName, "ProbeSerifItal", "LiberationSerif-Italic.ttf.xz");
        assertResolved(byName, "ProbeSans", "LiberationSans-Regular.ttf.xz");
        // ForceBold must not select a bold face: it only entails serif-group
        // resolution via the nonsymbolic default, at regular weight.
        assertResolved(byName, "ProbeForceBold", "LiberationSans-Regular.ttf.xz");
        // No bundled face matches a script or a purely symbolic original.
        assertUnresolved(byName, "ProbeScript");
        assertUnresolved(byName, "ProbeSymbolic");
        assertTrue(result.unresolved().contains("ProbeScript"), result.unresolved().toString());
        assertTrue(result.unresolved().contains("ProbeSymbolic"), result.unresolved().toString());
    }

    private static void assertResolved(Map<String, PdfFontEmbedder.FontStatus> byName,
                                       String name, String sourceSuffix) {
        PdfFontEmbedder.FontStatus status = byName.get(name);
        assertNotNull(status, "no status for " + name);
        assertTrue(status.resolved(), name + ": " + status);
        assertTrue(status.source().endsWith(sourceSuffix),
                name + " expected " + sourceSuffix + " but got " + status.source());
    }

    private static void assertUnresolved(Map<String, PdfFontEmbedder.FontStatus> byName, String name) {
        PdfFontEmbedder.FontStatus status = byName.get(name);
        assertNotNull(status, "no status for " + name);
        assertTrue(!status.resolved(), name + ": " + status);
    }
}
