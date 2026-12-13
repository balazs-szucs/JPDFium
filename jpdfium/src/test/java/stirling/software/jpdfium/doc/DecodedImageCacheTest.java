package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit pins for the bounded LRU behind {@link PdfImageExtractor}'s decoded-image cache. */
class DecodedImageCacheTest {

    private static DecodedImageCache.Key key(String hash) {
        return new DecodedImageCache.Key(
                DecodedImageCache.VARIANT_RENDERED, hash, 100, 4, 4, 24, 2, "DCTDecode",
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    private static DecodedImageCache.Entry entry(int decodedLength) {
        return new DecodedImageCache.Entry(
                4, 4, 32, ColorSpaceType.DEVICE_RGB, "DCTDecode", new Rect(0, 0, 4, 4),
                null, new byte[decodedLength]);
    }

    @Test
    void tinyBoundEvictsLeastRecentlyUsedAndRefreshesOnHit() {
        // Each entry charges decodedLength + 4096 overhead; bound fits exactly two 100-byte entries.
        DecodedImageCache cache = new DecodedImageCache(2 * (100 + DecodedImageCache.ENTRY_OVERHEAD_BYTES));
        cache.put(key("a"), entry(100));
        cache.put(key("b"), entry(100));
        assertEquals(2, cache.entryCount());

        // Touch "a" so "b" becomes least recently used, then store "c".
        assertNotNull(cache.lookup(key("a")));
        cache.put(key("c"), entry(100));

        assertNull(cache.lookup(key("b")));
        assertNotNull(cache.lookup(key("a")));
        assertNotNull(cache.lookup(key("c")));
        assertEquals(1, cache.evictions());
        assertEquals(2 * (100 + DecodedImageCache.ENTRY_OVERHEAD_BYTES), cache.currentBytes());
    }

    @Test
    void oversizedEntryIsNeverStoredAndEvictsNothing() {
        // Bound fits the small entry (100 + 4096 overhead) but not the large one.
        DecodedImageCache cache = new DecodedImageCache(5000);
        cache.put(key("a"), entry(100));
        cache.put(key("big"), entry(1_000_000));

        assertEquals(1, cache.entryCount());
        assertEquals(0, cache.evictions());
        assertNotNull(cache.lookup(key("a")));
        assertNull(cache.lookup(key("big")));
    }

    @Test
    void storedArraysAreClonedOnTheWayIn() {
        DecodedImageCache cache = new DecodedImageCache(1_000_000);
        byte[] decoded = {1, 2, 3, 4};
        cache.put(key("a"), new DecodedImageCache.Entry(
                2, 2, 32, ColorSpaceType.DEVICE_RGB, "DCTDecode", new Rect(0, 0, 2, 2), null, decoded));
        decoded[0] = 99;

        DecodedImageCache.Entry stored = cache.lookup(key("a"));
        assertNotNull(stored);
        assertEquals(1, stored.decodedBytes()[0]);
    }

    @Test
    void lookupOfEitherVariantCountsOneMiss() {
        DecodedImageCache cache = new DecodedImageCache(1_000_000);
        assertNull(cache.lookup(key("a"), key("b")));
        assertEquals(1, cache.misses());
        assertEquals(0, cache.hits());
        assertTrue(cache.currentBytes() == 0);
    }
}
