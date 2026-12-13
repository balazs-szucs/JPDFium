package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TJ adjustments must be applied exactly once in the raster.
 *
 * <p>The Java render paths ({@link PdfRenderer} / {@link PdfPage}) delegate to
 * native PDFium, which applies TJ/Tc itself; the text-extraction word model
 * only re-decides word breaks and never feeds the raster. This test
 * pins that contract with pixel measurements so a future Java-side TJ
 * re-application (double kerning) fails loudly: every expected width below
 * was measured from MuPDF and corroborated with poppler (agreement &lt;0.5pt).
 * Requires the real native, like the other pixel tests.
 *
 * <p>Synth trio: {@code synth/render-tj/} (input.pdf, output.txt, README.txt).
 * output.txt lists the expected ink width (pt, at 144dpi: px/2) per line.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class RenderTjKerningSynthTest {

    private static final int DPI = 144;
    private static final double PX_PER_PT = DPI / 72.0;

    @Test
    void tjAdjustmentsAreAppliedExactlyOnceInRaster() throws Exception {
        Map<Integer, Double> expectedWidthPt = expectedWidths();
        byte[] pdf;
        try (InputStream in = RenderTjKerningSynthTest.class.getResourceAsStream("/synth/render-tj/input.pdf")) {
            assertNotNull(in, "synth/render-tj/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }

        BufferedImage image;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            image = new PdfRenderer(doc).renderImageWithDPI(0, DPI);
        }
        assertEquals(1224, image.getWidth(), "612pt at 144dpi");
        assertEquals(1584, image.getHeight(), "792pt at 144dpi");

        List<BandRows> bands = inkBands(image);
        assertEquals(9, bands.size(), "one ink band per synth line");

        double[] width = new double[9];
        for (int i = 0; i < 9; i++) {
            width[i] = bands.get(i).widthPt();
            double expected = expectedWidthPt.get(i + 1);
            assertEquals(expected, width[i], 2.5,
                    "line " + (i + 1) + " ink width must match the MuPDF-measured single-application width");
        }

        // Relative guards: these cancel glyph bearings/font substitution and
        // are the values a double application would roughly double.
        // [(A)200(V)200(a)] TJ tightens AVa by 2 x 2.4pt = 4.8pt (double: 9.6pt).
        assertEquals(4.8, width[1] - width[2], 1.6, "TJ +200 x2 tightening applied once");
        // [(H)-400(e)-400(l)-400(l)-400(o)] TJ loosens Hello by 4 x 4.8pt = 19.2pt (double: 38.4pt).
        assertEquals(19.2, width[3] - width[0], 2.0, "TJ -400 x4 loosening applied once");
        // [(W)500(o)500(w)] TJ tightens Wow by 2 x 6pt; double would collapse it to ~2pt.
        assertTrue(width[6] > 11.0 && width[6] < 17.0, "TJ +500 x2 Wow width: " + width[6]);

        // [(A)-1000(B)-1000(C)-1000(D)] TJ: four isolated glyph clusters whose
        // centre span is ~61pt single-application (~97pt if TJ were doubled).
        List<double[]> clusters = bands.get(5).columnClustersPt(image);
        assertEquals(4, clusters.size(), "ABCD spread line must have 4 glyph clusters");
        double centreSpan = clusters.get(3)[0] - clusters.get(0)[0];
        assertEquals(61.2, centreSpan, 2.5, "ABCD cluster centre span (TJ -1000 x3 applied once)");

        // [(Hello)-1000(world)] TJ: the o->w cluster-centre gap carries one
        // extra 12pt TJ displacement (double would push it ~12pt wider).
        List<double[]> helloWorld = bands.get(4).columnClustersPt(image);
        assertTrue(helloWorld.size() >= 9, "Hello world clusters: " + helloWorld.size());
        double wordGap = helloWorld.get(5)[0] - helloWorld.get(4)[0];
        assertEquals(19.4, wordGap, 2.5, "Hello->world centre gap (TJ -1000 applied once)");
    }

    private static Map<Integer, Double> expectedWidths() throws Exception {
        Map<Integer, Double> widths = new HashMap<>();
        try (InputStream in = RenderTjKerningSynthTest.class.getResourceAsStream("/synth/render-tj/output.txt")) {
            assertNotNull(in, "synth/render-tj/output.txt missing from test resources");
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList()) {
                line = line.strip();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] parts = line.split("\\s+");
                widths.put(Integer.parseInt(parts[0]), Double.parseDouble(parts[1]));
            }
        }
        assertEquals(9, widths.size(), "output.txt must list 9 line widths");
        return widths;
    }

    /** One horizontal ink band: row range plus ink [minX..maxX] over those rows. */
    private record BandRows(int topRow, int bottomRow, int minX, int maxX) {
        double widthPt() {
            return (maxX - minX + 1) / PX_PER_PT;
        }

        List<double[]> columnClustersPt(BufferedImage image) {
            boolean[] inkCol = new boolean[image.getWidth()];
            for (int y = topRow; y <= bottomRow; y++) {
                for (int x = minX; x <= maxX; x++) {
                    if (isInk(image, x, y)) inkCol[x] = true;
                }
            }
            List<double[]> clusters = new ArrayList<>();
            int start = -1;
            int prev = -1;
            for (int x = 0; x < inkCol.length; x++) {
                if (!inkCol[x]) continue;
                if (start < 0) {
                    start = prev = x;
                } else if (x - prev <= 2) {
                    prev = x;
                } else {
                    clusters.add(new double[]{(start + prev) / 2.0 / PX_PER_PT});
                    start = prev = x;
                }
            }
            if (start >= 0) clusters.add(new double[]{(start + prev) / 2.0 / PX_PER_PT});
            return clusters;
        }
    }

    private static List<BandRows> inkBands(BufferedImage image) {
        List<BandRows> bands = new ArrayList<>();
        int top = -1;
        int bottom = -1;
        int minX = Integer.MAX_VALUE;
        int maxX = -1;
        int lastInkRow = -10;
        for (int y = 0; y < image.getHeight(); y++) {
            int rowMin = Integer.MAX_VALUE;
            int rowMax = -1;
            for (int x = 0; x < image.getWidth(); x++) {
                if (isInk(image, x, y)) {
                    rowMin = Math.min(rowMin, x);
                    rowMax = Math.max(rowMax, x);
                }
            }
            if (rowMax < 0) continue;
            if (top < 0 || y - lastInkRow > 3) {
                if (top >= 0) bands.add(new BandRows(top, bottom, minX, maxX));
                top = y;
                minX = Integer.MAX_VALUE;
                maxX = -1;
            }
            bottom = y;
            lastInkRow = y;
            minX = Math.min(minX, rowMin);
            maxX = Math.max(maxX, rowMax);
        }
        if (top >= 0) bands.add(new BandRows(top, bottom, minX, maxX));
        return bands;
    }

    private static boolean isInk(BufferedImage image, int x, int y) {
        int rgb = image.getRGB(x, y);
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return (r + g + b) / 3 < 128;
    }
}
