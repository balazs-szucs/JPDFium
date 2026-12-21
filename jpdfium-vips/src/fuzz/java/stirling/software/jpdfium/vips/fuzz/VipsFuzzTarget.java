package stirling.software.jpdfium.vips.fuzz;

import app.photofox.vipsffm.Vips;
import app.photofox.vipsffm.VipsError;
import stirling.software.jpdfium.model.ImageFormat;
import stirling.software.jpdfium.vips.VipsAvailability;
import stirling.software.jpdfium.vips.VipsDecoder;
import stirling.software.jpdfium.vips.VipsFormat;
import stirling.software.jpdfium.vips.VipsImageCodec;
import stirling.software.jpdfium.vips.VipsImageConverter;
import stirling.software.jpdfium.vips.VipsUnavailableException;

import java.util.Arrays;
import java.util.List;

/**
 * Jazzer target for libvips decoding, multi-frame handling, thumbnailing, and
 * encode round-trips.
 *
 * <p>Accepts either raw image bytes (so seeds decode untouched) or an optional
 * 4-byte {@code "JPVF"} prefix followed by 4 option bytes and the payload.
 */
public final class VipsFuzzTarget {

    private static final boolean AVAILABLE;
    private static final VipsImageCodec CODEC = new VipsImageCodec();
    private static final ImageFormat[] ROUNDTRIP_FORMATS = {
        ImageFormat.PNG,
        ImageFormat.JPEG,
        ImageFormat.WEBP,
        ImageFormat.TIFF,
        ImageFormat.HEIC,
        ImageFormat.AVIF,
        ImageFormat.JXL,
        ImageFormat.JPEG2000
    };

    static {
        Throwable failure = null;
        boolean available;
        try {
            available = VipsAvailability.isAvailable();
            if (available) {
                Vips.disableOperationCache();
            }
        } catch (RuntimeException | LinkageError probeError) {
            available = false;
            failure = probeError;
        }
        AVAILABLE = available;
        if (!available && Boolean.parseBoolean(System.getenv("JPDFIUM_REQUIRE_VIPS"))) {
            throw new IllegalStateException(
                    "libvips is required for this fuzz run but the availability probe failed",
                    failure);
        }
    }

    private VipsFuzzTarget() {}

    @SuppressWarnings("EnumOrdinal")
    public static void fuzzerTestOneInput(byte[] data) {
        if (!AVAILABLE || data.length < 4 || data.length > 524_288) {
            return;
        }

        byte[] payload = data;
        int optA;
        int optB;
        int optC;
        int optD;
        if (data.length >= 9
                && data[0] == 'J'
                && data[1] == 'P'
                && data[2] == 'V'
                && data[3] == 'F') {
            optA = data[4] & 0xFF;
            optB = data[5] & 0xFF;
            optC = data[6] & 0xFF;
            optD = data[7] & 0xFF;
            payload = Arrays.copyOfRange(data, 8, data.length);
        } else {
            int h = fnv1a(data);
            optA = h & 0xFF;
            optB = (h >>> 8) & 0xFF;
            optC = (h >>> 16) & 0xFF;
            optD = (h >>> 24) & 0xFF;
        }

        try {
            byte[] rgba = VipsDecoder.decodeToRgba(payload);
            int[] dims = verifyRgbaFrame(rgba);

            if ((optA & 0x01) != 0 || payload.length < 65_536) {
                List<byte[]> frames = VipsDecoder.decodeAllFrames(payload);
                if (frames == null) {
                    throw new IllegalStateException("decodeAllFrames returned null");
                }
                if (VipsDecoder.MAX_FRAMES > 0 && frames.size() > VipsDecoder.MAX_FRAMES) {
                    throw new IllegalStateException("frame count exceeded max_frames: " + frames.size());
                }
                for (byte[] frame : frames) {
                    verifyRgbaFrame(frame);
                }
            }

            if (dims[0] <= 128 && dims[1] <= 128 && (optA & 0x02) != 0) {
                ImageFormat outFmt = ROUNDTRIP_FORMATS[optB % ROUNDTRIP_FORMATS.length];
                if (CODEC.canEncode(outFmt)) {
                    int quality = 10 + (optC % 91);
                    byte[] encoded = CODEC.encodeFrame(rgba, outFmt, quality);
                    if (encoded == null || encoded.length < 12) {
                        throw new IllegalStateException("empty encodeFrame output for " + outFmt);
                    }
                    if (!hasMagic(outFmt, encoded)) {
                        throw new IllegalStateException("bad magic header for " + outFmt);
                    }
                    if (outFmt == ImageFormat.PNG || outFmt == ImageFormat.TIFF) {
                        byte[] back = VipsDecoder.decodeToRgba(encoded);
                        int[] backDims = verifyRgbaFrame(back);
                        if (backDims[0] != dims[0] || backDims[1] != dims[1]) {
                            throw new IllegalStateException(
                                    outFmt + " round-trip dimension mismatch: "
                                            + dims[0] + "x" + dims[1] + " vs "
                                            + backDims[0] + "x" + backDims[1]);
                        }
                    }
                }
            }

            if ((optA & 0x04) != 0) {
                VipsFormat thumbFmt = VipsFormat.values()[optD % VipsFormat.values().length];
                if (VipsAvailability.isFormatAvailable(thumbFmt)) {
                    int maxDim = 16 + (optC % 240);
                    int quality = 10 + (optB % 91);
                    byte[] thumb = VipsImageConverter.thumbnailImage(payload, maxDim, thumbFmt, quality);
                    if (thumb == null || thumb.length == 0) {
                        throw new IllegalStateException("empty thumbnail output for " + thumbFmt);
                    }
                }
            }
        } catch (VipsUnavailableException | VipsError | IllegalArgumentException expected) {
            // Malformed images, unsupported codecs, and guard rejections take this path.
        }
    }

    private static int[] verifyRgbaFrame(byte[] frame) {
        if (frame == null || frame.length < 8) {
            throw new IllegalStateException("missing RGBA frame header");
        }
        int w = readLeInt32(frame, 0);
        int h = readLeInt32(frame, 4);
        if (w <= 0 || h <= 0) {
            throw new IllegalStateException("invalid decoded dimensions: " + w + "x" + h);
        }
        if (VipsDecoder.MAX_IMAGE_DIMENSION > 0
                && (w > VipsDecoder.MAX_IMAGE_DIMENSION || h > VipsDecoder.MAX_IMAGE_DIMENSION)) {
            throw new IllegalStateException("decoded dimension exceeded cap: " + w + "x" + h);
        }
        long expected = 8L + (long) w * h * 4L;
        if (frame.length != expected) {
            throw new IllegalStateException(
                    "RGBA frame size mismatch for " + w + "x" + h
                            + ": expected " + expected + ", got " + frame.length);
        }
        return new int[] {w, h};
    }

    private static boolean hasMagic(ImageFormat format, byte[] b) {
        if (b.length < 12) {
            return false;
        }
        return switch (format) {
            case PNG -> u8(b, 0) == 0x89 && u8(b, 1) == 'P' && u8(b, 2) == 'N' && u8(b, 3) == 'G';
            case JPEG -> u8(b, 0) == 0xFF && u8(b, 1) == 0xD8 && u8(b, b.length - 2) == 0xFF
                    && u8(b, b.length - 1) == 0xD9;
            case WEBP -> u8(b, 0) == 'R' && u8(b, 1) == 'I' && u8(b, 2) == 'F' && u8(b, 3) == 'F'
                    && u8(b, 8) == 'W' && u8(b, 9) == 'E' && u8(b, 10) == 'B' && u8(b, 11) == 'P';
            case TIFF -> (u8(b, 0) == 'I' && u8(b, 1) == 'I' && u8(b, 2) == 42 && u8(b, 3) == 0)
                    || (u8(b, 0) == 'M' && u8(b, 1) == 'M' && u8(b, 2) == 0 && u8(b, 3) == 42);
            case HEIC, HEIF, AVIF -> u8(b, 4) == 'f' && u8(b, 5) == 't' && u8(b, 6) == 'y'
                    && u8(b, 7) == 'p';
            case JXL -> (u8(b, 0) == 0xFF && u8(b, 1) == 0x0A)
                    || (u8(b, 4) == 'J' && u8(b, 5) == 'X' && u8(b, 6) == 'L' && u8(b, 7) == ' ');
            case JPEG2000 -> (u8(b, 0) == 0 && u8(b, 1) == 0 && u8(b, 2) == 0 && u8(b, 3) == 0x0C
                    && u8(b, 4) == 'j' && u8(b, 5) == 'P' && u8(b, 6) == ' ' && u8(b, 7) == ' ')
                    || (u8(b, 0) == 0xFF && u8(b, 1) == 0x4F && u8(b, 2) == 0xFF && u8(b, 3) == 0x51);
            default -> true;
        };
    }

    private static int fnv1a(byte[] data) {
        int h = 0x811c9dc5;
        int limit = Math.min(data.length, 256);
        for (int i = 0; i < limit; i++) {
            h ^= data[i] & 0xFF;
            h *= 0x01000193;
        }
        return h;
    }

    private static int u8(byte[] b, int off) {
        return b[off] & 0xFF;
    }

    private static int readLeInt32(byte[] b, int off) {
        return (b[off] & 0xFF)
                | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16)
                | ((b[off + 3] & 0xFF) << 24);
    }
}
