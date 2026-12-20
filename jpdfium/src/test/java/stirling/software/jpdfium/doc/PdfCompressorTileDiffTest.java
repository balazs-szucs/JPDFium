package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.awt.image.Raster;
import java.awt.image.SinglePixelPackedSampleModel;
import java.awt.image.WritableRaster;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for {@link PdfCompressor} tile pixel differencing. */
class PdfCompressorTileDiffTest {

    @Test
    void intArgbMatchesReferenceAndIgnoresAlphaOnlyDifferences() {
        BufferedImage a = randomImage(BufferedImage.TYPE_INT_ARGB, 130, 80, 11L);
        BufferedImage b = randomImage(BufferedImage.TYPE_INT_ARGB, 130, 80, 29L);
        assertMatchesReference(a, b);
        assertTrue(referenceMeanAbsDiff(a, b, 0, 0, 130, 80) > 0.0, "fixture must differ");

        BufferedImage c = new BufferedImage(37, 23, BufferedImage.TYPE_INT_ARGB);
        BufferedImage d = new BufferedImage(37, 23, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < c.getHeight(); y++) {
            for (int x = 0; x < c.getWidth(); x++) {
                int rgb = ((x * 7) ^ (y * 13)) & 0x00FFFFFF;
                c.setRGB(x, y, 0xFF000000 | rgb);
                d.setRGB(x, y, (((x + y) & 0xFF) << 24) | rgb);
            }
        }
        assertEquals(0.0, PdfCompressor.meanAbsDiff(c, d, 0, 0, 37, 23), 0.0,
                "alpha-only differences must contribute zero");
        assertEquals(0.0, PdfCompressor.worstTileMeanAbsDiff(c, d), 0.0);
    }

    @Test
    void intRgbMatchesReference() {
        BufferedImage a = randomImage(BufferedImage.TYPE_INT_RGB, 75, 69, 101L);
        BufferedImage b = randomImage(BufferedImage.TYPE_INT_RGB, 75, 69, 202L);
        assertMatchesReference(a, b);
        assertTrue(referenceMeanAbsDiff(a, b, 0, 0, 75, 69) > 0.0, "fixture must differ");
    }

    @Test
    void subimagesUseTranslatedOffsetAndParentStride() {
        BufferedImage parentA = randomImage(BufferedImage.TYPE_INT_ARGB, 96, 70, 7L);
        BufferedImage parentB = randomImage(BufferedImage.TYPE_INT_ARGB, 96, 70, 19L);
        BufferedImage a = parentA.getSubimage(11, 7, 53, 41);
        BufferedImage b = parentB.getSubimage(4, 3, 53, 41);
        var sm = a.getRaster().getSampleModel();
        assertNotEquals(53, ((SinglePixelPackedSampleModel) sm).getScanlineStride(),
                "subimage must keep the parent scanline stride");
        assertNotEquals(0, a.getRaster().getSampleModelTranslateX(), "subimage x translation");
        assertNotEquals(0, a.getRaster().getSampleModelTranslateY(), "subimage y translation");

        assertEquals(
                referenceMeanAbsDiff(a, b, 5, 4, 17, 13),
                PdfCompressor.meanAbsDiff(a, b, 5, 4, 17, 13),
                0.0,
                "subimage tile diff");
        assertEquals(
                referenceWorstTileMeanAbsDiff(a, b),
                PdfCompressor.worstTileMeanAbsDiff(a, b),
                0.0,
                "subimage worst tile diff");
    }

    @Test
    void dataBufferOffsetIsRespected() {
        BufferedImage a = offsetImage(31, 17, 5, 31L);
        BufferedImage b = offsetImage(31, 17, 13, 47L);
        assertEquals(
                referenceMeanAbsDiff(a, b, 0, 0, 31, 17),
                PdfCompressor.meanAbsDiff(a, b, 0, 0, 31, 17),
                0.0,
                "non-zero data buffer offset");
        assertEquals(
                referenceWorstTileMeanAbsDiff(a, b),
                PdfCompressor.worstTileMeanAbsDiff(a, b),
                0.0,
                "non-zero data buffer offset worst tile");
    }

    @Test
    void byteBgrFallbackMatchesReference() {
        BufferedImage a = randomImage(BufferedImage.TYPE_3BYTE_BGR, 68, 52, 5L);
        BufferedImage b = randomImage(BufferedImage.TYPE_INT_ARGB, 68, 52, 6L);
        assertEquals(
                referenceMeanAbsDiff(a, b, 0, 0, 68, 52),
                PdfCompressor.meanAbsDiff(a, b, 0, 0, 68, 52),
                0.0,
                "3BYTE_BGR fallback diff");
        assertEquals(
                referenceWorstTileMeanAbsDiff(a, b),
                PdfCompressor.worstTileMeanAbsDiff(a, b),
                0.0,
                "3BYTE_BGR fallback worst tile diff");
    }

    @Test
    void nullOrMismatchedImagesReturnInfinity() {
        BufferedImage img = randomImage(BufferedImage.TYPE_INT_ARGB, 20, 20, 3L);
        BufferedImage other = randomImage(BufferedImage.TYPE_INT_ARGB, 21, 20, 4L);
        assertEquals(Double.POSITIVE_INFINITY, PdfCompressor.worstTileMeanAbsDiff(null, img));
        assertEquals(Double.POSITIVE_INFINITY, PdfCompressor.worstTileMeanAbsDiff(img, null));
        assertEquals(Double.POSITIVE_INFINITY, PdfCompressor.worstTileMeanAbsDiff(img, other));
    }

    @Test
    void zeroSizedTilesReturnZero() {
        BufferedImage a = randomImage(BufferedImage.TYPE_INT_ARGB, 20, 20, 8L);
        BufferedImage b = randomImage(BufferedImage.TYPE_INT_ARGB, 20, 20, 9L);
        assertEquals(0.0, PdfCompressor.meanAbsDiff(a, b, 0, 0, 0, 5), 0.0);
        assertEquals(0.0, PdfCompressor.meanAbsDiff(a, b, 0, 0, 5, 0), 0.0);
        assertEquals(0.0, PdfCompressor.meanAbsDiff(a, b, 0, 0, 0, 0), 0.0);
        assertEquals(0.0, PdfCompressor.meanAbsDiff(a, b, 0, 0, -1, 5), 0.0);
    }

    @Test
    void syntheticPdfFixtureIsValid() throws IOException {
        String base = "/synth/thumbnails-and-compressor-bulk-pixels/";
        byte[] pdfBytes = resource(base + "input.pdf");
        String pdf = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        assertTrue(pdf.startsWith("%PDF-1.4\n"), "PDF header");
        assertTrue(pdf.endsWith("%%EOF\n"), "PDF trailer");

        String tail = pdf.substring(pdf.indexOf("startxref") + "startxref".length()).strip();
        int newline = tail.indexOf('\n');
        int startxref = Integer.parseInt((newline >= 0 ? tail.substring(0, newline) : tail).trim());
        assertEquals("xref", pdf.substring(startxref, startxref + 4), "startxref target");

        int pos = startxref + 4;
        while (pdf.charAt(pos) == '\n' || pdf.charAt(pos) == '\r') {
            pos++;
        }
        int headerEnd = pdf.indexOf('\n', pos);
        String header = pdf.substring(pos, headerEnd).trim();
        int size = Integer.parseInt(header.substring(header.indexOf(' ') + 1).trim());
        assertEquals(6, size, "xref entry count including object 0");

        int entries = headerEnd + 1;
        for (int id = 0; id < size; id++) {
            String line = pdf.substring(entries + id * 20, entries + id * 20 + 18);
            int offset = Integer.parseInt(line.substring(0, 10).trim());
            char kind = line.charAt(17);
            if (id == 0) {
                assertEquals('f', kind, "free entry");
                assertEquals(0, offset, "free entry offset");
            } else {
                assertEquals('n', kind, "in-use entry " + id);
                assertTrue(pdf.startsWith(id + " 0 obj", offset),
                        "xref entry " + id + " must point at object header");
            }
        }

        String expected = new String(resource(base + "expected.txt"), StandardCharsets.UTF_8);
        String readme = new String(resource(base + "README.txt"), StandardCharsets.UTF_8);
        assertTrue(expected.contains("FFFF0000"), "expected pixel listing");
        assertTrue(readme.contains("input.pdf"), "readme inspection instructions");
    }

    private static void assertMatchesReference(BufferedImage a, BufferedImage b) {
        int w = a.getWidth();
        int h = a.getHeight();
        assertEquals(
                referenceMeanAbsDiff(a, b, 0, 0, w, h),
                PdfCompressor.meanAbsDiff(a, b, 0, 0, w, h),
                0.0,
                "full-image mean abs diff");
        assertEquals(
                referenceWorstTileMeanAbsDiff(a, b),
                PdfCompressor.worstTileMeanAbsDiff(a, b),
                0.0,
                "worst tile mean abs diff");
        int tileW = Math.min(23, w);
        int tileH = Math.min(19, h);
        assertEquals(
                referenceMeanAbsDiff(a, b, 7, 9, tileW, tileH),
                PdfCompressor.meanAbsDiff(a, b, 7, 9, tileW, tileH),
                0.0,
                "partial tile mean abs diff");
    }

    private static double referenceMeanAbsDiff(
            BufferedImage a, BufferedImage b, int x0, int y0, int tw, int th) {
        long sum = 0;
        long count = 0;
        for (int y = y0; y < y0 + th; y++) {
            for (int x = x0; x < x0 + tw; x++) {
                int pa = a.getRGB(x, y);
                int pb = b.getRGB(x, y);
                sum += Math.abs(((pa >> 16) & 0xFF) - ((pb >> 16) & 0xFF));
                sum += Math.abs(((pa >> 8) & 0xFF) - ((pb >> 8) & 0xFF));
                sum += Math.abs((pa & 0xFF) - (pb & 0xFF));
                count += 3;
            }
        }
        return count == 0 ? 0.0 : (double) sum / count;
    }

    private static double referenceWorstTileMeanAbsDiff(BufferedImage a, BufferedImage b) {
        if (a == null || b == null) {
            return Double.POSITIVE_INFINITY;
        }
        if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
            return Double.POSITIVE_INFINITY;
        }
        int w = a.getWidth();
        int h = a.getHeight();
        int tile = Math.max(16, Math.min(64, Math.min(w, h)));
        double worst = 0.0;
        for (int ty = 0; ty < h; ty += tile) {
            int th = Math.min(tile, h - ty);
            for (int tx = 0; tx < w; tx += tile) {
                int tw = Math.min(tile, w - tx);
                double d = referenceMeanAbsDiff(a, b, tx, ty, tw, th);
                if (d > worst) {
                    worst = d;
                }
            }
        }
        return worst;
    }

    private static BufferedImage randomImage(int type, int w, int h, long seed) {
        BufferedImage img = new BufferedImage(w, h, type);
        Random random = new Random(seed);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, random.nextInt());
            }
        }
        return img;
    }

    private static BufferedImage offsetImage(int w, int h, int offset, long seed) {
        BufferedImage template = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        int[] backing = new int[offset + w * h + 11];
        Arrays.fill(backing, 0x7F00DEAD);
        Random random = new Random(seed);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                backing[offset + y * w + x] = random.nextInt();
            }
        }
        DataBufferInt buffer = new DataBufferInt(backing, w * h, offset);
        WritableRaster raster = Raster.createPackedRaster(
                buffer, w, h, w,
                new int[] {0x00FF0000, 0x0000FF00, 0x000000FF, 0xFF000000},
                new Point(0, 0));
        return new BufferedImage(template.getColorModel(), raster, false, null);
    }

    private static byte[] resource(String name) throws IOException {
        InputStream stream = PdfCompressorTileDiffTest.class.getResourceAsStream(name);
        assertNotNull(stream, "missing test resource " + name);
        try (InputStream in = stream) {
            return in.readAllBytes();
        }
    }
}
