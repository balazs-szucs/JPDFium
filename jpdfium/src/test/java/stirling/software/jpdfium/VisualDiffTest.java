package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;

import org.junit.jupiter.api.Test;

/* The render-oracle disagreement metric: a pixel counts only when it has no near match in the other image's 3x3 neighbourhood, in either direction. */
class VisualDiffTest {

    private static final int WHITE = 0xFFFFFF;
    private static final int BLACK = 0x000000;

    private static BufferedImage page(int barX) {
        BufferedImage img = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < img.getHeight(); y++) {
            for (int x = 0; x < img.getWidth(); x++) {
                img.setRGB(x, y, WHITE);
            }
        }
        if (barX >= 0) {
            for (int y = 10; y < 20; y++) {
                for (int x = barX; x < barX + 20; x++) {
                    img.setRGB(x, y, BLACK);
                }
            }
        }
        return img;
    }

    private static BufferedImage solid(int rgb) {
        BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 8; y++) {
            for (int x = 0; x < 8; x++) {
                img.setRGB(x, y, rgb);
            }
        }
        return img;
    }

    @Test
    void identicalImagesDisagreeNowhere() {
        assertEquals(0.0d, VisualDiff.disagreementRate(page(10), page(10), 8), 0.0d);
    }

    @Test
    void onePixelShiftIsForgivenUnlikeStrictCompare() {
        BufferedImage before = page(10);
        BufferedImage shifted = page(11);
        // Strict pixel-to-pixel compare flags the two bar edges...
        assertTrue(VisualDiff.compare(before, shifted).changedFraction() > 0.0d);
        // ...but every shifted pixel has a near match one pixel away.
        assertEquals(0.0d, VisualDiff.disagreementRate(before, shifted, 8), 0.0d);
        assertEquals(0.0d, VisualDiff.disagreementRate(shifted, before, 8), 0.0d);
    }

    @Test
    void missingBarCountsItsArea() {
        // Bar is 20x10 of 40x30 = 1/6 of pixels. Background pixels in the bar-less image still find white neighbours in the other, so the worse direction is exactly the missing bar share.
        double rate = VisualDiff.disagreementRate(page(10), page(-1), 8);
        assertEquals(200.0d / 1200.0d, rate, 1e-9d);
    }

    @Test
    void toleranceBoundsNearMatches() {
        BufferedImage base = solid(0x808080);
        BufferedImage within8 = solid(0x888888);
        assertEquals(0.0d, VisualDiff.disagreementRate(base, within8, 8), 0.0d);
        assertEquals(1.0d, VisualDiff.disagreementRate(base, within8, 7), 0.0d);
    }

    @Test
    void rejectsMismatchedSizesAndBadTolerance() {
        assertThrows(IllegalArgumentException.class,
                () -> VisualDiff.disagreementRate(page(10), solid(WHITE), 8));
        assertThrows(IllegalArgumentException.class,
                () -> VisualDiff.disagreementRate(page(10), page(11), -1));
        assertThrows(IllegalArgumentException.class,
                () -> VisualDiff.disagreementRate(page(10), page(11), 256));
    }
}
