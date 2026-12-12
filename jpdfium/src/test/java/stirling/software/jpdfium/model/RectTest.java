package stirling.software.jpdfium.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests for {@link Rect} record (pure Java, no native dependency). */
class RectTest {

    @Test
    void ofFactoryCreatesRect() {
        Rect r = Rect.of(1, 2, 3, 4);
        assertEquals(1f, r.x());
        assertEquals(2f, r.y());
        assertEquals(3f, r.width());
        assertEquals(4f, r.height());
    }

    @Test
    void intersectsOverlapping() {
        Rect a = Rect.of(0, 0, 10, 10);
        Rect b = Rect.of(5, 5, 10, 10);
        assertTrue(a.intersects(b));
        assertTrue(b.intersects(a));
    }

    @Test
    void intersectsContained() {
        Rect outer = Rect.of(0, 0, 100, 100);
        Rect inner = Rect.of(10, 10, 5, 5);
        assertTrue(outer.intersects(inner));
        assertTrue(inner.intersects(outer));
    }

    @Test
    void noIntersectSeparatedHorizontally() {
        Rect a = Rect.of(0, 0, 5, 5);
        Rect b = Rect.of(10, 0, 5, 5);
        assertFalse(a.intersects(b));
        assertFalse(b.intersects(a));
    }

    @Test
    void noIntersectSeparatedVertically() {
        Rect a = Rect.of(0, 0, 5, 5);
        Rect b = Rect.of(0, 10, 5, 5);
        assertFalse(a.intersects(b));
        assertFalse(b.intersects(a));
    }

    @Test
    void noIntersectTouchingEdge() {
        // Edge-touching: x + width == o.x  -> NOT overlapping
        Rect a = Rect.of(0, 0, 5, 5);
        Rect b = Rect.of(5, 0, 5, 5);
        assertFalse(a.intersects(b));
    }

    @Test
    void intersectsOverlapByOnePixel() {
        Rect a = Rect.of(0, 0, 5, 5);
        Rect b = Rect.of(4.9f, 0, 5, 5);
        assertTrue(a.intersects(b));
    }

    @Test
    void recordEquality() {
        assertEquals(Rect.of(1, 2, 3, 4), Rect.of(1, 2, 3, 4));
        assertNotEquals(Rect.of(1, 2, 3, 4), Rect.of(1, 2, 3, 5));
    }

    @Test
    void zeroSizeRectInsideLargerIntersects() {
        // A zero-area point at (5,5) is inside (0,0,10,10) - still qualifies
        // because 5 < 10 && 5+0 > 0 in both axes
        Rect zero = Rect.of(5, 5, 0, 0);
        assertTrue(zero.intersects(Rect.of(0, 0, 10, 10)));
    }

    @Test
    void zeroSizeRectOutsideDoesNotIntersect() {
        Rect zero = Rect.of(15, 15, 0, 0);
        assertFalse(zero.intersects(Rect.of(0, 0, 10, 10)));
    }

    @Test
    void x1AndY1AreFarEdges() {
        Rect r = Rect.of(10, 20, 30, 40);
        assertEquals(40f, r.x1());
        assertEquals(60f, r.y1());
    }

    @Test
    void isEmptyForZeroOrNegativeExtent() {
        assertTrue(Rect.of(0, 0, 0, 10).isEmpty());
        assertTrue(Rect.of(0, 0, 10, 0).isEmpty());
        assertTrue(Rect.of(0, 0, -1, 10).isEmpty());
        assertFalse(Rect.of(0, 0, 10, 10).isEmpty());
    }

    @Test
    void areaClampsEmptyToZero() {
        assertEquals(100f, Rect.of(0, 0, 10, 10).area());
        assertEquals(0f, Rect.of(0, 0, 0, 10).area());
        assertEquals(0f, Rect.of(0, 0, -5, 10).area());
    }

    @Test
    void unionEnclosesBoth() {
        assertEquals(Rect.of(0, 0, 15, 15), Rect.of(0, 0, 10, 10).union(Rect.of(5, 5, 10, 10)));
        assertEquals(Rect.of(0, 0, 100, 100), Rect.of(0, 0, 100, 100).union(Rect.of(10, 10, 5, 5)));
    }

    @Test
    void unionWithEmptyReturnsOther() {
        Rect r = Rect.of(10, 10, 5, 5);
        assertEquals(r, Rect.of(0, 0, 0, 0).union(r));
        assertEquals(r, r.union(Rect.of(0, 0, 0, 0)));
    }

    @Test
    void intersectionOverlapping() {
        assertEquals(Rect.of(5, 5, 5, 5), Rect.of(0, 0, 10, 10).intersection(Rect.of(5, 5, 10, 10)).orElseThrow());
    }

    @Test
    void intersectionDisjointOrTouchingIsEmpty() {
        assertTrue(Rect.of(0, 0, 5, 5).intersection(Rect.of(10, 0, 5, 5)).isEmpty());
        assertTrue(Rect.of(0, 0, 5, 5).intersection(Rect.of(5, 0, 5, 5)).isEmpty());
    }

    @Test
    void expandGrowsAllSides() {
        assertEquals(Rect.of(8, 18, 34, 44), Rect.of(10, 20, 30, 40).expand(2));
        assertEquals(Rect.of(12, 22, 26, 36), Rect.of(10, 20, 30, 40).expand(-2));
    }

    @Test
    void containsPointAndRect() {
        Rect r = Rect.of(0, 0, 10, 10);
        assertTrue(r.contains(0, 0));
        assertTrue(r.contains(10, 10));
        assertTrue(r.contains(5, 5));
        assertFalse(r.contains(10.1f, 5));
        assertFalse(r.contains(-0.1f, 5));
        assertTrue(r.contains(Rect.of(2, 2, 3, 3)));
        assertFalse(r.contains(Rect.of(8, 8, 3, 3)));
    }
}
