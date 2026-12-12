import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfRenderer;
import stirling.software.jpdfium.model.ColorType;

/**
 * Equivalence check: prints combined-image dimensions + pixel hash and
 * writes the multi-page TIFF to the given path for byte comparison.
 * Usage: StreamCheck <fixture.pdf> <dpi> <tiffOut>
 */
public class StreamCheck {
    public static void main(String[] args) throws Exception {
        float dpi = Float.parseFloat(args[1]);
        try (PdfDocument doc = PdfDocument.open(Path.of(args[0]))) {
            PdfRenderer renderer = doc.renderer();
            List<Integer> indices = new ArrayList<>();
            indices.add(-1);
            for (int i = 0; i < doc.pageCount(); i++) {
                indices.add(i);
            }
            indices.add(999_999);
            indices.add(1);
            BufferedImage combined = renderer.renderCombinedImage(indices, dpi, ColorType.RGB);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (int y = 0; y < combined.getHeight(); y++) {
                for (int x = 0; x < combined.getWidth(); x++) {
                    int rgb = combined.getRGB(x, y);
                    md.update((byte) (rgb >> 16));
                    md.update((byte) (rgb >> 8));
                    md.update((byte) rgb);
                }
            }
            System.out.println("combined " + combined.getWidth() + "x" + combined.getHeight()
                    + " sha256=" + HexFormat.of().formatHex(md.digest()));
            renderer.renderToMultiPageTiff(Path.of(args[2]), dpi);
            byte[] tiff = java.nio.file.Files.readAllBytes(Path.of(args[2]));
            System.out.println("tiff bytes=" + tiff.length
                    + " sha256=" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(tiff)));
        }
    }
}
