package stirling.software.jpdfium;

import stirling.software.jpdfium.model.ColorType;

import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.awt.image.DataBufferShort;
import java.awt.image.DataBufferUShort;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Bounded per-document cache of rendered pages.
 *
 * <p>Repeated renders of the same page at the same DPI with the same flags
 * otherwise re-run the native render and the pixmap-to-image conversion on
 * every call. This cache keeps a master copy of each rendered image and
 * hands out defensive copies, so a caller mutating a returned image can
 * never poison a later render. The first render for a key returns the
 * freshly rendered image itself (the caller owns it) while a copy is
 * retained as the master; cache hits return a fresh copy of the master.
 *
 * <p>Memory is charged by raster bytes and bounded by
 * {@code jpdfium.renderCache.maxBytes} (default 64 MiB; {@code 0} or a
 * negative value disables caching). Entries larger than the bound are
 * never retained. Eviction is least-recently-used.
 *
 * <p>Coherence is generation based: the owning document bumps its content
 * generation on every mutation and calls {@link #invalidate(long)}, which
 * drops every entry. A render that started before a mutation (stale
 * generation snapshot) is returned to its caller but not stored, and a
 * lookup under a stale generation never hits.
 */
final class RenderCache {

    /** Default cache bound when {@code jpdfium.renderCache.maxBytes} is unset. */
    static final long DEFAULT_MAX_BYTES = 64L * 1024 * 1024;

    /** Which public render entry point produced the image; the two paths use different native flag defaults. */
    enum Path {
        /** {@code renderImage(dpi, transparent, quality)} (direct raster path). */
        IMAGE_FLAGS,
        /** {@code renderImage(dpi, ColorType)} (RGBA-to-image conversion path). */
        COLOR_TYPE
    }

    /**
     * Cache key: page, DPI, render flags, color type, and entry path.
     * Width/height, rotation, and clip are not separate fields because the
     * public render APIs derive them from DPI plus page geometry (size,
     * rotation, crop box), and every geometry change through the typed API
     * bumps the document content generation, which invalidates the cache.
     */
    record Key(int pageIndex, int dpi, int flags, ColorType colorType, Path path) {
        Key {
            Objects.requireNonNull(colorType, "colorType");
            Objects.requireNonNull(path, "path");
        }
    }

    /** Point-in-time cache counters. {@code misses} counts actual renders performed. */
    record Stats(long hits, long misses, long evictions, int entries, long bytes, long maxBytes) {}

    private record Entry(BufferedImage master, long bytes) {}

    private final long maxBytes;
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(16, 0.75f, true);
    private long currentBytes;
    private long hits;
    private long misses;
    private long evictions;
    private long generation;

    RenderCache(long maxBytes) {
        this.maxBytes = Math.max(0, maxBytes);
    }

    /** Reads {@code jpdfium.renderCache.maxBytes}; negative values disable caching instead of throwing. */
    static long configuredMaxBytes() {
        long v = Long.getLong("jpdfium.renderCache.maxBytes", DEFAULT_MAX_BYTES);
        return v < 0 ? 0 : v;
    }

    /**
     * Returns a defensive copy of the cached image for {@code key}, or runs
     * {@code renderer}, retains a copy of its result (when it fits and
     * {@code generation} is still current), and returns the fresh image.
     */
    BufferedImage getOrRender(Key key, long generation, Supplier<BufferedImage> renderer) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(renderer, "renderer");
        synchronized (this) {
            if (generation == this.generation) {
                Entry entry = entries.get(key);
                if (entry != null) {
                    hits++;
                    return copyImage(entry.master());
                }
            }
        }
        BufferedImage rendered = Objects.requireNonNull(renderer.get(), "renderer returned null");
        long bytes = chargeBytes(rendered);
        synchronized (this) {
            misses++;
            if (generation == this.generation && maxBytes > 0 && bytes <= maxBytes) {
                Entry previous = entries.put(key, new Entry(copyImage(rendered), bytes));
                currentBytes += bytes - (previous != null ? previous.bytes() : 0);
                evictOverflow();
            }
        }
        return rendered;
    }

    /** Drops every entry and adopts {@code newGeneration} as the only generation that may hit or store. */
    synchronized void invalidate(long newGeneration) {
        entries.clear();
        currentBytes = 0;
        generation = newGeneration;
    }

    synchronized Stats stats() {
        return new Stats(hits, misses, evictions, entries.size(), currentBytes, maxBytes);
    }

    private void evictOverflow() {
        Iterator<Map.Entry<Key, Entry>> it = entries.entrySet().iterator();
        while (currentBytes > maxBytes && it.hasNext()) {
            Map.Entry<Key, Entry> eldest = it.next();
            it.remove();
            currentBytes -= eldest.getValue().bytes();
            evictions++;
        }
    }

    /** Raster bytes charged against the bound for one image. */
    static long chargeBytes(BufferedImage image) {
        DataBuffer buffer = image.getRaster().getDataBuffer();
        if (buffer instanceof DataBufferInt intBuffer) {
            return (long) intBuffer.getData().length * Integer.BYTES;
        }
        if (buffer instanceof DataBufferByte byteBuffer) {
            return byteBuffer.getData().length;
        }
        if (buffer instanceof DataBufferUShort ushortBuffer) {
            return (long) ushortBuffer.getData().length * Short.BYTES;
        }
        if (buffer instanceof DataBufferShort shortBuffer) {
            return (long) shortBuffer.getData().length * Short.BYTES;
        }
        long bitsPerPixel = Math.max(1, image.getColorModel().getPixelSize());
        return (long) image.getWidth() * image.getHeight() * ((bitsPerPixel + 7) / 8);
    }

    /** Deep copy with the same type and pixels; fast buffer copy for the raster types rendering produces. */
    static BufferedImage copyImage(BufferedImage source) {
        int type = source.getType();
        if (type == BufferedImage.TYPE_CUSTOM) {
            BufferedImage copy = new BufferedImage(source.getWidth(), source.getHeight(), BufferedImage.TYPE_INT_ARGB);
            int w = source.getWidth();
            copy.setRGB(0, 0, w, source.getHeight(), source.getRGB(0, 0, w, source.getHeight(), null, 0, w), 0, w);
            return copy;
        }
        BufferedImage copy = new BufferedImage(source.getWidth(), source.getHeight(), type);
        DataBuffer sourceBuffer = source.getRaster().getDataBuffer();
        DataBuffer copyBuffer = copy.getRaster().getDataBuffer();
        if (sourceBuffer instanceof DataBufferInt s && copyBuffer instanceof DataBufferInt d) {
            System.arraycopy(s.getData(), 0, d.getData(), 0, Math.min(s.getData().length, d.getData().length));
        } else if (sourceBuffer instanceof DataBufferByte s && copyBuffer instanceof DataBufferByte d) {
            System.arraycopy(s.getData(), 0, d.getData(), 0, Math.min(s.getData().length, d.getData().length));
        } else if (sourceBuffer instanceof DataBufferUShort s && copyBuffer instanceof DataBufferUShort d) {
            System.arraycopy(s.getData(), 0, d.getData(), 0, Math.min(s.getData().length, d.getData().length));
        } else if (sourceBuffer instanceof DataBufferShort s && copyBuffer instanceof DataBufferShort d) {
            System.arraycopy(s.getData(), 0, d.getData(), 0, Math.min(s.getData().length, d.getData().length));
        } else {
            int w = source.getWidth();
            copy.setRGB(0, 0, w, source.getHeight(), source.getRGB(0, 0, w, source.getHeight(), null, 0, w), 0, w);
        }
        return copy;
    }
}
