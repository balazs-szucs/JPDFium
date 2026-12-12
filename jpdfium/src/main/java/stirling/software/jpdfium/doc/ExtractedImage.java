package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;

import stirling.software.jpdfium.internal.ImageCodecs;
import stirling.software.jpdfium.model.ImageFormat;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * An image extracted from a PDF page.
 *
 * <p>{@code rawBytes} are the encoded stream bytes exactly as stored in
 * the PDF (the lossless copy), when PDFium reports them. {@code decodedBytes}
 * are packed BGRA pixels when {@code bitsPerPixel == 32} (the normal case:
 * rendered-bitmap extraction, or source samples converted to BGRA by the
 * extractor); otherwise they are the decoded source samples in the image's
 * own color space and depth. {@code filter} is the full filter chain,
 * comma-joined (a single filter reports just its name; {@code "none"}
 * means unfiltered). {@code colorSpace} is the image's own color space.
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
        byte[] decodedBytes
) {

    /** The image's filter chain, first-applied first; empty when unfiltered/unknown. */
    public List<String> filterChain() {
        if (filter == null || filter.isBlank() || filter.equals("none") || filter.equals("unknown")) {
            return List.of();
        }
        List<String> chain = new ArrayList<>();
        for (String part : filter.split(",")) {
            String name = part.trim();
            if (!name.isEmpty()) chain.add(name);
        }
        return List.copyOf(chain);
    }

    /**
     * True when {@code rawBytes} are a standalone usable codestream: exactly
     * one filter, DCTDecode (a JPEG file) or JPXDecode (a JPEG 2000
     * codestream). Chained encodings (e.g. ASCII85-wrapped JPEG) are not a
     * raw copy, and neither are losslessly-decoded single filters such as
     * FlateDecode/CCITT/JBIG2, whose bytes are not standalone image files.
     */
    boolean isLosslessRawCopy() {
        List<String> chain = filterChain();
        if (chain.size() != 1) return false;
        return chain.get(0).equals("DCTDecode") || chain.get(0).equals("JPXDecode");
    }

    public BufferedImage toBufferedImage() {
        if (decodedBytes == null || decodedBytes.length == 0 || width <= 0 || height <= 0) {
            // Decode raw bytes through the active codec (libvips when
            // present, ImageIO otherwise) as a last resort. Only a
            // single-filter DCT/JPX stream is a standalone codestream;
            // chained or losslessly-filtered bytes are not decodable here.
            if (rawBytes != null && rawBytes.length > 0 && isLosslessRawCopy()) {
                try {
                    return ImageCodecs.decodeImage(rawBytes);
                } catch (IOException | RuntimeException _) {}
            }
            return new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        }
        // Packed gray samples (legacy/fallback-unconverted): exactly one
        // byte per pixel at 8 bits per pixel. Length, not the bpp field
        // alone, decides: a 32bpp BGRA buffer for a gray image is 4x longer.
        if (bitsPerPixel == 8 && decodedBytes.length < (long) width * height * 4) {
            BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
            if (decodedBytes.length >= width * height) {
                img.getRaster().setDataElements(0, 0, width, height, decodedBytes);
            }
            return img;
        }
        // Packed BGRA (the extractor's normalized form).
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        int stride = width * 4;
        if (decodedBytes.length < stride * height) {
            return img;
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int off = y * stride + x * 4;
                int b = decodedBytes[off] & 0xFF;
                int g = decodedBytes[off + 1] & 0xFF;
                int r = decodedBytes[off + 2] & 0xFF;
                int a = decodedBytes[off + 3] & 0xFF;
                img.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
            }
        }
        return img;
    }

    public void save(Path path) throws IOException {
        if (rawBytes != null && rawBytes.length > 0 && isLosslessRawCopy()) {
            // Byte-identical stream copy: the file is the embedded JPEG /
            // JPEG 2000 codestream itself, not a re-encode.
            Files.write(path, rawBytes);
        } else {
            Files.write(path, ImageCodecs.encode(toBufferedImage(), ImageFormat.PNG, 100));
        }
    }

    /**
     * Extension of the file {@link #save(Path)} writes: {@code .jpg} /
     * {@code .jp2} only when the byte-identical raw copy will be written
     * (single-filter DCT/JPX), otherwise {@code .png}.
     */
    public String suggestedExtension() {
        List<String> chain = filterChain();
        if (chain.size() == 1) {
            return switch (chain.get(0)) {
                case "DCTDecode" -> ".jpg";
                case "JPXDecode" -> ".jp2";
                default -> ".png";
            };
        }
        return ".png";
    }
}
