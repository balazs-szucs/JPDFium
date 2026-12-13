package stirling.software.jpdfium;

import java.awt.image.BufferedImage;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.model.ColorType;
import stirling.software.jpdfium.model.Rect;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Repeated-render cache: pixel equality and native-render counts, caller
 * mutation safety, mutation invalidation, and the byte bound. No
 * wall-clock assertions; counts come from the cache stats.
 */
class RenderCacheTest {

    @Test
    void repeatRenderIsPixelIdenticalWithOneNativeRender() throws Exception {
        byte[] pdf = SyntheticPdfFactory.createDiverse(2);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            BufferedImage first = new PdfRenderer(doc).renderImageWithDPI(0, 150);
            int[] expected = pixels(first);

            // A fresh PdfRenderer instance must still hit the per-document cache.
            for (int i = 0; i < 4; i++) {
                BufferedImage again = new PdfRenderer(doc).renderImageWithDPI(0, 150);
                assertNotSame(first, again);
                assertArrayEquals(expected, pixels(again), "repeat render " + i + " differs");
            }
            // Same for the direct PdfPage entry point (same underlying path/flags).
            try (PdfPage page = doc.page(0)) {
                assertArrayEquals(expected, pixels(page.renderImage(150, false)));
                assertArrayEquals(expected, pixels(page.renderImage(150, false)));
            }

            RenderCache.Stats stats = doc.renderCacheStats();
            assertEquals(1, stats.misses(), "only the first render may run natively: " + stats);
            assertEquals(6, stats.hits(), stats.toString());
            assertEquals(1, stats.entries(), stats.toString());
            assertEquals(RenderCache.chargeBytes(first), stats.bytes(), stats.toString());
        }
    }

    @Test
    void callerMutationNeverPoisonsCachedMaster() throws Exception {
        byte[] pdf = SyntheticPdfFactory.createDiverse(1);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PdfRenderer renderer = new PdfRenderer(doc);
            BufferedImage first = renderer.renderImageWithDPI(0, 100);
            int[] expected = pixels(first);

            // Mutate the image handed out by the miss render.
            fillBlack(first);
            BufferedImage second = renderer.renderImageWithDPI(0, 100);
            assertArrayEquals(expected, pixels(second), "mutating the miss result poisoned the cache");

            // Mutate a cache-hit copy, including the byte-backed GRAY path.
            fillBlack(second);
            BufferedImage gray = renderer.renderImageWithDPI(0, 100, ColorType.GRAY);
            int[] expectedGray = pixels(gray);
            long grayBytes = RenderCache.chargeBytes(gray);
            fillBlack(gray);
            BufferedImage grayAgain = renderer.renderImageWithDPI(0, 100, ColorType.GRAY);
            assertEquals(BufferedImage.TYPE_BYTE_GRAY, grayAgain.getType());
            assertArrayEquals(expectedGray, pixels(grayAgain), "mutating a hit copy poisoned the cache");
            assertEquals(grayBytes, RenderCache.chargeBytes(grayAgain));

            RenderCache.Stats stats = doc.renderCacheStats();
            assertEquals(2, stats.misses(), "RGB + GRAY first renders only: " + stats);
            assertEquals(2, stats.hits(), stats.toString());
        }
    }

    @Test
    void distinctOptionsRenderSeparatelyAndThenHit() throws Exception {
        byte[] pdf = SyntheticPdfFactory.createDiverse(1);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PdfRenderer renderer = new PdfRenderer(doc);
            BufferedImage rgb = renderer.renderImageWithDPI(0, 100, ColorType.RGB);
            BufferedImage argb = renderer.renderImageWithDPI(0, 100, ColorType.ARGB);
            BufferedImage otherDpi = renderer.renderImageWithDPI(0, 72, ColorType.RGB);
            assertTrue(argb.getColorModel().hasAlpha());
            assertNotEquals(rgb.getWidth(), otherDpi.getWidth());

            assertArrayEquals(pixels(rgb), pixels(renderer.renderImageWithDPI(0, 100, ColorType.RGB)));
            assertArrayEquals(pixels(argb), pixels(renderer.renderImageWithDPI(0, 100, ColorType.ARGB)));
            assertArrayEquals(pixels(otherDpi), pixels(renderer.renderImageWithDPI(0, 72, ColorType.RGB)));

            RenderCache.Stats stats = doc.renderCacheStats();
            assertEquals(3, stats.misses(), stats.toString());
            assertEquals(3, stats.hits(), stats.toString());
            assertEquals(3, stats.entries(), stats.toString());
        }
    }

    @Test
    void pageMutationInvalidatesCache() throws Exception {
        byte[] pdf = SyntheticPdfFactory.createDiverse(1);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PdfRenderer renderer = new PdfRenderer(doc);
            BufferedImage before = renderer.renderImageWithDPI(0, 150);
            int widthBefore = before.getWidth();
            assertEquals(1, doc.renderCacheStats().misses());

            try (PdfPage page = doc.page(0)) {
                page.setCropBox(new Rect(0, 0, 306, 396));
            }

            BufferedImage after = renderer.renderImageWithDPI(0, 150);
            assertNotEquals(widthBefore, after.getWidth(), "crop must change the rendered size");
            RenderCache.Stats stats = doc.renderCacheStats();
            assertEquals(2, stats.misses(), "mutation must force a fresh native render: " + stats);
            assertEquals(1, stats.entries(), "stale entry must be dropped: " + stats);

            int[] expected = pixels(after);
            assertArrayEquals(expected, pixels(renderer.renderImageWithDPI(0, 150)));
            assertEquals(2, doc.renderCacheStats().misses(), "post-mutation render must hit again");
        }
    }

    @Test
    void cacheBoundEvictsLeastRecentlyUsedAndChargesRasterBytes() {
        // 10x10 TYPE_INT_RGB charges 400 bytes; bound holds exactly two.
        RenderCache cache = new RenderCache(800);
        AtomicInteger renders = new AtomicInteger();
        java.util.function.Supplier<BufferedImage> render = () -> {
            renders.incrementAndGet();
            return solid(10, 10, BufferedImage.TYPE_INT_RGB, 0xFF336699);
        };
        RenderCache.Key a = key(0);
        RenderCache.Key b = key(1);
        RenderCache.Key c = key(2);

        cache.getOrRender(a, 0, render);
        cache.getOrRender(b, 0, render);
        cache.getOrRender(c, 0, render); // evicts a (LRU)
        assertEquals(3, renders.get());
        RenderCache.Stats stats = cache.stats();
        assertEquals(2, stats.entries(), stats.toString());
        assertEquals(800, stats.bytes(), stats.toString());
        assertEquals(1, stats.evictions(), stats.toString());

        cache.getOrRender(b, 0, render); // hit, b becomes most-recent
        assertEquals(3, renders.get(), "b must still be cached");
        cache.getOrRender(a, 0, render); // miss again, evicts c
        assertEquals(4, renders.get(), "evicted a must re-render");
        assertEquals(2, cache.stats().evictions(), cache.stats().toString());

        // A stale generation neither hits nor stores.
        cache.invalidate(1);
        cache.getOrRender(b, 0, render);
        assertEquals(5, renders.get());
        assertEquals(0, cache.stats().entries(), "stale-generation render must not be stored");
        cache.getOrRender(b, 1, render);
        cache.getOrRender(b, 1, render);
        assertEquals(6, renders.get());

        // Oversize entries are returned but never retained.
        RenderCache tiny = new RenderCache(100);
        tiny.getOrRender(a, 0, render);
        assertEquals(0, tiny.stats().entries());
        assertEquals(1, tiny.stats().misses());
    }

    @Test
    void configuredBoundAppliesEndToEnd() throws Exception {
        byte[] pdf = SyntheticPdfFactory.createDiverse(2);
        // One 150-dpi LETTER entry charges 1275*1650*4 = 8_415_000 bytes;
        // a 9 MB bound holds one entry but not two.
        System.setProperty("jpdfium.renderCache.maxBytes", "9000000");
        try {
            try (PdfDocument doc = PdfDocument.open(pdf)) {
                System.clearProperty("jpdfium.renderCache.maxBytes");
                PdfRenderer renderer = new PdfRenderer(doc);
                renderer.renderImageWithDPI(0, 150);
                renderer.renderImageWithDPI(1, 150);
                renderer.renderImageWithDPI(0, 150);
                RenderCache.Stats stats = doc.renderCacheStats();
                assertEquals(9000000, stats.maxBytes(), stats.toString());
                assertEquals(3, stats.misses(), "page 0 must have been evicted by page 1: " + stats);
                assertEquals(0, stats.hits(), stats.toString());
                assertTrue(stats.bytes() <= stats.maxBytes(), stats.toString());
                assertEquals(1, stats.entries(), stats.toString());
            }
        } finally {
            System.clearProperty("jpdfium.renderCache.maxBytes");
        }
    }

    private static RenderCache.Key key(int page) {
        return new RenderCache.Key(page, 72, 0, ColorType.RGB, RenderCache.Path.COLOR_TYPE);
    }

    private static BufferedImage solid(int w, int h, int type, int argb) {
        BufferedImage img = new BufferedImage(w, h, type);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                img.setRGB(x, y, argb);
            }
        }
        return img;
    }

    private static void fillBlack(BufferedImage img) {
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                img.setRGB(x, y, 0xFF000000);
            }
        }
    }

    private static int[] pixels(BufferedImage img) {
        return img.getRGB(0, 0, img.getWidth(), img.getHeight(), null, 0, img.getWidth());
    }
}
