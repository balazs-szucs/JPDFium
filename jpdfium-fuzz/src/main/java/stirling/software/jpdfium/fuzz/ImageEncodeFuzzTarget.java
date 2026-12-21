package stirling.software.jpdfium.fuzz;

import stirling.software.jpdfium.PdfImageIO;
import stirling.software.jpdfium.model.ImageFormat;

import java.awt.image.BufferedImage;
import java.io.IOException;

/**
 * Jazzer target for the image decode plus multi-format encode paths.
 *
 * <p>Writing several formats from one decoded image gives the encoders
 * malformed-but-decodable rasters that a plain decode-only target would never
 * reach. Unsupported encoders are expected and ignored.
 */
public final class ImageEncodeFuzzTarget {

    private static final ImageFormat[] FORMATS = {
        ImageFormat.PNG, ImageFormat.JPEG, ImageFormat.BMP, ImageFormat.TIFF, ImageFormat.WEBP,
        ImageFormat.JPEG2000
    };

    private ImageEncodeFuzzTarget() {}

    public static void fuzzerTestOneInput(byte[] data) {
        if (data.length < 4) {
            return;
        }

        try {
            BufferedImage image = PdfImageIO.read(data);
            if (image == null) {
                return;
            }
            if (image.getWidth() > 256 || image.getHeight() > 256) {
                image.flush();
                return;
            }

            int quality = 10 + Math.floorMod(FuzzHash.fnv1a(data), 91);
            for (ImageFormat format : FORMATS) {
                try {
                    byte[] encoded = PdfImageIO.writeToBytes(image, format, quality);
                    if (encoded.length == 0 || !FuzzHash.hasImageMagic(format, encoded)) {
                        image.flush();
                        throw new AssertionError("writeToBytes produced invalid magic for " + format);
                    }
                } catch (IOException | IllegalArgumentException | UnsupportedOperationException expected) {
                    // Format unavailable in this environment.
                }
            }
            image.flush();
        } catch (IOException | IllegalArgumentException expected) {
            // Malformed image data and unsupported input formats take this path.
        }
    }
}
