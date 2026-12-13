package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.net.URL;
import java.nio.file.Path;
import java.util.Arrays;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Integration pins for the per-document decoded-image cache in
 * {@link PdfImageExtractor}, against a synthetic 58-page fixture
 * ({@code /pdfs/images/shared-image.pdf}, generated with pikepdf):
 * pages 0-49 place one shared DCT XObject identically, 50 flips it,
 * 51 scales it, 52/53 are Indexed twins (identical indices, different
 * palettes), 54 carries an SMask, 55 clips it, 56/57 share a Flate
 * DeviceGray image.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfImageExtractorCacheTest {

    private static Path fixture() throws Exception {
        URL url = PdfImageExtractorCacheTest.class.getResource("/pdfs/images/fd189-shared-image.pdf");
        assertNotNull(url, "fd189 fixture missing");
        return Path.of(url.toURI());
    }

    private static ExtractedImage extractPage(PdfDocument doc, int pageIndex) throws Exception {
        try (PdfPage page = doc.page(pageIndex)) {
            var images = PdfImageExtractor.extract(doc.rawHandleForRead(), page.rawHandleForRead(), pageIndex);
            assertEquals(1, images.size());
            return images.get(0);
        }
    }

    private static DecodedImageCache cacheOf(PdfDocument doc) {
        DecodedImageCache cache = PdfImageExtractor.decodedImageCacheFor(doc.rawHandleForRead());
        assertNotNull(cache, "expected a decoded-image cache scope for the document");
        return cache;
    }

    @Test
    void sharedImageDecodedOnceAcrossPagesAndRepeats() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            ExtractedImage first = extractPage(doc, 0);
            DecodedImageCache cache = cacheOf(doc);
            assertEquals(1, cache.misses());
            assertEquals(0, cache.hits());

            for (int p = 1; p < 50; p++) {
                ExtractedImage img = extractPage(doc, p);
                assertArrayEquals(first.decodedBytes(), img.decodedBytes(), "page " + p);
                assertEquals(first.width(), img.width());
                assertEquals(first.height(), img.height());
                assertEquals(first.bitsPerPixel(), img.bitsPerPixel());
                assertEquals(first.colorSpace(), img.colorSpace());
                assertEquals(first.filter(), img.filter());
                assertEquals(first.bounds(), img.bounds());
                assertNull(img.rawBytes());
            }
            assertEquals(1, cache.misses(), "shared XObject must decode exactly once");
            assertEquals(49, cache.hits());

            // Repeated extraction on one long-lived page handle also hits.
            try (PdfPage page = doc.page(3)) {
                for (int i = 0; i < 5; i++) {
                    var imgs = PdfImageExtractor.extract(
                            doc.rawHandleForRead(), page.rawHandleForRead(), 3);
                    assertArrayEquals(first.decodedBytes(), imgs.get(0).decodedBytes());
                }
            }
            assertEquals(1, cache.misses());
            assertEquals(54, cache.hits());
        }
    }

    @Test
    void flippedAndScaledPlacementsDoNotReuseUnflippedEntry() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            ExtractedImage normal = extractPage(doc, 0);
            ExtractedImage flipped = extractPage(doc, 50);
            assertNotEquals(
                    Arrays.hashCode(normal.decodedBytes()), Arrays.hashCode(flipped.decodedBytes()),
                    "flipped placement renders different pixels and must not hit the normal entry");

            DecodedImageCache cache = cacheOf(doc);
            long missesAfterFlipped = cache.misses();
            ExtractedImage flippedAgain = extractPage(doc, 50);
            assertArrayEquals(flipped.decodedBytes(), flippedAgain.decodedBytes());
            assertEquals(missesAfterFlipped, cache.misses(), "second flipped extraction must hit");

            ExtractedImage scaled = extractPage(doc, 51);
            assertEquals(800, scaled.width());
            assertEquals(600, scaled.height());
            assertNotEquals(
                    Arrays.hashCode(normal.decodedBytes()), Arrays.hashCode(scaled.decodedBytes()));
        }
    }

    @Test
    void indexedTwinsNeverCrossHit() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            extractPage(doc, 0); // establish a cache scope + one miss
            DecodedImageCache cache = cacheOf(doc);
            long missesBefore = cache.misses();

            ExtractedImage a = extractPage(doc, 52);
            ExtractedImage b = extractPage(doc, 53);
            assertNotEquals(
                    Arrays.hashCode(a.decodedBytes()), Arrays.hashCode(b.decodedBytes()),
                    "identical indices with different palettes must render differently");

            // Indexed images are fingerprint-ineligible (palette is dictionary data):
            // no lookups at all, and a repeat still renders its own palette correctly.
            assertArrayEquals(a.decodedBytes(), extractPage(doc, 52).decodedBytes());
            assertArrayEquals(b.decodedBytes(), extractPage(doc, 53).decodedBytes());
            assertEquals(missesBefore, cache.misses());
        }
    }

    @Test
    void smaskAndClippedImagesStayCorrectAndUncached() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            ExtractedImage normal = extractPage(doc, 0);
            DecodedImageCache cache = cacheOf(doc);
            long missesBefore = cache.misses();

            ExtractedImage smasked = extractPage(doc, 54);
            assertArrayEquals(smasked.decodedBytes(), extractPage(doc, 54).decodedBytes());

            ExtractedImage clipped = extractPage(doc, 55);
            assertNotEquals(
                    Arrays.hashCode(normal.decodedBytes()), Arrays.hashCode(clipped.decodedBytes()),
                    "clipped placement must not reuse the unclipped rendered bytes");
            assertArrayEquals(clipped.decodedBytes(), extractPage(doc, 55).decodedBytes());

            assertEquals(missesBefore, cache.misses(),
                    "SMask/clipped images are ineligible and must not touch the cache");
        }
    }

    @Test
    void flateGraySharedImageHits() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            ExtractedImage first = extractPage(doc, 56);
            DecodedImageCache cache = cacheOf(doc);
            long missesAfterFirst = cache.misses();

            ExtractedImage second = extractPage(doc, 57);
            assertArrayEquals(first.decodedBytes(), second.decodedBytes());
            assertEquals(missesAfterFirst, cache.misses());
        }
    }

    @Test
    void returnedArraysAreDefensiveCopies() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            ExtractedImage first = extractPage(doc, 0);
            byte[] expected = first.decodedBytes().clone();
            first.decodedBytes()[0] ^= (byte) 0xFF;
            first.decodedBytes()[first.decodedBytes().length - 1] ^= (byte) 0xFF;

            ExtractedImage again = extractPage(doc, 0);
            assertArrayEquals(expected, again.decodedBytes(),
                    "mutating a returned array must not corrupt the cached entry");
        }
    }

    @Test
    void invalidateForcesRedecodeWithIdenticalBytes() throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture())) {
            ExtractedImage first = extractPage(doc, 0);
            PdfImageExtractor.invalidateDecodedImageCache(doc.rawHandleForRead());

            ExtractedImage again = extractPage(doc, 0);
            assertArrayEquals(first.decodedBytes(), again.decodedBytes());
            DecodedImageCache cache = cacheOf(doc);
            assertEquals(1, cache.misses());
            assertEquals(0, cache.hits());
        }
    }

    @Test
    void boundFromPropertyIsEnforced() throws Exception {
        String previous = System.getProperty(PdfImageExtractor.CACHE_BYTES_PROPERTY);
        try {
            // Entry charge (480000 + overhead) exceeds the bound: nothing is retained.
            System.setProperty(PdfImageExtractor.CACHE_BYTES_PROPERTY, "8192");
            try (PdfDocument doc = PdfDocument.open(fixture())) {
                ExtractedImage first = extractPage(doc, 0);
                ExtractedImage second = extractPage(doc, 1);
                assertArrayEquals(first.decodedBytes(), second.decodedBytes());
                DecodedImageCache cache = cacheOf(doc);
                assertEquals(0, cache.hits());
                assertEquals(2, cache.misses());
                assertEquals(0, cache.entryCount());
            }

            // Zero disables the cache entirely; extraction stays correct.
            System.setProperty(PdfImageExtractor.CACHE_BYTES_PROPERTY, "0");
            try (PdfDocument doc = PdfDocument.open(fixture())) {
                ExtractedImage first = extractPage(doc, 0);
                assertNull(PdfImageExtractor.decodedImageCacheFor(doc.rawHandleForRead()));
                assertArrayEquals(first.decodedBytes(), extractPage(doc, 1).decodedBytes());
            }
        } finally {
            if (previous == null) {
                System.clearProperty(PdfImageExtractor.CACHE_BYTES_PROPERTY);
            } else {
                System.setProperty(PdfImageExtractor.CACHE_BYTES_PROPERTY, previous);
            }
        }
    }
}
