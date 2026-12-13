package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.ColorBindings;
import stirling.software.jpdfium.panama.PageEditBindings;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Total-ink (TAC) behaviour when Separation/DeviceN colours are flattened to
 * DeviceCMYK by the optimize-side converter ({@link PdfColorConverter}), plus
 * the contrasting pdfx-side and structural-optimize handling.
 *
 * <p>Synth trio in {@code synth/gcr-optimize/}: a six-colorant DeviceN with a
 * DeviceCMYK alternate whose tint can sum to 400% ink, a two-spot DeviceN with
 * a DeviceRGB alternate, and a Separation with a DeviceCMYK alternate whose
 * tint reaches [1 1 1 1]. Full-GCR naive conversion is bounded at 200% total
 * ink, the bundled compact ICC profile caps its separation at 245%, and only
 * the explicit no-GCR opt-out can reach the 300% pure-CMY ceiling. The pdfx
 * path and structural qpdf optimize both preserve spot colour spaces.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class DeviceNInkLimitTest {

    /** 200% of 255: ceiling of absolute (subtractive) full GCR in the naive path. */
    private static final int FULL_GCR_MAX_TOTAL = 510;
    /** 245% of 255, rounded down: TAC cap baked into the compact CMYK profile. */
    private static final int ICC_MAX_TOTAL = 624;
    /** 300% of 255: pure-CMY ceiling when black generation is switched off. */
    private static final int NO_GCR_MAX_TOTAL = 765;

    private record Fill(int space, float[] components, int r, int g, int b,
                        boolean cmykOk, int[] cmyk) {
        int totalInk() {
            return cmyk[0] + cmyk[1] + cmyk[2] + cmyk[3];
        }
    }

    private static byte[] synth(String name) throws Exception {
        URL url = DeviceNInkLimitTest.class.getResource("/synth/gcr-optimize/" + name);
        assertNotNull(url, "synth fixture missing: " + name);
        return Files.readAllBytes(Path.of(url.toURI()));
    }

    private static List<Fill> fills(PdfDocument doc) throws Throwable {
        List<Fill> out = new ArrayList<>();
        try (PdfPage page = doc.page(0); Arena arena = Arena.ofConfined()) {
            MemorySegment raw = page.rawHandleForRead();
            MemorySegment r = arena.allocate(JAVA_INT);
            MemorySegment g = arena.allocate(JAVA_INT);
            MemorySegment b = arena.allocate(JAVA_INT);
            MemorySegment a = arena.allocate(JAVA_INT);
            int count = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(raw);
            for (int i = 0; i < count; i++) {
                MemorySegment obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject
                        .invokeExact(raw, i);
                if (obj == null || obj.equals(MemorySegment.NULL)) continue;
                int type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj);
                if (type != 1 && type != 2) continue;
                int ok = (int) PageEditBindings.FPDFPageObj_GetFillColor
                        .invokeExact(obj, r, g, b, a);
                int[] cmyk = new int[5];
                boolean cmykOk = ColorBindings.getFillColorCmyk(obj, cmyk);
                out.add(new Fill(ColorBindings.fillColorSpace(obj),
                        ColorBindings.fillColorComponents(obj), ok == 0 ? -1 : r.get(JAVA_INT, 0),
                        ok == 0 ? -1 : g.get(JAVA_INT, 0), ok == 0 ? -1 : b.get(JAVA_INT, 0),
                        cmykOk, cmyk));
            }
        }
        return out;
    }

    private static PdfColorConverter.ColorConvertOptions cmykOpts(boolean extractBlack,
                                                                  byte[] icc) {
        return PdfColorConverter.ColorConvertOptions.builder()
                .targetColorSpace(PdfColorConverter.ColorSpace.CMYK)
                .convertSpotColors(true)
                .convertImages(false)
                .extractBlack(extractBlack)
                .iccProfile(icc)
                .build();
    }

    private static void assumeCmyk() {
        assumeTrue(PdfColorConverter.supportsColorSpace(PdfColorConverter.ColorSpace.CMYK),
                "vector CMYK unavailable");
    }

    private static void assertAllCmykWithin(List<Fill> fills, int maxTotal, String path) {
        for (Fill fill : fills) {
            assertEquals(ColorBindings.COLORSPACE_DEVICECMYK, fill.space(),
                    path + ": spot fill must be flattened to DeviceCMYK");
            assertTrue(fill.cmykOk(), path + ": converted fill must expose CMYK values");
            assertTrue(fill.totalInk() <= maxTotal,
                    path + ": total ink " + fill.totalInk() + " exceeds " + maxTotal);
        }
    }

    @Test
    void deviceN6FlatteningBoundsTotalInk() throws Throwable {
        assumeCmyk();
        byte[] pdf = synth("devicen6-cmykalt.pdf");

        // Default conversion preserves the spot space entirely (no ink is
        // recomputed, the six colorants keep their own plates).
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(0, PdfColorConverter.toCmyk(doc),
                    "DeviceN must survive default CMYK conversion untouched");
            for (Fill fill : fills(doc)) {
                assertEquals(ColorBindings.COLORSPACE_DEVICEN, fill.space());
                assertEquals(6, fill.components().length);
            }
        }

        // Full GCR: the all-inks rect collapses to K only, nothing exceeds 200%.
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            int converted = PdfColorConverter.convert(doc, cmykOpts(true, null));
            List<Fill> fills = fills(doc);
            assertEquals(3, converted);
            assertAllCmykWithin(fills, FULL_GCR_MAX_TOTAL, "naive GCR");
            assertEquals(255, fills.get(0).cmyk()[3],
                    "400%-ink DeviceN black must become K-only under full GCR");
            assertEquals(0, fills.get(0).cmyk()[0] + fills.get(0).cmyk()[1] + fills.get(0).cmyk()[2]);
        }

        // ICC: bounded by the profile separation cap, not by naive-GCR maths.
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            int converted = PdfColorConverter.convert(doc,
                    cmykOpts(true, PdfIccProfiles.compactCmyk()));
            assertEquals(3, converted);
            assertAllCmykWithin(fills(doc), ICC_MAX_TOTAL, "ICC");
        }

        // No-GCR opt-out: documented pure-CMY behaviour, ceiling exactly 300%.
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            int converted = PdfColorConverter.convert(doc, cmykOpts(false, null));
            List<Fill> fills = fills(doc);
            assertEquals(3, converted);
            assertAllCmykWithin(fills, NO_GCR_MAX_TOTAL, "no GCR");
            assertEquals(NO_GCR_MAX_TOTAL, fills.get(0).totalInk(),
                    "no-GCR black must be pure CMY (255,255,255,0) = 300% total ink");
            assertEquals(0, fills.get(0).cmyk()[3]);
        }
    }

    @Test
    void deviceNRgbAlternateFlatteningBoundsTotalInk() throws Throwable {
        assumeCmyk();
        byte[] pdf = synth("devicen-rgbalt.pdf");

        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(4, PdfColorConverter.convert(doc, cmykOpts(true, null)));
            List<Fill> fills = fills(doc);
            assertAllCmykWithin(fills, FULL_GCR_MAX_TOTAL, "naive GCR");
            assertEquals(510, fills.get(1).totalInk(),
                    "saturated green spot must land exactly on the 200% full-GCR ceiling");
            assertEquals(255, fills.get(0).cmyk()[3]);
            assertEquals(0, fills.get(0).cmyk()[0] + fills.get(0).cmyk()[1] + fills.get(0).cmyk()[2],
                    "black spot must become K-only under full GCR");
        }

        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(4, PdfColorConverter.convert(doc,
                    cmykOpts(true, PdfIccProfiles.compactCmyk())));
            assertAllCmykWithin(fills(doc), ICC_MAX_TOTAL, "ICC");
        }

        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(4, PdfColorConverter.convert(doc, cmykOpts(false, null)));
            List<Fill> fills = fills(doc);
            assertAllCmykWithin(fills, NO_GCR_MAX_TOTAL, "no GCR");
            assertEquals(NO_GCR_MAX_TOTAL, fills.get(0).totalInk());
        }
    }

    @Test
    void separationFlatteningBoundsTotalInk() throws Throwable {
        assumeCmyk();
        byte[] pdf = synth("separation-cmykalt.pdf");

        // Source alt ink at tint 1.0 is [1 1 1 1] = 400%; flattening via the
        // rendered RGB must not re-emit anything near that under default GCR.
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(0, PdfColorConverter.toCmyk(doc),
                    "Separation must survive default CMYK conversion untouched");
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(2, PdfColorConverter.convert(doc, cmykOpts(true, null)));
            List<Fill> fills = fills(doc);
            assertAllCmykWithin(fills, FULL_GCR_MAX_TOTAL, "naive GCR");
            assertEquals(255, fills.get(0).totalInk());
            assertEquals(255, fills.get(0).cmyk()[3], "full-tint spot black must become K-only");
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(2, PdfColorConverter.convert(doc,
                    cmykOpts(true, PdfIccProfiles.compactCmyk())));
            assertAllCmykWithin(fills(doc), ICC_MAX_TOTAL, "ICC");
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(2, PdfColorConverter.convert(doc, cmykOpts(false, null)));
            List<Fill> fills = fills(doc);
            assertAllCmykWithin(fills, NO_GCR_MAX_TOTAL, "no GCR");
            assertEquals(NO_GCR_MAX_TOTAL, fills.get(0).totalInk());
        }
    }

    @Test
    void structuralOptimizePreservesDeviceNVerbatim() throws Throwable {
        byte[] pdf = synth("devicen6-cmykalt.pdf");
        byte[] optimized = PdfOptimizer.compress(pdf, 6, false, true);
        assertNotNull(optimized, "structural optimize must produce output");
        try (PdfDocument doc = PdfDocument.open(optimized)) {
            List<Fill> fills = fills(doc);
            assertEquals(3, fills.size());
            for (Fill fill : fills) {
                assertEquals(ColorBindings.COLORSPACE_DEVICEN, fill.space(),
                        "qpdf optimize must not touch colour spaces");
                assertNotNull(fill.components());
                assertEquals(6, fill.components().length);
            }
            assertEquals(1.0f, fills.get(0).components()[0]);
            assertEquals(1.0f, fills.get(0).components()[5]);
        }
    }

    @Test
    void pdfxPreservesSpotSpacesAndConvertsRgbAlternate() throws Throwable {
        assumeTrue(PdfXConverter.isSupported(), "PDF/X conversion unavailable");
        PdfXOptions options = PdfXOptions.builder()
                .standard(PdfXStandard.PDF_X_4)
                .useCompactCmyk()
                .embedMissingFonts(false)
                .build();

        // CMYK-alt DeviceN / Separation: spot spaces preserved as DeviceN /
        // Separation (source plates are not summed into a TAC figure).
        for (String name : new String[] {"devicen6-cmykalt.pdf", "separation-cmykalt.pdf"}) {
            byte[] out = PdfXConverter.applyMetadata(synth(name), options);
            try (PdfDocument doc = PdfDocument.open(out)) {
                for (Fill fill : fills(doc)) {
                    assertTrue(fill.space() == ColorBindings.COLORSPACE_DEVICEN
                                    || fill.space() == ColorBindings.COLORSPACE_SEPARATION,
                            name + ": pdfx must preserve the spot space, got " + fill.space());
                }
            }
        }

        // RGB-alt DeviceN: the space stays DeviceN but its alternate (and tint
        // function) becomes DeviceCMYK through the ICC LUT, so the rendered
        // colour of the all-inks rect is the profile's black, not raw RGB black.
        byte[] out = PdfXConverter.applyMetadata(synth("devicen-rgbalt.pdf"), options);
        try (PdfDocument doc = PdfDocument.open(out)) {
            List<Fill> fills = fills(doc);
            for (Fill fill : fills) {
                assertEquals(ColorBindings.COLORSPACE_DEVICEN, fill.space());
            }
            assertNotEquals(0, fills.get(0).r() + fills.get(0).g() + fills.get(0).b(),
                    "converted RGB alternate must render as CMYK black, not (0,0,0)");
        }
    }
}
