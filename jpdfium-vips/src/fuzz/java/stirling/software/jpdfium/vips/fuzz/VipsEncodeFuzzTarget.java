package stirling.software.jpdfium.vips.fuzz;

import app.photofox.vipsffm.Vips;
import app.photofox.vipsffm.VipsError;
import stirling.software.jpdfium.internal.PixelFormat;
import stirling.software.jpdfium.internal.RenderedPageView;
import stirling.software.jpdfium.model.ImageFormat;
import stirling.software.jpdfium.vips.VipsAvailability;
import stirling.software.jpdfium.vips.VipsEncodeOptions;
import stirling.software.jpdfium.vips.VipsEncoder;
import stirling.software.jpdfium.vips.VipsFormat;
import stirling.software.jpdfium.vips.VipsImageCodec;
import stirling.software.jpdfium.vips.VipsUnavailableException;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Jazzer target for libvips encoding paths: {@link VipsImageCodec#encodeFrame},
 * {@link VipsEncoder#encodeToBytes}, and multi-page TIFF streaming.
 */
public final class VipsEncodeFuzzTarget {

    private static final boolean AVAILABLE;
    private static final VipsImageCodec CODEC = new VipsImageCodec();
    private static final int[] IMAGE_TYPES = {
        BufferedImage.TYPE_INT_RGB,
        BufferedImage.TYPE_INT_ARGB,
        BufferedImage.TYPE_BYTE_GRAY,
        BufferedImage.TYPE_BYTE_BINARY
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

    private VipsEncodeFuzzTarget() {}

    @SuppressWarnings("EnumOrdinal")
    public static void fuzzerTestOneInput(byte[] data) {
        if (!AVAILABLE || data.length < 8) {
            return;
        }

        int mode = data[0] & 0x03;
        int fmtIdx = data[1] & 0xFF;
        int quality = (data[2] & 0xFF) % 105;
        int effort = (data[3] & 0x0F) - 1;
        boolean lossless = (data[4] & 0x01) != 0;
        int bitdepth = switch ((data[4] >>> 1) & 0x03) {
            case 0 -> 8;
            case 1 -> 10;
            case 2 -> 12;
            default -> 16;
        };

        try {
            if (mode == 0) {
                ImageFormat[] fmts = ImageFormat.values();
                ImageFormat fmt = fmts[fmtIdx % fmts.length];
                byte[] frame = Arrays.copyOfRange(data, 5, data.length);
                CODEC.encodeFrame(frame, fmt, quality);
            } else if (mode == 1) {
                int w = 1 + ((data[5] & 0xFF) % 64);
                int h = 1 + ((data[6] & 0xFF) % 64);
                int bytesNeeded = w * h * 4;
                if (data.length - 8 < bytesNeeded) {
                    return;
                }
                VipsFormat fmt = VipsFormat.values()[fmtIdx % VipsFormat.values().length];
                if (!VipsAvailability.isFormatAvailable(fmt)) {
                    return;
                }
                int clampedEffort = Math.min(effort, 2);
                VipsEncodeOptions opts = VipsEncodeOptions.builder(fmt)
                        .quality(quality)
                        .lossless(lossless)
                        .effort(clampedEffort)
                        .bitdepth(bitdepth)
                        .build();
                PixelFormat pf = (data[7] & 0x01) != 0
                        ? PixelFormat.BGRA_PREMUL
                        : PixelFormat.RGBA_STRAIGHT;
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment seg = arena.allocate(bytesNeeded);
                    MemorySegment.copy(MemorySegment.ofArray(data), 8L, seg, 0L, bytesNeeded);
                    RenderedPageView view = new RenderedPageView(w, h, w * 4, 4, pf, seg, null);
                    byte[] out = VipsEncoder.encodeToBytes(view, opts);
                    if (out == null || out.length == 0) {
                        throw new IllegalStateException("empty encodeToBytes output for " + fmt);
                    }
                }
            } else {
                if (!CODEC.canEncodeMultiPageTiff()) {
                    return;
                }
                int w = 1 + ((data[5] & 0xFF) % 32);
                int h = 1 + ((data[6] & 0xFF) % 32);
                int count = 1 + ((data[7] & 0xFF) % 3);
                int type = IMAGE_TYPES[(data[4] >>> 3) % IMAGE_TYPES.length];
                boolean subimage = (data[4] & 0x80) != 0 && w >= 4 && h >= 4;
                List<BufferedImage> images = new ArrayList<>(count);
                int srcOff = 8;
                for (int i = 0; i < count; i++) {
                    BufferedImage img = new BufferedImage(
                            subimage ? w + 2 : w, subimage ? h + 2 : h, type);
                    for (int y = 0; y < img.getHeight(); y++) {
                        for (int x = 0; x < img.getWidth(); x++) {
                            int b0 = data[srcOff % data.length] & 0xFF;
                            srcOff++;
                            int rgb = (b0 << 24) | (b0 << 16) | (((b0 * 3) & 0xFF) << 8) | ((b0 * 7) & 0xFF);
                            img.setRGB(x, y, rgb);
                        }
                    }
                    images.add(subimage ? img.getSubimage(1, 1, w, h) : img);
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                float q = (data[2] & 0xFF) / 255.0f;
                CODEC.encodeMultiPageTiff(images, out, q);
                if (out.size() < 8) {
                    throw new IllegalStateException("multi-page TIFF too small: " + out.size());
                }
            }
        } catch (VipsUnavailableException
                | VipsError
                | IllegalArgumentException
                | UnsupportedOperationException
                | IOException expected) {
            // Invalid options, unsupported codec modes, and guarded inputs take this path.
        }
    }
}
