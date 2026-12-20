package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.TestResources;

class PdfDuplicateDetectorTest {

    private static final String FIXTURE_DIR = "/synth/duplicate-detector-bugs-and-dhash/";

    @Test
    void uniquePagesCountsRemovedDuplicatesOnly() {
        long a = 0x1111L;
        long b = 0x2222L;
        long c = 0x4444L;

        var pair = cluster(new long[] {a, a, b}, new boolean[] {true, true, true}, 0);
        assertEquals(1, pair.groups().size());
        assertEquals(List.of(0, 1), pair.groups().get(0).pages());
        assertEquals(0, pair.groups().get(0).hammingDistance());
        assertEquals(2, pair.uniquePages());
        assertEquals(3, pair.totalPages());

        var triple = cluster(new long[] {a, a, a}, new boolean[] {true, true, true}, 0);
        assertEquals(1, triple.groups().size());
        assertEquals(List.of(0, 1, 2), triple.groups().get(0).pages());
        assertEquals(1, triple.uniquePages());
        assertEquals(3, triple.totalPages());

        var distinct = cluster(new long[] {a, b, c}, new boolean[] {true, true, true}, 0);
        assertTrue(distinct.groups().isEmpty());
        assertEquals(3, distinct.uniquePages());
        assertEquals(3, distinct.totalPages());

        var twoPairs = cluster(new long[] {a, a, b, b}, new boolean[] {true, true, true, true}, 0);
        assertEquals(2, twoPairs.groups().size());
        assertEquals(List.of(0, 1), twoPairs.groups().get(0).pages());
        assertEquals(List.of(2, 3), twoPairs.groups().get(1).pages());
        assertEquals(2, twoPairs.uniquePages());
        assertEquals(4, twoPairs.totalPages());

        var empty = cluster(new long[0], new boolean[0], 0);
        assertTrue(empty.groups().isEmpty());
        assertEquals(0, empty.uniquePages());
        assertEquals(0, empty.totalPages());
    }

    @Test
    void failedPagesNeverGroupWithEachOtherOrBlankPages() {
        var mixed = cluster(
                new long[] {0L, 0L, 0L, 0L},
                new boolean[] {true, false, false, true},
                0);
        assertEquals(1, mixed.groups().size());
        assertEquals(List.of(0, 3), mixed.groups().get(0).pages());
        assertEquals(0, mixed.groups().get(0).hammingDistance());
        assertEquals(3, mixed.uniquePages());
        assertEquals(4, mixed.totalPages());

        var allFailed = cluster(
                new long[] {0L, 0L, 0L},
                new boolean[] {false, false, false},
                5);
        assertTrue(allFailed.groups().isEmpty());
        assertEquals(3, allFailed.uniquePages());
        assertEquals(3, allFailed.totalPages());

        var leadingFailure = cluster(
                new long[] {0L, 0L, 0L},
                new boolean[] {false, true, true},
                0);
        assertEquals(1, leadingFailure.groups().size());
        assertEquals(List.of(1, 2), leadingFailure.groups().get(0).pages());
        assertEquals(2, leadingFailure.uniquePages());
        assertEquals(3, leadingFailure.totalPages());
    }

    @Test
    void rejectsNullDocumentAndNegativeThreshold() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.detect(null, -1));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.detect(null, -1, PdfDuplicateDetector.HashAlgorithm.AHASH));
        assertThrows(IllegalArgumentException.class,
                () -> cluster(new long[0], new boolean[0], -1));
        assertThrows(NullPointerException.class, () -> PdfDuplicateDetector.detect(null));
        assertThrows(NullPointerException.class, () -> PdfDuplicateDetector.detect(null, 0));
        assertThrows(NullPointerException.class,
                () -> PdfDuplicateDetector.detect(null, 0, PdfDuplicateDetector.HashAlgorithm.DHASH));
        assertThrows(NullPointerException.class,
                () -> PdfDuplicateDetector.detect(null, 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> cluster(new long[1], new boolean[2], 0));
        assertThrows(NullPointerException.class,
                () -> cluster(null, new boolean[0], 0));
        assertThrows(NullPointerException.class,
                () -> cluster(new long[0], null, 0));
    }

    @Test
    void averageHashMatchesExpectedBitsForGradientAndInverse() {
        int width = 8;
        int height = 8;
        int stride = width * 4;
        byte[] increasing = bgrx(width, height, stride, 0, (x, y) -> x * 32);
        byte[] decreasing = bgrx(width, height, stride, 0, (x, y) -> (7 - x) * 32);

        long hash = PdfDuplicateDetector.averageHashFromBgrx(increasing, width, height, stride);
        long inverse = PdfDuplicateDetector.averageHashFromBgrx(decreasing, width, height, stride);

        assertEquals(0xF0F0F0F0F0F0F0F0L, hash);
        assertEquals(0x0F0F0F0F0F0F0F0FL, inverse);
        assertEquals(~hash, inverse);
        assertEquals(64, Long.bitCount(hash ^ inverse));
    }

    @Test
    void differenceHashMatchesExpectedBitsForGradientAndInverse() {
        int width = 9;
        int height = 8;
        int stride = width * 4;
        byte[] increasing = bgrx(width, height, stride, 0, (x, y) -> x * 28);
        byte[] decreasing = bgrx(width, height, stride, 0, (x, y) -> (8 - x) * 28);

        long hash = PdfDuplicateDetector.differenceHashFromBgrx(increasing, width, height, stride);
        long inverse = PdfDuplicateDetector.differenceHashFromBgrx(decreasing, width, height, stride);

        assertEquals(0L, hash);
        assertEquals(-1L, inverse);
        assertEquals(~hash, inverse);
        assertEquals(64, Long.bitCount(hash ^ inverse));
    }

    @Test
    void hashesAreDeterministicAndAgreeOnIdenticalImages() {
        int width = 9;
        int height = 8;
        int stride = width * 4;
        IntBinaryOperator pattern = (x, y) -> (x * 17 + y * 11) % 160;
        byte[] image = bgrx(width, height, stride, 0, pattern);
        byte[] copy = bgrx(width, height, stride, 0, pattern);
        byte[] brighter = bgrx(width, height, stride, 0, (x, y) -> pattern.applyAsInt(x, y) + 90);

        assertEquals(PdfDuplicateDetector.averageHashFromBgrx(image, width, height, stride),
                PdfDuplicateDetector.averageHashFromBgrx(copy, width, height, stride));
        assertEquals(PdfDuplicateDetector.differenceHashFromBgrx(image, width, height, stride),
                PdfDuplicateDetector.differenceHashFromBgrx(copy, width, height, stride));
        assertEquals(PdfDuplicateDetector.differenceHashFromBgrx(image, width, height, stride),
                PdfDuplicateDetector.differenceHashFromBgrx(brighter, width, height, stride));

        byte[] inverted = bgrx(width, height, stride, 0,
                (x, y) -> 255 - pattern.applyAsInt(x, y));
        assertNotEquals(PdfDuplicateDetector.averageHashFromBgrx(image, width, height, stride),
                PdfDuplicateDetector.averageHashFromBgrx(inverted, width, height, stride));
        assertNotEquals(PdfDuplicateDetector.differenceHashFromBgrx(image, width, height, stride),
                PdfDuplicateDetector.differenceHashFromBgrx(inverted, width, height, stride));
    }

    @Test
    void stridedBuffersIgnoreRowPadding() {
        int width = 9;
        int height = 8;
        int packedStride = width * 4;
        int paddedStride = packedStride + 12;
        IntBinaryOperator pattern = (x, y) -> (x * 23 + y * 17) % 256;
        byte[] packed = bgrx(width, height, packedStride, 0, pattern);
        byte[] padded = bgrx(width, height, paddedStride, 0xA5, pattern);

        assertEquals(
                PdfDuplicateDetector.averageHashFromBgrx(packed, width, height, packedStride),
                PdfDuplicateDetector.averageHashFromBgrx(padded, width, height, paddedStride));
        assertEquals(
                PdfDuplicateDetector.differenceHashFromBgrx(packed, width, height, packedStride),
                PdfDuplicateDetector.differenceHashFromBgrx(padded, width, height, paddedStride));
    }

    @Test
    void hashHelpersHandleTinyAndInvalidBuffersSafely() {
        byte[] tiny = {0x10, 0x20, 0x30, 0x7F};
        assertEquals(-1L, PdfDuplicateDetector.averageHashFromBgrx(tiny, 1, 1, 4));
        assertEquals(0L, PdfDuplicateDetector.differenceHashFromBgrx(tiny, 1, 1, 4));

        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.averageHashFromBgrx(tiny, 2, 1, 4));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.averageHashFromBgrx(new byte[31], 8, 8, 32));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.averageHashFromBgrx(new byte[8], 1, 2, 8));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.differenceHashFromBgrx(new byte[8], 0, 1, 4));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.differenceHashFromBgrx(new byte[8], 1, 0, 4));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDuplicateDetector.averageHashFromBgrx(new byte[8], 1, 1, -4));
        assertThrows(NullPointerException.class,
                () -> PdfDuplicateDetector.averageHashFromBgrx(null, 1, 1, 4));
        assertThrows(NullPointerException.class,
                () -> PdfDuplicateDetector.differenceHashFromBgrx(null, 1, 1, 4));
    }

    @Test
    void hammingThresholdIsInclusiveAtBoundary() {
        long[] hashes = {0L, 0b111L};
        boolean[] valid = {true, true};

        var matching = cluster(hashes, valid, 3);
        assertEquals(1, matching.groups().size());
        assertEquals(List.of(0, 1), matching.groups().get(0).pages());
        assertEquals(3, matching.groups().get(0).hammingDistance());
        assertEquals(1, matching.uniquePages());
        assertEquals(2, matching.totalPages());

        var below = cluster(hashes, valid, 2);
        assertTrue(below.groups().isEmpty());
        assertEquals(2, below.uniquePages());
        assertEquals(2, below.totalPages());

        var exact = cluster(new long[] {0L, 0L}, new boolean[] {true, true}, 0);
        assertEquals(1, exact.groups().size());
        assertEquals(0, exact.groups().get(0).hammingDistance());
        assertEquals(1, exact.uniquePages());
    }

    @Test
    void clusterDistanceReportsMinimumDistanceToSeed() {
        long[] hashes = {0L, 0b11L, 0b1111L};
        boolean[] valid = {true, true, true};

        var result = cluster(hashes, valid, 4);
        assertEquals(1, result.groups().size());
        assertEquals(List.of(0, 1, 2), result.groups().get(0).pages());
        assertEquals(2, result.groups().get(0).hammingDistance());
        assertEquals(1, result.uniquePages());
        assertEquals(3, result.totalPages());
    }

    @Test
    void syntheticFixtureIsValidAndMatchesExpectedReport() throws Exception {
        byte[] pdfBytes = TestResources.read(
                PdfDuplicateDetectorTest.class, FIXTURE_DIR + "input.pdf");
        String pdf = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        assertTrue(pdf.startsWith("%PDF-1."));
        assertTrue(pdf.endsWith("%%EOF\n"));

        int startxref = pdf.lastIndexOf("startxref");
        assertTrue(startxref > 0);
        int xrefOffset = readOffsetAfter(pdf, startxref + "startxref".length());
        assertTrue(xrefOffset > 0 && xrefOffset < pdfBytes.length);
        assertTrue(pdf.startsWith("xref", xrefOffset));

        String[] xrefLines = pdf.substring(xrefOffset).split("\n");
        assertEquals("xref", xrefLines[0]);
        assertEquals("0 9", xrefLines[1]);
        int[] offsets = new int[9];
        for (int i = 0; i < 9; i++) {
            String entry = xrefLines[2 + i];
            assertEquals(19, entry.length());
            assertEquals(' ', entry.charAt(10));
            assertEquals(' ', entry.charAt(18));
            if (i == 0) {
                assertEquals('f', entry.charAt(17));
                assertEquals(0, Integer.parseInt(entry.substring(0, 10)));
            } else {
                assertEquals('n', entry.charAt(17));
                offsets[i] = Integer.parseInt(entry.substring(0, 10));
                assertTrue(pdf.startsWith(i + " 0 obj", offsets[i]));
            }
        }

        String pages = objectBody(pdf, offsets[2]);
        assertTrue(pages.contains("/Count 3"));
        assertTrue(pages.contains("/Kids [3 0 R 5 0 R 7 0 R]"));
        assertTrue(objectBody(pdf, offsets[3]).contains("/Contents 4 0 R"));
        assertTrue(objectBody(pdf, offsets[5]).contains("/Contents 6 0 R"));
        assertTrue(objectBody(pdf, offsets[7]).contains("/Contents 8 0 R"));

        String page0Stream = streamBody(objectBody(pdf, offsets[4]));
        String page1Stream = streamBody(objectBody(pdf, offsets[6]));
        String page2Stream = streamBody(objectBody(pdf, offsets[8]));
        assertEquals(page0Stream, page2Stream);
        assertNotEquals(page0Stream, page1Stream);

        String expected = new String(TestResources.read(
                PdfDuplicateDetectorTest.class, FIXTURE_DIR + "expected.txt"),
                StandardCharsets.UTF_8);
        assertTrue(expected.contains("totalPages=3\n"));
        assertTrue(expected.contains("uniquePages=2\n"));
        assertTrue(expected.contains("groups=1\n"));
        assertTrue(expected.contains("group0.pages=0,2\n"));
        assertTrue(expected.contains("group0.distance=0\n"));

        String readme = new String(TestResources.read(
                PdfDuplicateDetectorTest.class, FIXTURE_DIR + "README.txt"),
                StandardCharsets.UTF_8);
        assertTrue(readme.contains("input.pdf"));
        assertTrue(readme.contains("Pages 0 and 2 share the same content stream"));
    }

    private static PdfDuplicateDetector.DetectionResult cluster(
            long[] hashes, boolean[] valid, int threshold) {
        return PdfDuplicateDetector.clusterHashes(hashes, valid, threshold);
    }

    private static byte[] bgrx(int width, int height, int stride, int padding,
                               IntBinaryOperator luminanceAt) {
        byte[] buf = new byte[stride * height];
        Arrays.fill(buf, (byte) padding);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int value = luminanceAt.applyAsInt(x, y) & 0xFF;
                int offset = y * stride + x * 4;
                buf[offset] = (byte) value;
                buf[offset + 1] = (byte) value;
                buf[offset + 2] = (byte) value;
                buf[offset + 3] = (byte) 0xFF;
            }
        }
        return buf;
    }

    private static int readOffsetAfter(String text, int from) {
        int pos = from;
        while (pos < text.length() && Character.isWhitespace(text.charAt(pos))) {
            pos++;
        }
        int start = pos;
        while (pos < text.length() && Character.isDigit(text.charAt(pos))) {
            pos++;
        }
        assertTrue(pos > start, "expected an integer offset");
        return Integer.parseInt(text.substring(start, pos));
    }

    private static String objectBody(String pdf, int offset) {
        int end = pdf.indexOf("endobj", offset);
        assertTrue(end > offset, "missing endobj at offset " + offset);
        return pdf.substring(offset, end);
    }

    private static String streamBody(String objectBody) {
        int start = objectBody.indexOf("stream\n");
        int end = objectBody.indexOf("endstream", start);
        assertTrue(start >= 0 && end > start, "missing stream body");
        return objectBody.substring(start + "stream\n".length(), end);
    }
}
