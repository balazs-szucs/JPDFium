package stirling.software.jpdfium.fuzz;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfImageIO;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.ColorType;
import stirling.software.jpdfium.model.ImageFormat;

import java.awt.image.BufferedImage;
import java.io.IOException;

/**
 * Jazzer target for PDF rendering across colour types and output formats.
 *
 * <p>The input bytes choose the render parameters, so the fuzzer explores the
 * RGB, ARGB, grayscale, and binary paths without assuming every seed can render
 * every format.
 */
public final class PdfRenderFuzzTarget {

    private static final ImageFormat[] FORMATS = {
        ImageFormat.PNG, ImageFormat.JPEG, ImageFormat.BMP, ImageFormat.TIFF, ImageFormat.WEBP
    };
    private static final ColorType[] COLORS = ColorType.values();

    private PdfRenderFuzzTarget() {}

    public static void fuzzerTestOneInput(byte[] data) {
        FuzzResources.initializeBaseline();
        if (data.length < 8) {
            return;
        }

        int hash = FuzzHash.fnv1a(data);
        try (PdfDocument document = PdfDocument.open(data)) {
            if (document.pageCount() <= 0) {
                return;
            }
            try (PdfPage page = document.page(0)) {
                ImageFormat format = FORMATS[Math.floorMod(hash, FORMATS.length)];
                ColorType color = COLORS[Math.floorMod(hash >>> 4, COLORS.length)];
                int dpi = 18 + Math.floorMod(hash >>> 8, 30);
                int quality = 10 + Math.floorMod(hash >>> 16, 91);

                byte[] rendered = page.renderToBytes(dpi, format, quality, color);
                if (rendered != null && rendered.length > 0 && !FuzzHash.hasImageMagic(format, rendered)) {
                    throw new AssertionError("renderToBytes returned invalid magic for " + format);
                }

                BufferedImage image = page.renderImage(dpi, color);
                if (image != null) {
                    if (image.getWidth() <= 512 && image.getHeight() <= 512) {
                        byte[] encoded = PdfImageIO.writeToBytes(image, format, quality);
                        if (encoded.length == 0 || !FuzzHash.hasImageMagic(format, encoded)) {
                            image.flush();
                            throw new AssertionError("writeToBytes returned invalid output for " + format);
                        }
                    }
                    image.flush();
                }
            }
        } catch (JPDFiumException | IllegalArgumentException | UnsupportedOperationException | IOException expected) {
            // Malformed input, invalid documents, and unsupported encoders
            // take this path.
        } finally {
            FuzzResources.assertNoLeak();
        }
    }
}
