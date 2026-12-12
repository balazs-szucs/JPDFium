package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;

import stirling.software.jpdfium.internal.ImageCodecs;
import stirling.software.jpdfium.model.ImageFormat;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;

/**
 * An image extracted from a PDF page.
 *
 * <p>Byte fields, precisely:
 * <ul>
 *   <li>{@code rawBytes}: the encoded stream as stored in the PDF
 *       ({@code FPDFImageObj_GetImageDataRaw}). For {@code DCTDecode} this is the
 *       JPEG file bytes; for {@code JPXDecode} the JPEG 2000 codestream.
 *       PDFium strips ASCII85/ASCIIHex pre-filters before reporting raw data,
 *       so a wrapped stream may differ byte-for-byte from the file stream.
 *       {@code null} only when the stream could not be read.</li>
 *   <li>{@code decodedBytes}: stored-orientation pixels, never placement-transformed.
 *       When {@code decodedIsNormalizedBitmap} is true (the normal case) this is the
 *       {@code FPDFImageObj_GetBitmap} normalised bitmap: palette expanded, {@code /Decode}
 *       applied, DeviceCMYK converted to RGB, 1-bit expanded to 8-bit, row stride in
 *       {@code bitsPerPixel} order (BGR for RGB-like spaces, one byte per sample for
 *       gray). SMask alpha is <em>not</em> composited here; see {@code hasTransparency}.
 *       When false, it is the raw decoded samples ({@code FPDFImageObj_GetImageDataDecoded}:
 *       no {@code /Decode}, no palette expansion, still in the stored colour space).</li>
 *   <li>{@code renderedBytes}: {@code FPDFImageObj_GetRenderedBitmap} pixels: BGRA,
 *       stride {@code width * 4}, placement transform applied, SMask/mask alpha
 *       composited (RGB may be zeroed where alpha is 0). This matches a page render
 *       of the placement, not the stored image. {@code null} when unavailable.</li>
 * </ul>
 *
 * <p>{@code bitsPerPixel} and {@code colorSpace} describe the stored image
 * (from {@code FPDFImageObj_GetImageMetadata}, with bits-per-pixel corrected from
 * the decoded-sample length where PDFium's metadata is known to under-report,
 * e.g. DeviceCMYK and 16-bit gray). {@code bounds} are page-space for top-level
 * images and form-space for images nested in a form XObject.
 * {@code objectIndex} is the index within the immediate parent (page or form).
 */
public record ExtractedImage(
        int index,
        int pageIndex,
        int objectIndex,
        int width,
        int height,
        int bitsPerPixel,
        ColorSpaceType colorSpace,
        String filter,
        Rect bounds,
        byte[] rawBytes,
        byte[] decodedBytes,
        List<String> filters,
        boolean hasTransparency,
        byte[] renderedBytes,
        boolean decodedIsNormalizedBitmap
) {
    public ExtractedImage {
        filters = filters == null ? List.of() : Collections.unmodifiableList(new java.util.ArrayList<>(filters));
    }

    @Deprecated(since = "1.3.4", forRemoval = true)
    public ExtractedImage(int index, int pageIndex, int objectIndex, int width, int height,
                          int bitsPerPixel, ColorSpaceType colorSpace, String filter, Rect bounds,
                          byte[] rawBytes, byte[] decodedBytes) {
        this(index, pageIndex, objectIndex, width, height, bitsPerPixel, colorSpace, filter,
                bounds, rawBytes, decodedBytes,
                filter == null || "none".equals(filter) ? List.of() : List.of(filter),
                false, null, false);
    }

    public BufferedImage toBufferedImage() {
        try {
            if (decodedBytes != null && decodedBytes.length > 0 && width > 0 && height > 0) {
                BufferedImage img = decodedIsNormalizedBitmap
                        ? fromNormalizedBitmap(decodedBytes)
                        : fromStoredSamples(decodedBytes);
                if (img != null) return img;
            }
            if (renderedBytes != null && renderedBytes.length > 0 && width > 0 && height > 0) {
                BufferedImage img = fromBgraLike(renderedBytes, 4);
                if (img != null) return img;
            }
            if (rawBytes != null && rawBytes.length > 0) {
                try {
                    return ImageCodecs.decodeImage(rawBytes);
                } catch (IOException | RuntimeException _) {}
            }
        } catch (RuntimeException _) {
        }
        return new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
    }

    private BufferedImage fromNormalizedBitmap(byte[] px) {
        int stride = strideOf(px);
        if (stride <= 0) return null;
        long bytesPerPixel = stride;
        if (stride == width) {
            if (px.length < (long) stride * height) return null;
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                int v = px[y * stride + x] & 0xFF;
                img.setRGB(x, y, (255 << 24) | (v << 16) | (v << 8) | v);
            }
            return img;
        }
        if (bytesPerPixel == (long) width * 3) return fromBgraLike(px, 3, stride);
        if (bytesPerPixel == (long) width * 4) return fromBgraLike(px, 4, stride);
        return null;
    }

    /** Stored decoded samples: no Decode/palette applied */
    private BufferedImage fromStoredSamples(byte[] px) {
        if (bitsPerPixel == 32 && colorSpace == ColorSpaceType.DEVICE_RGB
                && px.length >= (long) width * height * 4) {
            return fromBgraLike(px, 4);
        }
        return switch (colorSpace) {
            case DEVICE_GRAY, CAL_GRAY, LAB -> fromGraySamples(px);
            case DEVICE_CMYK -> fromCmykSamples(px);
            case DEVICE_RGB, CAL_RGB, ICC_BASED -> fromRgbSamples(px);
            default -> fromBgraLike(px, 4) != null ? fromBgraLike(px, 4) : fromGraySamples(px);
        };
    }

    private BufferedImage fromGraySamples(byte[] px) {
        if (bitsPerPixel == 8 && px.length >= (long) width * height) {
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < width * height; i++) {
                int v = px[i] & 0xFF;
                img.setRGB(i % width, i / width, (255 << 24) | (v << 16) | (v << 8) | v);
            }
            return img;
        }
        if (bitsPerPixel == 1) {
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            int rowBytes = (width + 7) / 8;
            for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                int off = y * rowBytes + x / 8;
                int bit = off < px.length ? (px[off] >> (7 - (x % 8))) & 1 : 0;
                int v = bit * 255;
                img.setRGB(x, y, (255 << 24) | (v << 16) | (v << 8) | v);
            }
            return img;
        }
        if (bitsPerPixel == 16 && px.length >= (long) width * height * 2) {
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < width * height; i++) {
                int v = px[i * 2] & 0xFF;
                img.setRGB(i % width, i / width, (255 << 24) | (v << 16) | (v << 8) | v);
            }
            return img;
        }
        return null;
    }

    private BufferedImage fromRgbSamples(byte[] px) {
        int bppBytes = bitsPerPixel / 8;
        if (bppBytes != 3 && bppBytes != 4) return null;
        if (px.length < (long) width * height * bppBytes) return null;
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int off = (y * width + x) * bppBytes;
            int r = px[off] & 0xFF;
            int g = px[off + 1] & 0xFF;
            int b = px[off + 2] & 0xFF;
            int a = bppBytes == 4 ? px[off + 3] & 0xFF : 255;
            img.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
        }
        return img;
    }

    private BufferedImage fromCmykSamples(byte[] px) {
        if (bitsPerPixel != 32 || px.length < (long) width * height * 4) return null;
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
            int off = (y * width + x) * 4;
            int c = px[off] & 0xFF;
            int m = px[off + 1] & 0xFF;
            int yy = px[off + 2] & 0xFF;
            int k = px[off + 3] & 0xFF;
            int r = 255 - Math.min(255, c + k);
            int g = 255 - Math.min(255, m + k);
            int b = 255 - Math.min(255, yy + k);
            img.setRGB(x, y, (255 << 24) | (r << 16) | (g << 8) | b);
        }
        return img;
    }

    /** BGRA (4) or BGR (3) rows, honouring a padded stride when present */
    private BufferedImage fromBgraLike(byte[] px, int bytesPerPixel) {
        int stride = px.length >= (long) width * bytesPerPixel * height
                && height > 0 ? (int) Math.min(Integer.MAX_VALUE, (long) px.length / height) : width * bytesPerPixel;
        if (stride < width * bytesPerPixel) stride = width * bytesPerPixel;
        return fromBgraLike(px, bytesPerPixel, stride);
    }

    private BufferedImage fromBgraLike(byte[] px, int bytesPerPixel, int stride) {
        if (px.length < (long) stride * height) return null;
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int off = y * stride + x * bytesPerPixel;
                int b = px[off] & 0xFF;
                int g = px[off + 1] & 0xFF;
                int r = px[off + 2] & 0xFF;
                int a = bytesPerPixel == 4 ? px[off + 3] & 0xFF : 255;
                img.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return img;
    }

    private int strideOf(byte[] px) {
        if (height <= 0 || px.length == 0) return -1;
        if (px.length % height == 0) {
            long s = px.length / height;
            if (s >= width && s <= Integer.MAX_VALUE) return (int) s;
        }
        return -1;
    }

    public void save(Path path) throws IOException {
        String ext = suggestedExtension();
        if (rawBytes != null && rawBytes.length > 0 && (".jpg".equals(ext) || ".jp2".equals(ext))) {
            Files.write(path, rawBytes);
        } else {
            Files.write(path, ImageCodecs.encode(toBufferedImage(), ImageFormat.PNG, 100));
        }
    }

    public String suggestedExtension() {
        if (filter == null) return ".png";
        return switch (filter) {
            case "DCTDecode" -> ".jpg";
            case "JPXDecode" -> ".jp2";
            default -> ".png";
        };
    }
}
