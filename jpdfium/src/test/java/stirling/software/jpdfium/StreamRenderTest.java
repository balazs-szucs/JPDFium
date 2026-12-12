package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.model.ColorType;

/** Regression tests for one-page-at-a-time rendering (ghfeat-perf):
 *  streamed output must match the list-retaining output pixel for pixel. */
class StreamRenderTest {

    private static final Path MULTI_PDF = Path.of("src/test/resources/pdfs/general/irs_f1040.pdf");

    private static void assertPixelEqual(BufferedImage a, BufferedImage b, String what) {
        assertEquals(a.getWidth(), b.getWidth(), what + " width");
        assertEquals(a.getHeight(), b.getHeight(), what + " height");
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                assertEquals(a.getRGB(x, y), b.getRGB(x, y), what + " pixel " + x + "," + y);
            }
        }
    }

    @Test
    void combinedIterableMatchesListCombined() {
        try (PdfDocument doc = PdfDocument.open(MULTI_PDF)) {
            PdfRenderer renderer = doc.renderer();
            List<Integer> indices = List.of(0, 1, -1, 99_999, 1);
            BufferedImage streamed = renderer.renderCombinedImage(indices, 72, ColorType.RGB);
            BufferedImage expected = PdfImageIO.combineVertically(
                    renderer.renderImages(indices, 72, ColorType.RGB), ColorType.RGB, false);
            assertPixelEqual(streamed, expected, "combined");
        }
    }

    @Test
    void forEachRenderedImageVisitsPagesInOrderWithoutRetaining() {
        try (PdfDocument doc = PdfDocument.open(MULTI_PDF)) {
            PdfRenderer renderer = doc.renderer();
            List<Integer> seenIdx = new ArrayList<>();
            List<BufferedImage> seen = new ArrayList<>();
            renderer.forEachRenderedImage(List.of(1, 0, 42_000), 72, ColorType.RGB,
                    (index, image) -> {
                        seenIdx.add(index);
                        seen.add(image);
                    });
            assertEquals(List.of(1, 0), seenIdx);
            assertEquals(2, seen.size());
            assertPixelEqual(seen.get(0), renderer.renderImageWithDPI(1, 72, ColorType.RGB), "page1");
            assertPixelEqual(seen.get(1), renderer.renderImageWithDPI(0, 72, ColorType.RGB), "page0");
        }
    }

    @Test
    void multiPageTiffStreamsSameFrames(@TempDir Path tempDir) throws Exception {
        try (PdfDocument doc = PdfDocument.open(MULTI_PDF)) {
            PdfRenderer renderer = doc.renderer();
            Path tiff = tempDir.resolve("streamed.tiff");
            renderer.renderToMultiPageTiff(tiff, 72);
            assertTrue(Files.size(tiff) > 0);
            List<BufferedImage> frames = PdfImageIO.readAllFrames(tiff);
            assertEquals(doc.pageCount(), frames.size());
            for (int p = 0; p < frames.size(); p++) {
                assertPixelEqual(frames.get(p), renderer.renderImageWithDPI(p, 72, ColorType.RGB),
                        "tiff frame " + p);
            }
            // Stream overload produces the same frames.
            Path tiff2 = tempDir.resolve("streamed2.tiff");
            try (var out = Files.newOutputStream(tiff2)) {
                renderer.renderToMultiPageTiff(out, 72, ColorType.RGB);
            }
            List<BufferedImage> frames2 = PdfImageIO.readAllFrames(tiff2);
            assertEquals(frames.size(), frames2.size());
            for (int p = 0; p < frames.size(); p++) {
                assertPixelEqual(frames2.get(p), frames.get(p), "tiff stream frame " + p);
            }
        }
    }

    @Test
    void forEachRenderedImageRejectsBadDpi() {
        try (PdfDocument doc = PdfDocument.open(MULTI_PDF)) {
            PdfRenderer renderer = doc.renderer();
            try {
                renderer.forEachRenderedImage(0, ColorType.RGB, (i, img) -> {});
                throw new AssertionError("expected IllegalArgumentException");
            } catch (IllegalArgumentException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }
}
