package stirling.software.jpdfium.panama;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.exception.JPDFiumException;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RenderBoundsOverflowTest {

    @Test
    void rejectsOverflowingDimensionsInsteadOfWrappingLong() {
        assertThrows(JPDFiumException.class,
                () -> RenderBounds.check(1.0e10f, 1.0e10f, 36, 1_000_000L));
        assertThrows(JPDFiumException.class,
                () -> RenderBounds.check(Math.scalb(1.0f, 33), Math.scalb(1.0f, 33), 36, 1_000_000L));
        assertDoesNotThrow(() -> RenderBounds.check(612.0f, 792.0f, 72, 1_000_000L));
    }

    @Test
    void matchesMultiplyThenDivideGeometryAtBudgetBoundary() {
        // (6637.5 * 1392) / 72 truncates to 128325; precomputing 1392/72 gave 128324.
        long oldProduct = 128324L * 128324L;
        assertThrows(JPDFiumException.class,
                () -> RenderBounds.check(6637.5f, 6637.5f, 1392, oldProduct));
    }

    @Test
    void rejectsNonFinitePageDimensions() {
        assertThrows(JPDFiumException.class,
                () -> RenderBounds.check(Float.NaN, 792.0f, 72, 1_000_000L));
        assertThrows(JPDFiumException.class,
                () -> RenderBounds.check(612.0f, Float.NaN, 72, 1_000_000L));
        assertThrows(JPDFiumException.class,
                () -> RenderBounds.check(Float.POSITIVE_INFINITY, 792.0f, 72, 1_000_000L));
        assertThrows(JPDFiumException.class,
                () -> RenderBounds.check(612.0f, Float.NEGATIVE_INFINITY, 72, 1_000_000L));
    }
}
