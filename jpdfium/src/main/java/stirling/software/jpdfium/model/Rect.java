package stirling.software.jpdfium.model;

import java.util.Optional;

public record Rect(float x, float y, float width, float height) {

    public static Rect of(float x, float y, float w, float h) {
        return new Rect(x, y, w, h);
    }

    /** Far (right) edge: {@code x + width}. */
    public float x1() {
        return x + width;
    }

    /** Far (top) edge: {@code y + height}. */
    public float y1() {
        return y + height;
    }

    /** True when either extent is zero or negative (no area). */
    public boolean isEmpty() {
        return width <= 0 || height <= 0;
    }

    /** Covered area in square points; zero for an empty rect. */
    public float area() {
        return isEmpty() ? 0f : width * height;
    }

    public boolean intersects(Rect o) {
        return x < o.x + o.width  && x + width  > o.x
            && y < o.y + o.height && y + height > o.y;
    }

    /**
     * Smallest rect enclosing both rects. An empty rect contributes
     * nothing, so the union with an empty rect is the other rect.
     */
    public Rect union(Rect o) {
        if (isEmpty()) return o;
        if (o.isEmpty()) return this;
        float nx = Math.min(x, o.x);
        float ny = Math.min(y, o.y);
        return new Rect(nx, ny, Math.max(x1(), o.x1()) - nx, Math.max(y1(), o.y1()) - ny);
    }

    /**
     * Overlapping region, or empty when the rects are disjoint or only
     * touch at an edge (matching {@link #intersects(Rect)}).
     */
    public Optional<Rect> intersection(Rect o) {
        float nx = Math.max(x, o.x);
        float ny = Math.max(y, o.y);
        float nx1 = Math.min(x1(), o.x1());
        float ny1 = Math.min(y1(), o.y1());
        if (nx1 <= nx || ny1 <= ny) return Optional.empty();
        return Optional.of(new Rect(nx, ny, nx1 - nx, ny1 - ny));
    }

    /** Rect grown (or, for a negative amount, shrunk) by {@code by} on every side. */
    public Rect expand(float by) {
        return new Rect(x - by, y - by, width + 2 * by, height + 2 * by);
    }

    /** True when the point lies inside, far edges inclusive. Empty rects contain nothing. */
    public boolean contains(float px, float py) {
        return !isEmpty() && px >= x && px <= x1() && py >= y && py <= y1();
    }

    /** True when {@code o} lies entirely inside this rect. Empty rects contain nothing. */
    public boolean contains(Rect o) {
        return !isEmpty() && !o.isEmpty()
                && o.x >= x && o.y >= y && o.x1() <= x1() && o.y1() <= y1();
    }
}
