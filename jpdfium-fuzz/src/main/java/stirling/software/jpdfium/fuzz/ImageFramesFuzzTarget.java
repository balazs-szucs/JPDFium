package stirling.software.jpdfium.fuzz;

import stirling.software.jpdfium.PdfImageIO;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;

/**
 * Jazzer target for multi-frame image decode and composition.
 *
 * <p>Exercises the frame-count guard, multi-page TIFF encoding, and vertical
 * composition. Inputs are bounded before the more expensive encode steps so a
 * single seed cannot turn the run into an out-of-memory test.
 */
public final class ImageFramesFuzzTarget {

    private ImageFramesFuzzTarget() {}

    public static void fuzzerTestOneInput(byte[] data) {
        if (data.length < 4) {
            return;
        }

        try {
            List<BufferedImage> frames = PdfImageIO.readAllFrames(data);
            if (frames == null || frames.isEmpty() || frames.size() > 8) {
                flush(frames);
                return;
            }

            long pixels = 0;
            for (BufferedImage frame : frames) {
                if (frame == null) {
                    continue;
                }
                pixels += (long) frame.getWidth() * frame.getHeight();
            }
            if (pixels > 1_000_000L) {
                flush(frames);
                return;
            }

            if (frames.size() > 1) {
                byte[] tiff = PdfImageIO.writeMultiPageTiffToBytes(frames);
                List<BufferedImage> reopened = PdfImageIO.readAllFrames(tiff);
                try {
                    if (reopened == null || reopened.size() != frames.size()) {
                        flush(frames);
                        throw new AssertionError(
                                "multi-page TIFF round-trip frame count mismatch: expected "
                                        + frames.size()
                                        + ", got "
                                        + (reopened == null ? "null" : reopened.size()));
                    }
                } finally {
                    flush(reopened);
                }
            }
            BufferedImage combined = PdfImageIO.combineVertically(frames);
            if (combined != null) {
                combined.flush();
            }
            flush(frames);
        } catch (IOException | IllegalArgumentException expected) {
            // Malformed image data and unsupported multi-frame formats take
            // this path.
        }
    }

    private static void flush(List<BufferedImage> frames) {
        if (frames == null) {
            return;
        }
        for (BufferedImage frame : frames) {
            if (frame != null) {
                frame.flush();
            }
        }
    }
}
