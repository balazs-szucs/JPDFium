package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

import stirling.software.jpdfium.doc.PdfDiff.ChangeType;
import stirling.software.jpdfium.doc.PdfDiff.DiffResult;
import stirling.software.jpdfium.doc.PdfDiff.TextChange;
import stirling.software.jpdfium.doc.PdfDiff.VisualChange;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure unit tests for {@link PdfDiff}; no native runtime is required. */
class PdfDiffTest {

    private static final String FIXTURE_DIR = "/synth/diff-lcs-memory-and-pixels/";

    @Test
    void identicalLinesProduceNoChanges() {
        String[] lines = {"alpha", "beta", "gamma"};
        assertTrue(PdfDiff.diffLines(lines, lines.clone(), 0).isEmpty());
        assertTrue(PdfDiff.diffLines(new String[0], new String[0], 0).isEmpty());
    }

    @Test
    void singleMiddleModificationInLargeDocumentIsFast() {
        String[] lines1 = new String[20_000];
        for (int i = 0; i < lines1.length; i++) {
            lines1[i] = "Line " + i;
        }
        String[] lines2 = lines1.clone();
        lines2[10_000] = "Line changed";

        assertTimeout(Duration.ofSeconds(5), () -> {
            List<TextChange> changes = PdfDiff.diffLines(lines1, lines2, 3);
            assertEquals(1, changes.size());
            TextChange change = changes.get(0);
            assertEquals(3, change.pageIndex());
            assertEquals(ChangeType.MODIFICATION, change.type());
            assertEquals("Line 10000", change.oldText());
            assertEquals("Line changed", change.newText());
        });
    }

    @Test
    void completelyDisjointLargeInputsUseBoundedFallback() {
        int count = 5_000;
        String[] lines1 = new String[count];
        String[] lines2 = new String[count];
        for (int i = 0; i < count; i++) {
            lines1[i] = "Old " + i;
            lines2[i] = "New " + i;
        }

        assertTimeout(Duration.ofSeconds(10), () -> {
            List<TextChange> changes = PdfDiff.diffLines(lines1, lines2, 1);
            assertEquals(count, changes.size());
            assertEquals(ChangeType.MODIFICATION, changes.get(0).type());
            assertEquals("Old 0", changes.get(0).oldText());
            assertEquals("New 0", changes.get(0).newText());
            assertEquals(ChangeType.MODIFICATION, changes.get(count - 1).type());
            assertEquals("Old 4999", changes.get(count - 1).oldText());
            assertEquals("New 4999", changes.get(count - 1).newText());
        });
    }

    @Test
    void adjacentDeletionAndInsertionMergeIntoModification() {
        String[] oldLines = {"a", "b", "c"};
        String[] newLines = {"a", "x", "c"};
        List<TextChange> changes = PdfDiff.diffLines(oldLines, newLines, 2);
        assertEquals(1, changes.size());
        assertEquals(ChangeType.MODIFICATION, changes.get(0).type());
        assertEquals("b", changes.get(0).oldText());
        assertEquals("x", changes.get(0).newText());
    }

    @Test
    void pureInsertionAndDeletionKeepTheirTypes() {
        List<TextChange> inserted = PdfDiff.diffLines(
                new String[]{"a", "b"}, new String[]{"a", "x", "b"}, 0);
        assertEquals(1, inserted.size());
        assertEquals(ChangeType.INSERTION, inserted.get(0).type());
        assertEquals("", inserted.get(0).oldText());
        assertEquals("x", inserted.get(0).newText());

        List<TextChange> deleted = PdfDiff.diffLines(
                new String[]{"a", "b"}, new String[]{"b"}, 0);
        assertEquals(1, deleted.size());
        assertEquals(ChangeType.DELETION, deleted.get(0).type());
        assertEquals("a", deleted.get(0).oldText());
        assertEquals("", deleted.get(0).newText());
    }

    @Test
    void diffPixelsIdenticalBuffersReturnNull() {
        int width = 4;
        int height = 3;
        byte[] pixels1 = filledBuffer(width, height, 10, 20, 30, 255);
        byte[] pixels2 = filledBuffer(width, height, 10, 20, 30, 255);
        assertNull(PdfDiff.diffPixels(pixels1, pixels2, width, height, 72, 0, 0));
    }

    @Test
    void diffPixelsSingleChangedPixelHasExpectedBoundsAndPercentage() {
        int width = 4;
        int height = 3;
        byte[] pixels1 = filledBuffer(width, height, 255, 255, 255, 255);
        byte[] pixels2 = filledBuffer(width, height, 255, 255, 255, 255);
        setPixel(pixels2, width, 1, 0, 0, 0, 0, 255);

        VisualChange change = PdfDiff.diffPixels(pixels1, pixels2, width, height, 72, 30, 5);
        assertNotNull(change);
        assertEquals(5, change.pageIndex());
        // Top-down row 0 converts to bottom-up PDF y = (height - 1 - row) * 1 pt.
        assertEquals(1.0f, change.boundingBox().x(), 1e-4f);
        assertEquals(2.0f, change.boundingBox().y(), 1e-4f);
        assertEquals(1.0f, change.boundingBox().width(), 1e-4f);
        assertEquals(1.0f, change.boundingBox().height(), 1e-4f);
        assertEquals(100.0f / 12.0f, change.diffPercentage(), 1e-4f);
    }

    @Test
    void diffPixelsIgnoresAlphaOnlyDifference() {
        int width = 2;
        int height = 2;
        byte[] pixels1 = filledBuffer(width, height, 12, 34, 56, 255);
        byte[] pixels2 = filledBuffer(width, height, 12, 34, 56, 0);
        assertNull(PdfDiff.diffPixels(pixels1, pixels2, width, height, 72, 0, 0));
    }

    @Test
    void diffPixelsThresholdBoundaryIsStrict() {
        int width = 2;
        int height = 1;
        byte[] base = filledBuffer(width, height, 0, 0, 0, 255);
        byte[] atThreshold = filledBuffer(width, height, 0, 0, 0, 255);
        setPixel(atThreshold, width, 0, 0, 0, 0, 30, 255);
        assertNull(PdfDiff.diffPixels(base, atThreshold, width, height, 72, 30, 0));

        byte[] aboveThreshold = filledBuffer(width, height, 0, 0, 0, 255);
        setPixel(aboveThreshold, width, 1, 0, 0, 31, 0, 255);
        VisualChange change = PdfDiff.diffPixels(
                base, aboveThreshold, width, height, 72, 30, 0);
        assertNotNull(change);
        assertEquals(1.0f, change.boundingBox().x(), 1e-4f);
        assertEquals(50.0f, change.diffPercentage(), 1e-4f);
    }

    @Test
    void invalidArgumentsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> PdfDiff.compare(null, null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDiff.compare(null, null, true, false, 0, 30));
        byte[] pixels = filledBuffer(1, 1, 0, 0, 0, 255);
        assertThrows(IllegalArgumentException.class,
                () -> PdfDiff.diffPixels(pixels, pixels, 1, 1, 0, 30, 0));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDiff.diffPixels(pixels, pixels, 1, 1, 72, -1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDiff.diffPixels(pixels, pixels, 1, 1, 72, 256, 0));
    }

    @Test
    void summaryFormatIsLocaleIndependent() {
        Locale previous = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG-u-nu-arab"));
            DiffResult result = new DiffResult(List.of(), List.of(), 3);
            assertEquals("3 pages compared, 0 text changes, 0 visual changes",
                    result.summary());
        } finally {
            Locale.setDefault(previous);
        }
    }

    @Test
    void synthFixtureIsValidAndSelfConsistent() throws IOException {
        byte[] pdf = readResourceBytes(FIXTURE_DIR + "input.pdf");
        String pdfText = new String(pdf, StandardCharsets.ISO_8859_1);
        assertTrue(pdfText.startsWith("%PDF-1.4"));
        assertTrue(pdfText.endsWith("%%EOF\n"));

        String expected = readResourceText(FIXTURE_DIR + "expected.txt");
        assertEquals("Hello World", expected.strip());
        String readme = readResourceText(FIXTURE_DIR + "README.txt");
        assertTrue(readme.contains("input.pdf"));
        assertTrue(readme.contains("expected.txt"));

        int startxrefIndex = pdfText.lastIndexOf("startxref");
        assertTrue(startxrefIndex > 0);
        String tail = pdfText.substring(startxrefIndex + "startxref".length()).stripLeading();
        int newline = tail.indexOf('\n');
        String offsetToken = (newline >= 0 ? tail.substring(0, newline) : tail).strip();
        int xrefOffset = Integer.parseInt(offsetToken);
        assertTrue(pdfText.startsWith("xref", xrefOffset));

        String xrefBody = pdfText.substring(xrefOffset);
        String[] lines = xrefBody.split("\n");
        assertEquals("xref", lines[0]);
        assertEquals("0 6", lines[1]);
        assertTrue(lines[2].startsWith("0000000000 65535 f"));
        for (int obj = 1; obj < 6; obj++) {
            String entry = lines[2 + obj];
            int objectOffset = Integer.parseInt(entry.substring(0, 10));
            assertTrue(pdfText.startsWith(obj + " 0 obj", objectOffset));
        }
    }

    private static byte[] filledBuffer(int width, int height, int r, int g, int b, int a) {
        byte[] pixels = new byte[width * height * 4];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                setPixel(pixels, width, x, y, r, g, b, a);
            }
        }
        return pixels;
    }

    private static void setPixel(byte[] pixels, int width, int x, int y,
                                 int r, int g, int b, int a) {
        int idx = (y * width + x) * 4;
        pixels[idx] = (byte) b;
        pixels[idx + 1] = (byte) g;
        pixels[idx + 2] = (byte) r;
        pixels[idx + 3] = (byte) a;
    }

    private static byte[] readResourceBytes(String path) throws IOException {
        try (InputStream in = PdfDiffTest.class.getResourceAsStream(path)) {
            assertNotNull(in, "missing resource " + path);
            return in.readAllBytes();
        }
    }

    private static String readResourceText(String path) throws IOException {
        return new String(readResourceBytes(path), StandardCharsets.UTF_8);
    }
}
