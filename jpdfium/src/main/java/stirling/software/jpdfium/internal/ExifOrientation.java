package stirling.software.jpdfium.internal;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * JPEG EXIF orientation (tag 0x0112) parsing and RGBA-frame transposition.
 *
 * <p>Photo JPEGs are usually stored turned; browsers and libvips'
 * {@code vipsthumbnail} display them upright, while {@code javax.imageio} and
 * the libvips generic loader return stored pixels. Decoders for user-supplied
 * image files therefore transpose by this tag so an image-to-PDF conversion
 * shows the photo the way the user sees it. PDF-contained DCT streams are the
 * opposite case: a PDF viewer trusts the frame header and ignores EXIF, so
 * PDF-raw callers must not apply this (see the stored-orientation decode
 * variants in {@link ImageCodecs}).
 *
 * <p>All parsing is bounds-checked; anything unrecognised yields orientation
 * 1 (upright, pass through unchanged).
 */
public final class ExifOrientation {

    /** Cap on bytes scanned for an APP1 segment in a file header walk. */
    private static final long MAX_SCAN_BYTES = 16L * 1024 * 1024;

    private ExifOrientation() {}

    /** EXIF orientation (1-8) of JPEG bytes, or 1 when absent or malformed. */
    static int jpegOrientation(byte[] b) {
        if (b == null || b.length < 4 || (b[0] & 0xFF) != 0xFF || (b[1] & 0xFF) != 0xD8) {
            return 1;
        }
        int i = 2;
        while (i + 4 <= b.length) {
            if ((b[i] & 0xFF) != 0xFF) {
                return 1;
            }
            int marker = b[i + 1] & 0xFF;
            if (marker == 0xFF) {
                i++;
                continue;
            }
            if (marker == 0xDA) { // SOS: entropy data follows, no more headers
                return 1;
            }
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                i += 2;
                continue;
            }
            int len = (b[i + 2] & 0xFF) << 8 | b[i + 3] & 0xFF;
            if (len < 2 || i + 2 + len > b.length) {
                return 1;
            }
            if (marker == 0xE1 && len >= 8 && b[i + 4] == 'E' && b[i + 5] == 'x'
                    && b[i + 6] == 'i' && b[i + 7] == 'f' && b[i + 8] == 0 && b[i + 9] == 0) {
                return tiffOrientation(b, i + 10, i + 2 + len);
            }
            i += 2 + len;
        }
        return 1;
    }

    /** EXIF orientation of the JPEG at {@code path}, walking segment headers only. */
    static int jpegOrientation(Path path) {
        try (InputStream in = new BufferedInputStream(Files.newInputStream(path))) {
            return jpegOrientation(in);
        } catch (IOException | RuntimeException e) {
            return 1;
        }
    }

    private static int jpegOrientation(InputStream in) throws IOException {
        byte[] soi = in.readNBytes(2);
        if (soi.length < 2 || (soi[0] & 0xFF) != 0xFF || (soi[1] & 0xFF) != 0xD8) {
            return 1;
        }
        long scanned = 2;
        while (scanned < MAX_SCAN_BYTES) {
            int prefix = in.read();
            scanned++;
            if (prefix < 0 || prefix != 0xFF) {
                return 1;
            }
            int marker;
            do {
                marker = in.read();
                scanned++;
            } while (marker == 0xFF); // fill bytes before the real marker
            if (marker < 0) {
                return 1;
            }
            if (marker == 0xDA || marker == 0xD9) { // SOS / EOI
                return 1;
            }
            if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) {
                continue;
            }
            int hi = in.read(), lo = in.read();
            scanned += 2;
            if (hi < 0 || lo < 0) {
                return 1;
            }
            int len = (hi << 8) | lo; // includes its own 2 length bytes
            if (len < 2 || len - 2 > MAX_SCAN_BYTES) {
                return 1;
            }
            if (marker == 0xE1) {
                byte[] payload = in.readNBytes(len - 2);
                scanned += payload.length;
                if (payload.length < 8 || payload[0] != 'E' || payload[1] != 'x'
                        || payload[2] != 'i' || payload[3] != 'f' || payload[4] != 0 || payload[5] != 0) {
                    return 1;
                }
                return tiffOrientation(payload, 6, payload.length);
            }
            long remaining = (long) len - 2;
            byte[] sink = new byte[(int) Math.min(8192, remaining)];
            while (remaining > 0) {
                int n = in.read(sink, 0, (int) Math.min(sink.length, remaining));
                if (n < 0) {
                    return 1;
                }
                remaining -= n;
                scanned += n;
            }
        }
        return 1;
    }

    private static int tiffOrientation(byte[] b, int off, int end) {
        if (off + 8 > end) {
            return 1;
        }
        boolean little;
        if (b[off] == 'I' && b[off + 1] == 'I') {
            little = true;
        } else if (b[off] == 'M' && b[off + 1] == 'M') {
            little = false;
        } else {
            return 1;
        }
        if (u16(b, off + 2, little) != 42) {
            return 1;
        }
        long at = off + u32(b, off + 4, little);
        if (at < off || at + 2 > end) {
            return 1;
        }
        int entries = u16(b, (int) at, little);
        for (int e = 0; e < entries; e++) {
            long entry = at + 2 + e * 12L;
            if (entry + 12 > end) {
                return 1;
            }
            int field = (int) entry;
            if (u16(b, field, little) != 0x0112) {
                continue;
            }
            int type = u16(b, field + 2, little);
            long count = u32(b, field + 4, little);
            if (count < 1) {
                return 1;
            }
            int value = type == 4 ? (int) u32(b, field + 8, little) : u16(b, field + 8, little);
            return value >= 1 && value <= 8 ? value : 1;
        }
        return 1;
    }

    private static int u16(byte[] b, int off, boolean little) {
        int x = b[off] & 0xFF, y = b[off + 1] & 0xFF;
        return little ? x | (y << 8) : y | (x << 8);
    }

    private static long u32(byte[] b, int off, boolean little) {
        long v0 = b[off] & 0xFFL, v1 = b[off + 1] & 0xFFL, v2 = b[off + 2] & 0xFFL, v3 = b[off + 3] & 0xFFL;
        return little ? v0 | (v1 << 8) | (v2 << 16) | (v3 << 24)
                : v3 | (v2 << 8) | (v1 << 16) | (v0 << 24);
    }

    /**
     * Transpose one bridge RGBA frame (8-byte LE {@code [width][height]} header
     * + straight RGBA quads) by EXIF {@code orientation} (2-8, the transform
     * that turns stored pixels upright). Returns {@code frame} unchanged for
     * orientation 1 or a frame whose header does not match its length.
     */
    static byte[] orientFrame(byte[] frame, int orientation) {
        if (orientation < 2 || orientation > 8 || frame == null || frame.length < 8) {
            return frame;
        }
        int w = readLe(frame, 0), h = readLe(frame, 4);
        if (w <= 0 || h <= 0 || 8L + (long) w * h * 4L > frame.length) {
            return frame;
        }
        boolean swapped = orientation >= 5;
        int nw = swapped ? h : w, nh = swapped ? w : h;
        byte[] out = new byte[8 + w * h * 4];
        writeLe(out, 0, nw);
        writeLe(out, 4, nh);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int dx, dy;
                switch (orientation) {
                    case 2 -> { dx = w - 1 - x; dy = y; }
                    case 3 -> { dx = w - 1 - x; dy = h - 1 - y; }
                    case 4 -> { dx = x; dy = h - 1 - y; }
                    case 5 -> { dx = y; dy = x; }
                    case 6 -> { dx = h - 1 - y; dy = x; }
                    case 7 -> { dx = h - 1 - y; dy = w - 1 - x; }
                    default -> { dx = y; dy = w - 1 - x; } // 8
                }
                int src = 8 + (y * w + x) * 4;
                int dst = 8 + (dy * nw + dx) * 4;
                out[dst] = frame[src];
                out[dst + 1] = frame[src + 1];
                out[dst + 2] = frame[src + 2];
                out[dst + 3] = frame[src + 3];
            }
        }
        return out;
    }

    private static int readLe(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    private static void writeLe(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }
}
