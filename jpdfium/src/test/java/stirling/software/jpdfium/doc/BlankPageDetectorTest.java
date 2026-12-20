package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit coverage for {@link BlankPageDetector}: stride handling, single-pass variance,
 * truncated buffers, threshold validation, and the synthetic fixture trio.
 */
class BlankPageDetectorTest {

    private static final String FIXTURE_DIR = "/synth/blank-page-stride-and-safety/";

    @Test
    void uniformWhiteImageIsUniformWithPackedAndPaddedStride() {
        int width = 10;
        int height = 7;
        int packedStride = width * 4;
        byte[] packed = new byte[packedStride * height];
        fillWhite(packed, width, height, packedStride);
        assertTrue(BlankPageDetector.isUniform(packed, width, height, packedStride, 0.01));

        int paddedStride = width * 4 + 12;
        byte[] padded = new byte[paddedStride * height];
        fillGarbagePadding(padded, width, height, paddedStride);
        fillWhite(padded, width, height, paddedStride);
        assertTrue(BlankPageDetector.isUniform(padded, width, height, paddedStride, 0.01),
                "padding bytes outside width * 4 must not affect uniformity");
    }

    @Test
    void halfBlackHalfWhiteWithPaddedStrideHasNormalizedVarianceOfQuarter() {
        int width = 10;
        int height = 10;
        int stride = width * 4 + 12;
        byte[] pixels = new byte[stride * height];
        fillGarbagePadding(pixels, width, height, stride);
        for (int y = 0; y < height; y++) {
            int value = y < height / 2 ? 0 : 255;
            for (int x = 0; x < width; x++) {
                setPixel(pixels, stride, x, y, value, value, value);
            }
        }

        assertFalse(BlankPageDetector.isUniform(pixels, width, height, stride, 0.25),
                "strict less-than comparison at the exact 0.25 variance");
        assertTrue(BlankPageDetector.isUniform(pixels, width, height, stride, 0.25 + 1e-9));
        assertTrue(BlankPageDetector.isUniform(pixels, width, height, stride, 0.250001));
    }

    @Test
    void singlePixelMarkIsDetectedWithLowThreshold() {
        int width = 20;
        int height = 20;
        int stride = width * 4 + 12;
        byte[] pixels = new byte[stride * height];
        fillGarbagePadding(pixels, width, height, stride);
        fillWhite(pixels, width, height, stride);
        assertTrue(BlankPageDetector.isUniform(pixels, width, height, stride, 0.0001));

        setPixel(pixels, stride, 7, 11, 0, 0, 0);
        assertFalse(BlankPageDetector.isUniform(pixels, width, height, stride, 0.0001),
                "one black pixel on 20x20 white has variance 0.00249");
        assertTrue(BlankPageDetector.isUniform(pixels, width, height, stride, 0.01),
                "default threshold still treats a single pixel mark as blank");
    }

    @Test
    void singlePassVarianceMatchesTwoPassReference() {
        for (int seed = 0; seed < 5; seed++) {
            int width = 13 + seed;
            int height = 9 + seed;
            int stride = width * 4 + 12;
            byte[] randomImage = new byte[stride * height];
            Random random = new Random(0x5EED + seed);
            random.nextBytes(randomImage);
            double randomRef = referenceVariance(randomImage, width, height, stride);
            assertMatchesReference(randomImage, width, height, stride, randomRef, "random " + seed);
        }

        int width = 17;
        int height = 11;
        int stride = width * 4 + 12;
        byte[] gradient = new byte[stride * height];
        fillGarbagePadding(gradient, width, height, stride);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int r = x * 255 / (width - 1);
                int g = y * 255 / (height - 1);
                int b = (x + y) * 255 / (width + height - 2);
                setPixel(gradient, stride, x, y, r, g, b);
            }
        }
        double gradientRef = referenceVariance(gradient, width, height, stride);
        assertMatchesReference(gradient, width, height, stride, gradientRef, "gradient");
    }

    @Test
    void invalidStrideTruncatedOrNullBufferReturnsFalse() {
        int width = 4;
        int height = 4;
        byte[] white = new byte[128];
        fillWhite(white, width, height, 16);

        assertFalse(BlankPageDetector.isUniform(white, width, height, width * 4 - 4, 0.01),
                "stride smaller than one row must be rejected");
        assertFalse(BlankPageDetector.isUniform(white, width, height, 0, 0.01));

        int stride = width * 4 + 12;
        int required = (height - 1) * stride + width * 4;
        byte[] truncated = new byte[required - 1];
        fillWhite(truncated, width, height - 1, stride);
        assertFalse(BlankPageDetector.isUniform(truncated, width, height, stride, 0.01),
                "buffer shorter than last row end must be rejected");
        assertFalse(BlankPageDetector.isUniform(new byte[width * 4], width, height, stride, 0.01));
        assertFalse(BlankPageDetector.isUniform(null, width, height, stride, 0.01));
        assertFalse(BlankPageDetector.isUniform(white, -1, height, width * 4, 0.01));
        assertFalse(BlankPageDetector.isUniform(white, width, -1, width * 4, 0.01));

        byte[] exact = new byte[required];
        fillGarbagePadding(exact, width, height, stride);
        fillWhite(exact, width, height, stride);
        assertTrue(BlankPageDetector.isUniform(exact, width, height, stride, 0.01));
        assertTrue(BlankPageDetector.isUniform(new byte[0], 0, 0, 0, 0.01));
    }

    @Test
    void invalidThresholdThrowsIllegalArgumentException() {
        byte[] white = new byte[16 * 4];
        fillWhite(white, 4, 4, 16);
        assertThrows(IllegalArgumentException.class,
                () -> BlankPageDetector.isUniform(white, 4, 4, 16, -0.001));
        assertThrows(IllegalArgumentException.class,
                () -> BlankPageDetector.isUniform(white, 4, 4, 16, Double.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> BlankPageDetector.isBlank(MemorySegment.NULL, 612f, 792f, -0.01));
        assertThrows(IllegalArgumentException.class,
                () -> BlankPageDetector.isBlank(MemorySegment.NULL, 612f, 792f, Double.NaN));
    }

    @Test
    void constantGrayColorHasZeroVariance() {
        int width = 9;
        int height = 5;
        int stride = width * 4 + 12;
        byte[] pixels = new byte[stride * height];
        fillGarbagePadding(pixels, width, height, stride);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                setPixel(pixels, stride, x, y, 128, 128, 128);
            }
        }
        assertTrue(BlankPageDetector.isUniform(pixels, width, height, stride, 1e-12));
    }

    @Test
    void syntheticFixtureTrioIsPresentAndPdfOffsetsAreExact() throws Exception {
        byte[] pdfBytes = readFixture("input.pdf");
        String expected = new String(readFixture("expected.txt"), StandardCharsets.UTF_8);
        String readme = new String(readFixture("README.txt"), StandardCharsets.UTF_8);
        assertFalse(expected.trim().isEmpty());
        assertFalse(readme.trim().isEmpty());
        assertTrue(readme.contains("input.pdf"));

        String pdf = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        assertTrue(pdf.startsWith("%PDF-1.4\n"));
        assertTrue(pdf.endsWith("%%EOF\n"));

        int startxref = pdf.lastIndexOf("startxref\n");
        assertTrue(startxref >= 0, "startxref marker must exist");
        int offsetStart = startxref + "startxref\n".length();
        int offsetEnd = pdf.indexOf('\n', offsetStart);
        int xrefOffset = Integer.parseInt(pdf.substring(offsetStart, offsetEnd).trim());
        assertEquals("xref", pdf.substring(xrefOffset, xrefOffset + 4),
                "startxref must point at the xref table");

        String[] lines = pdf.substring(xrefOffset, pdf.indexOf("trailer", xrefOffset)).split("\n");
        assertEquals("xref", lines[0]);
        assertEquals("0 7", lines[1].trim());
        for (int obj = 1; obj <= 6; obj++) {
            String entry = lines[2 + obj];
            assertTrue(entry.endsWith(" n ") || entry.endsWith(" n"), "entry must be in use");
            int objOffset = Integer.parseInt(entry.substring(0, 10));
            assertTrue(pdf.startsWith(obj + " 0 obj", objOffset),
                    "xref offset for object " + obj + " must point at its header");
        }
    }

    private static void assertMatchesReference(byte[] pixels, int width, int height, int stride,
                                               double reference, String label) {
        assertTrue(reference > 1e-6, label + " variance should be non-trivial");
        assertTrue(BlankPageDetector.isUniform(pixels, width, height, stride, reference + 1e-9),
                label + ": threshold just above two-pass variance must be uniform");
        assertFalse(BlankPageDetector.isUniform(pixels, width, height, stride, reference - 1e-9),
                label + ": threshold just below two-pass variance must not be uniform");
    }

    private static double referenceVariance(byte[] pixels, int width, int height, int stride) {
        int count = width * height;
        double[] sums = new double[3];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int px = y * stride + x * 4;
                sums[0] += pixels[px] & 0xFF;
                sums[1] += pixels[px + 1] & 0xFF;
                sums[2] += pixels[px + 2] & 0xFF;
            }
        }
        double[] varSums = new double[3];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int px = y * stride + x * 4;
                for (int c = 0; c < 3; c++) {
                    double diff = (pixels[px + c] & 0xFF) - sums[c] / count;
                    varSums[c] += diff * diff;
                }
            }
        }
        double total = 0.0;
        for (int c = 0; c < 3; c++) {
            total += varSums[c] / count;
        }
        return total / (3.0 * 255.0 * 255.0);
    }

    private static void fillWhite(byte[] pixels, int width, int height, int stride) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                setPixel(pixels, stride, x, y, 255, 255, 255);
            }
        }
    }

    private static void fillGarbagePadding(byte[] pixels, int width, int height, int stride) {
        for (int y = 0; y < height; y++) {
            for (int x = width * 4; x < stride; x++) {
                int index = y * stride + x;
                if (index < pixels.length) {
                    pixels[index] = (byte) ((x & 0x01) == 0 ? 0x00 : 0xFF);
                }
            }
        }
    }

    private static void setPixel(byte[] pixels, int stride, int x, int y, int r, int g, int b) {
        int px = y * stride + x * 4;
        pixels[px] = (byte) r;
        pixels[px + 1] = (byte) g;
        pixels[px + 2] = (byte) b;
        pixels[px + 3] = (byte) 0xFF;
    }

    private byte[] readFixture(String name) throws Exception {
        try (InputStream in = Objects.requireNonNull(
                getClass().getResourceAsStream(FIXTURE_DIR + name),
                "missing test fixture " + name)) {
            return in.readAllBytes();
        }
    }
}
