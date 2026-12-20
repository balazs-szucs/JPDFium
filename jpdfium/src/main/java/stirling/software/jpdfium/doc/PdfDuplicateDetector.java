package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.RenderBindings;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Detect duplicate or near-identical pages using perceptual hashing.
 *
 * <p>Renders each page to a small BGRx bitmap and hashes it with a 64-bit
 * perceptual hash. The default algorithm is {@link HashAlgorithm#DHASH}, a
 * 9x8 horizontal difference hash that is invariant to uniform brightness
 * shifts. Both algorithms map uniformly colored pages (solid black or solid
 * white) to an all-equal hash, so such pages collide with each other.
 *
 * <p>Pages that fail to render are marked invalid and are never placed in a
 * duplicate group, including with other failed pages or blank pages.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("merged.pdf"))) {
 *     var report = PdfDuplicateDetector.detect(doc);
 *     report.groups().forEach(g ->
 *         System.out.println("Duplicates: pages " + g));
 * }
 * }</pre>
 */
public final class PdfDuplicateDetector {

    private static final int THUMB_SIZE = 8;
    private static final int DHASH_WIDTH = 9;
    private static final int AHASH_SAMPLES = THUMB_SIZE * THUMB_SIZE;
    private static final int DHASH_SAMPLES = DHASH_WIDTH * THUMB_SIZE;
    private static final int MAX_HASH_STRIDE_BYTES = 64 * 1024;
    private static final int MAX_HASH_BITMAP_BYTES = 1024 * 1024;
    private static final long WHITE = 0xFFFFFFFFL;

    private PdfDuplicateDetector() {}

    /** Perceptual hash algorithm used for duplicate detection. */
    enum HashAlgorithm {
        /** 8x8 average hash: a bit is set when the sampled pixel is at or above mean luminance. */
        AHASH,
        /** 9x8 difference hash: a bit is set when the sampled pixel is brighter than its right neighbor. */
        DHASH
    }

    /**
     * A group of pages that are duplicates of each other.
     *
     * @param pages page indices in ascending order, starting with the cluster seed
     * @param hammingDistance minimum Hamming distance from the seed to any other member
     */
    public record DuplicateGroup(List<Integer> pages, int hammingDistance) {
        @Override
        public String toString() {
            return "pages=" + pages + " distance=" + hammingDistance;
        }
    }

    /**
     * Detection result.
     *
     * @param groups duplicate groups in seed order
     * @param uniquePages total pages minus the non-seed members of every group
     * @param totalPages total pages examined
     */
    public record DetectionResult(List<DuplicateGroup> groups, int uniquePages, int totalPages) {}

    /**
     * Detect duplicate pages using the default {@link HashAlgorithm#DHASH} hash.
     *
     * @param doc       document to analyze
     * @param threshold maximum Hamming distance for two pages to be considered duplicates (0=exact)
     * @return detection result with duplicate groups
     * @throws IllegalArgumentException if threshold is negative
     */
    public static DetectionResult detect(PdfDocument doc, int threshold) {
        return detect(doc, threshold, HashAlgorithm.DHASH);
    }

    /**
     * Detect exact duplicate pages (threshold=0, default {@link HashAlgorithm#DHASH} hash).
     *
     * @param doc document to analyze
     * @return detection result with duplicate groups
     */
    public static DetectionResult detect(PdfDocument doc) {
        return detect(doc, 0, HashAlgorithm.DHASH);
    }

    /**
     * Detect duplicate pages with an explicit perceptual hash algorithm.
     *
     * <p>Each valid unassigned page seeds a cluster and accepts later valid
     * unassigned pages within the threshold of the seed hash.
     *
     * @param doc       document to analyze
     * @param threshold maximum Hamming distance for two pages to be considered duplicates (0=exact)
     * @param algorithm perceptual hash algorithm to use
     * @return detection result with duplicate groups
     * @throws IllegalArgumentException if threshold is negative
     */
    static DetectionResult detect(PdfDocument doc, int threshold, HashAlgorithm algorithm) {
        if (threshold < 0) {
            throw new IllegalArgumentException("threshold must be >= 0: " + threshold);
        }
        Objects.requireNonNull(doc, "doc");
        Objects.requireNonNull(algorithm, "algorithm");

        int n = doc.pageCount();
        if (n <= 0) {
            return new DetectionResult(List.of(), 0, 0);
        }

        long[] hashes = new long[n];
        boolean[] valid = new boolean[n];
        HashScratch scratch = new HashScratch();
        for (int i = 0; i < n; i++) {
            computeHash(doc, i, algorithm, scratch);
            hashes[i] = scratch.hash;
            valid[i] = scratch.valid;
        }
        return clusterHashes(hashes, valid, threshold);
    }

    /**
     * Cluster precomputed hashes into duplicate groups.
     *
     * <p>Entries with {@code valid[i] == false} are ignored as seeds and as
     * members. Distances equal to the threshold match; distances above it do not.
     *
     * @param hashes    per-page 64-bit perceptual hashes
     * @param valid     per-page validity flags
     * @param threshold maximum Hamming distance for a match (inclusive)
     * @return detection result with duplicate groups
     * @throws IllegalArgumentException if threshold is negative or array lengths differ
     */
    static DetectionResult clusterHashes(long[] hashes, boolean[] valid, int threshold) {
        Objects.requireNonNull(hashes, "hashes");
        Objects.requireNonNull(valid, "valid");
        if (hashes.length != valid.length) {
            throw new IllegalArgumentException("hashes and valid must have the same length");
        }
        if (threshold < 0) {
            throw new IllegalArgumentException("threshold must be >= 0: " + threshold);
        }

        int n = hashes.length;
        if (n == 0) {
            return new DetectionResult(List.of(), 0, 0);
        }

        boolean[] assigned = new boolean[n];
        List<DuplicateGroup> groups = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (!valid[i] || assigned[i]) {
                continue;
            }
            List<Integer> cluster = new ArrayList<>();
            cluster.add(i);
            int minDist = Integer.MAX_VALUE;
            for (int j = i + 1; j < n; j++) {
                if (!valid[j] || assigned[j]) {
                    continue;
                }
                int dist = Long.bitCount(hashes[i] ^ hashes[j]);
                if (dist <= threshold) {
                    cluster.add(j);
                    assigned[j] = true;
                    minDist = Math.min(minDist, dist);
                }
            }
            if (cluster.size() > 1) {
                assigned[i] = true;
                groups.add(new DuplicateGroup(Collections.unmodifiableList(cluster), minDist));
            }
        }

        int duplicatePages = 0;
        for (DuplicateGroup group : groups) {
            duplicatePages += group.pages().size();
        }
        int uniquePages = n - duplicatePages + groups.size();
        return new DetectionResult(Collections.unmodifiableList(groups), uniquePages, n);
    }

    /**
     * Compute average hash (aHash) from a packed or strided BGRx buffer.
     *
     * <p>Samples an 8x8 grayscale grid and sets a bit when the sample is at
     * least the grid mean. Validates dimensions, stride, and buffer length.
     *
     * @param buf    BGRx pixel bytes
     * @param width  image width in pixels
     * @param height image height in pixels
     * @param stride row stride in bytes, at least {@code width * 4}
     * @return 64-bit average hash
     */
    static long averageHashFromBgrx(byte[] buf, int width, int height, int stride) {
        return averageHashFromBgrx(buf, width, height, stride, new int[AHASH_SAMPLES]);
    }

    private static long averageHashFromBgrx(byte[] buf, int width, int height, int stride, int[] gray) {
        sampleGray(buf, width, height, stride, THUMB_SIZE, THUMB_SIZE, gray);
        int sum = 0;
        for (int i = 0; i < AHASH_SAMPLES; i++) {
            sum += gray[i];
        }
        int avg = sum / AHASH_SAMPLES;
        long hash = 0L;
        for (int i = 0; i < AHASH_SAMPLES; i++) {
            if (gray[i] >= avg) {
                hash |= 1L << i;
            }
        }
        return hash;
    }

    /**
     * Compute difference hash (dHash) from a packed or strided BGRx buffer.
     *
     * <p>Samples a 9x8 grayscale grid and sets row-major bit {@code y*8+x}
     * when {@code gray[y][x] > gray[y][x+1]}. Validates dimensions, stride,
     * and buffer length.
     *
     * @param buf    BGRx pixel bytes
     * @param width  image width in pixels
     * @param height image height in pixels
     * @param stride row stride in bytes, at least {@code width * 4}
     * @return 64-bit difference hash
     */
    static long differenceHashFromBgrx(byte[] buf, int width, int height, int stride) {
        return differenceHashFromBgrx(buf, width, height, stride, new int[DHASH_SAMPLES]);
    }

    private static long differenceHashFromBgrx(byte[] buf, int width, int height, int stride, int[] gray) {
        sampleGray(buf, width, height, stride, DHASH_WIDTH, THUMB_SIZE, gray);
        long hash = 0L;
        int columns = DHASH_WIDTH - 1;
        for (int y = 0; y < THUMB_SIZE; y++) {
            int row = y * DHASH_WIDTH;
            int bitBase = y * columns;
            for (int x = 0; x < columns; x++) {
                if (gray[row + x] > gray[row + x + 1]) {
                    hash |= 1L << (bitBase + x);
                }
            }
        }
        return hash;
    }

    private static void sampleGray(byte[] buf, int width, int height, int stride,
                                   int cols, int rows, int[] gray) {
        validateBgrxBuffer(buf, width, height, stride);
        for (int y = 0; y < rows; y++) {
            int sy = (int) ((long) y * height / rows);
            for (int x = 0; x < cols; x++) {
                int sx = (int) ((long) x * width / cols);
                int offset = (int) ((long) sy * stride + (long) sx * 4L);
                int b = Byte.toUnsignedInt(buf[offset]);
                int g = Byte.toUnsignedInt(buf[offset + 1]);
                int r = Byte.toUnsignedInt(buf[offset + 2]);
                gray[y * cols + x] = (r * 299 + g * 587 + b * 114) / 1000;
            }
        }
    }

    private static void validateBgrxBuffer(byte[] buf, int width, int height, int stride) {
        Objects.requireNonNull(buf, "buf");
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("width and height must be positive");
        }
        long rowBytes = (long) width * 4L;
        if (stride < rowBytes) {
            throw new IllegalArgumentException("stride must be at least width * 4");
        }
        long required = (long) (height - 1) * stride + rowBytes;
        if (required > buf.length) {
            throw new IllegalArgumentException("buffer is too short for the given stride and height");
        }
    }

    private static void computeHash(PdfDocument doc, int pageIndex, HashAlgorithm algorithm,
                                    HashScratch scratch) {
        scratch.hash = 0L;
        scratch.valid = false;
        int width = algorithm == HashAlgorithm.DHASH ? DHASH_WIDTH : THUMB_SIZE;
        int height = THUMB_SIZE;
        try (PdfPage page = doc.page(pageIndex)) {
            MemorySegment rawPage = page.rawHandleForRead();
            MemorySegment bitmap;
            try {
                bitmap = (MemorySegment) RenderBindings.FPDFBitmap_Create.invokeExact(width, height, 0);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return;
            }
            if (isNullSegment(bitmap)) {
                return;
            }
            try {
                try {
                    RenderBindings.FPDFBitmap_FillRect.invokeExact(
                            bitmap, 0, 0, width, height, WHITE);
                    int flags = RenderBindings.FPDF_ANNOT | RenderBindings.FPDF_PRINTING;
                    RenderBindings.FPDF_RenderPageBitmap.invokeExact(
                            bitmap, rawPage, 0, 0, width, height, 0, flags);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return;
                }

                MemorySegment buffer;
                int stride;
                try {
                    buffer = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap);
                    stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return;
                }
                if (isNullSegment(buffer)) {
                    return;
                }
                int minStride = width * 4;
                if (stride < minStride || stride > MAX_HASH_STRIDE_BYTES) {
                    return;
                }
                long byteCount = (long) stride * height;
                if (byteCount > MAX_HASH_BITMAP_BYTES) {
                    return;
                }
                MemorySegment pixels;
                try {
                    pixels = buffer.reinterpret(byteCount);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    return;
                }

                byte[] rowBytes = ensurePixels(scratch, (int) byteCount);
                for (int y = 0; y < height; y++) {
                    MemorySegment.copy(pixels, ValueLayout.JAVA_BYTE, (long) y * stride,
                            rowBytes, y * stride, minStride);
                }
                scratch.hash = switch (algorithm) {
                    case AHASH -> averageHashFromBgrx(rowBytes, width, height, stride, scratch.gray);
                    case DHASH -> differenceHashFromBgrx(rowBytes, width, height, stride, scratch.gray);
                };
                scratch.valid = true;
            } finally {
                destroyBitmap(bitmap);
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            scratch.valid = false;
        }
    }

    private static boolean isNullSegment(MemorySegment segment) {
        return segment == null || MemorySegment.NULL.equals(segment);
    }

    private static byte[] ensurePixels(HashScratch scratch, int required) {
        if (scratch.pixels.length < required) {
            scratch.pixels = new byte[required];
        }
        return scratch.pixels;
    }

    private static void destroyBitmap(MemorySegment bitmap) {
        try {
            PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }
    }

    private static final class HashScratch {
        private final int[] gray = new int[DHASH_SAMPLES];
        private byte[] pixels = new byte[0];
        private long hash;
        private boolean valid;
    }
}
