package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded LRU cache of decoded image payloads for one document.
 *
 * <p>Entries are charged {@code decodedBytes.length + rawBytes.length + 4 KiB}
 * against a fixed byte bound. An entry larger than the bound is never stored
 * and evicts nothing. Stored arrays are cloned on the way in and handed out
 * only through the owning extractor, which clones again on the way out, so a
 * caller mutating a returned {@code byte[]} can never corrupt a cached entry
 * (or be corrupted by a later store).
 *
 * <p>All methods are synchronized: native extraction is serialized by the
 * PDFium runtime domain, but different documents may still be extracted from
 * different threads.
 */
final class DecodedImageCache {

    static final int ENTRY_OVERHEAD_BYTES = 4096;

    /**
     * Identity of a cached payload: the image stream content plus every
     * pre-decode observable that can change the bytes PDFium produces.
     * Floats are stored as bits so record equality is exact.
     */
    record Key(
            int variant,
            String rawSha256,
            long rawLength,
            int pixelWidth,
            int pixelHeight,
            int metaBitsPerPixel,
            int metaColorSpace,
            String filters,
            int matA,
            int matB,
            int matC,
            int matD,
            int matE,
            int matF,
            int boundsX,
            int boundsY,
            int boundsW,
            int boundsH) {}

    static final int VARIANT_RENDERED = 0;
    static final int VARIANT_DECODED_SAMPLES = 1;

    /** A cached {@code ExtractedImage} payload (everything but position/locators). */
    record Entry(
            int width,
            int height,
            int bitsPerPixel,
            ColorSpaceType colorSpace,
            String filter,
            Rect bounds,
            byte[] rawBytes,
            byte[] decodedBytes) {
        Entry {
            if (rawBytes != null) rawBytes = rawBytes.clone();
            if (decodedBytes != null) decodedBytes = decodedBytes.clone();
        }

        long charge() {
            long n = ENTRY_OVERHEAD_BYTES;
            if (decodedBytes != null) n += decodedBytes.length;
            if (rawBytes != null) n += rawBytes.length;
            return n;
        }
    }

    private final long maxBytes;
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private long currentBytes;
    private long hits;
    private long misses;
    private long evictions;

    DecodedImageCache(long maxBytes) {
        if (maxBytes < 0) throw new IllegalArgumentException("maxBytes must be >= 0");
        this.maxBytes = maxBytes;
    }

    /** Returns the entry for the first matching key, or {@code null} (counted as one miss). */
    synchronized Entry lookup(Key... keys) {
        for (Key key : keys) {
            if (key == null) continue;
            Entry e = entries.get(key);
            if (e != null) {
                hits++;
                return e;
            }
        }
        misses++;
        return null;
    }

    synchronized void put(Key key, Entry entry) {
        if (key == null || entry == null) return;
        long charge = entry.charge();
        if (charge > maxBytes) return;
        Entry previous = entries.remove(key);
        if (previous != null) currentBytes -= previous.charge();
        while (currentBytes + charge > maxBytes && !entries.isEmpty()) {
            Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
            Map.Entry<Key, Entry> eldest = it.next();
            currentBytes -= eldest.getValue().charge();
            it.remove();
            evictions++;
        }
        entries.put(key, entry);
        currentBytes += charge;
    }

    synchronized void clear() {
        entries.clear();
        currentBytes = 0;
    }

    synchronized long hits() {
        return hits;
    }

    synchronized long misses() {
        return misses;
    }

    synchronized long evictions() {
        return evictions;
    }

    synchronized long currentBytes() {
        return currentBytes;
    }

    synchronized int entryCount() {
        return entries.size();
    }

    long maxBytes() {
        return maxBytes;
    }
}
