package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.text.PageText;
import stirling.software.jpdfium.text.PdfTextExtractor;
import stirling.software.jpdfium.text.TextChar;
import stirling.software.jpdfium.text.TextLine;
import stirling.software.jpdfium.text.TextWord;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Detect reading order of text blocks on a page.
 *
 * <p>Analyzes spatial layout of text lines to classify them into regions
 * (header, body, sidebar, footnote, caption) and determine a logical reading order.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("complex-layout.pdf"))) {
 *     var blocks = PdfReadingOrder.analyze(doc, 0);
 *     for (var block : blocks) {
 *         System.out.printf("[%s] (%.0f,%.0f): %s...%n",
 *             block.region(), block.y(), block.x(),
 *             block.text().substring(0, Math.min(60, block.text().length())));
 *     }
 * }
 * }</pre>
 */
public final class PdfReadingOrder {

    private static final float DEFAULT_LINE_HEIGHT = 12f;
    private static final float MIN_COLUMN_TOLERANCE = 12f;
    private static final float MAX_COLUMN_TOLERANCE = 36f;
    private static final float COLUMN_TOLERANCE_FACTOR = 2.5f;
    private static final float SIDEBAR_MAX_WIDTH_FRACTION = 0.3f;
    private static final float SIDEBAR_CENTER_MARGIN_FRACTION = 0.15f;
    private static final float SIDEBAR_EDGE_FRACTION = 0.1f;
    private static final List<String> CAPTION_PREFIXES = List.of(
            "figure", "fig.", "table", "listing", "chart", "diagram", "exhibit", "source:");

    private PdfReadingOrder() {}

    /** Region classification based on position. */
    public enum Region {
        HEADER, BODY, SIDEBAR, FOOTNOTE, CAPTION
    }

    /** A text block with position, region classification, and reading order index. */
    public record TextBlock(int order, Region region, float x, float y, float width, float height, String text) {}

    /**
     * Analyze a single page and return text blocks in reading order.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @return text blocks sorted by reading order
     */
    public static List<TextBlock> analyze(PdfDocument doc, int pageIndex) {
        Objects.requireNonNull(doc, "doc");
        PageText pageText = PdfTextExtractor.extractPage(doc, pageIndex);
        if (pageText.lines().isEmpty()) return List.of();

        Rect bounds = pageBounds(doc, pageIndex);
        if (bounds == null) return List.of();
        return analyzePageText(pageText, bounds.x(), bounds.y(), bounds.width(), bounds.height());
    }

    /**
     * Analyze all pages.
     *
     * @param doc open PDF document
     * @return one reading-order block list per page
     */
    public static List<List<TextBlock>> analyzeAll(PdfDocument doc) {
        Objects.requireNonNull(doc, "doc");
        List<List<TextBlock>> result = new ArrayList<>();
        for (int i = 0; i < doc.pageCount(); i++) {
            result.add(analyze(doc, i));
        }
        return Collections.unmodifiableList(result);
    }

    static List<TextBlock> analyzePageText(PageText pageText, float pageWidth, float pageHeight) {
        return analyzePageText(pageText, 0f, 0f, pageWidth, pageHeight);
    }

    static List<TextBlock> analyzePageText(
            PageText pageText, float originX, float originY, float pageWidth, float pageHeight) {
        if (pageText == null || !isPositiveFinite(pageWidth) || !isPositiveFinite(pageHeight)) {
            return List.of();
        }
        List<TextLine> lines = pageText.lines();
        if (lines.isEmpty()) return List.of();

        List<LineBlock> rawBlocks = groupIntoBlocks(lines);
        List<TextBlock> result = new ArrayList<>(rawBlocks.size());
        for (LineBlock block : rawBlocks) {
            Region region = classifyRegion(block, originX, originY, pageWidth, pageHeight);
            result.add(new TextBlock(0, region, block.minX, block.minY,
                    block.maxX - block.minX, block.maxY - block.minY, block.text()));
        }

        // Headers lead, body flow (including captions) reads top-to-bottom,
        // sidebars follow, and footnotes close the page.
        result.sort(Comparator
                .<TextBlock>comparingInt(b -> regionPriority(b.region()))
                .thenComparingDouble(b -> -b.y())
                .thenComparingDouble(TextBlock::x));

        List<TextBlock> ordered = new ArrayList<>(result.size());
        for (int i = 0; i < result.size(); i++) {
            TextBlock b = result.get(i);
            ordered.add(new TextBlock(i, b.region(), b.x(), b.y(), b.width(), b.height(), b.text()));
        }
        return Collections.unmodifiableList(ordered);
    }

    private static Rect pageBounds(PdfDocument doc, int pageIndex) {
        PageBoxes boxes = doc.getPageBoxes(pageIndex);
        if (boxes == null) return null;
        Rect crop = boxes.cropBox().orElse(null);
        return crop != null ? crop : boxes.mediaBox();
    }

    private static boolean isPositiveFinite(float value) {
        return value > 0f && Float.isFinite(value);
    }

    private static int regionPriority(Region region) {
        return switch (region) {
            case HEADER -> 0;
            case BODY, CAPTION -> 1;
            case SIDEBAR -> 2;
            case FOOTNOTE -> 3;
        };
    }

    private static Region classifyRegion(
            LineBlock block, float originX, float originY, float pageW, float pageH) {
        float relMinX = block.minX - originX;
        float relMaxX = block.maxX - originX;
        float centerX = (block.minX + block.maxX) / 2f - originX;
        float centerY = (block.minY + block.maxY) / 2f - originY;
        float blockWidth = block.maxX - block.minX;

        if (centerY > pageH * 0.9f) return Region.HEADER;
        if (centerY < pageH * 0.1f) return Region.FOOTNOTE;

        boolean narrow = blockWidth < pageW * SIDEBAR_MAX_WIDTH_FRACTION;
        boolean leftEdge = centerX < pageW * SIDEBAR_CENTER_MARGIN_FRACTION
                && relMinX < pageW * SIDEBAR_EDGE_FRACTION;
        boolean rightEdge = centerX > pageW * (1f - SIDEBAR_CENTER_MARGIN_FRACTION)
                && relMaxX > pageW * (1f - SIDEBAR_EDGE_FRACTION);
        if (narrow && (leftEdge || rightEdge)) {
            return Region.SIDEBAR;
        }

        if (block.lineCount <= 3 && isCaptionText(block.text())) {
            return Region.CAPTION;
        }

        return Region.BODY;
    }

    private static boolean isCaptionText(String text) {
        String lower = text.stripLeading().toLowerCase(Locale.ROOT);
        for (String prefix : CAPTION_PREFIXES) {
            if (lower.startsWith(prefix)) {
                if (prefix.endsWith(".") || prefix.endsWith(":")) return true;
                int next = prefix.length();
                return next == lower.length() || !Character.isLetter(lower.charAt(next));
            }
        }
        return false;
    }

    private static List<LineBlock> groupIntoBlocks(List<TextLine> lines) {
        if (lines.isEmpty()) return List.of();

        List<LineSpan> spans = new ArrayList<>(lines.size());
        for (TextLine line : lines) {
            LineSpan span = lineSpan(line);
            if (span != null) spans.add(span);
        }
        if (spans.isEmpty()) return List.of();

        // Top of page first in PDF coordinates; ties read left-to-right.
        spans.sort(Comparator
                .comparingDouble(LineSpan::maxY).reversed()
                .thenComparingDouble(LineSpan::minX));

        List<LineBlock> blocks = new ArrayList<>();
        for (LineSpan span : spans) {
            float lineH = span.height() > 0f ? span.height() : DEFAULT_LINE_HEIGHT;
            float tolerance = Math.max(MIN_COLUMN_TOLERANCE,
                    Math.min(MAX_COLUMN_TOLERANCE, lineH * COLUMN_TOLERANCE_FACTOR));
            LineBlock target = null;
            for (int i = blocks.size() - 1; i >= 0; i--) {
                LineBlock candidate = blocks.get(i);
                float gap = candidate.lastY - span.maxY();
                boolean sameColumn = Math.abs(span.minX() - candidate.minX) < tolerance
                        || Math.abs(span.maxX() - candidate.maxX) < tolerance;
                boolean verticallyAdjacent = gap >= -lineH * 0.5f && gap < lineH * 2.0f;
                if (sameColumn && verticallyAdjacent) {
                    target = candidate;
                    break;
                }
            }
            if (target == null) {
                target = new LineBlock();
                blocks.add(target);
            }
            target.add(span);
        }
        return blocks;
    }

    private static LineSpan lineSpan(TextLine line) {
        float minX = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        boolean found = false;
        for (TextWord word : line.words()) {
            for (TextChar ch : word.chars()) {
                float x = ch.x();
                float y = ch.y();
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x + ch.width());
                minY = Math.min(minY, y);
                maxY = Math.max(maxY, y + ch.height());
                found = true;
            }
        }
        if (!found) return null;
        float height = maxY - minY;
        if (!(height > 0f)) height = line.height();
        if (!(height > 0f)) height = DEFAULT_LINE_HEIGHT;
        return new LineSpan(line, minX, maxX, minY, maxY, height);
    }

    private record LineSpan(
            TextLine line, float minX, float maxX, float minY, float maxY, float height) {}

    private static final class LineBlock {
        final List<TextLine> lines = new ArrayList<>();
        float minX = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        float lastY;
        int lineCount;

        void add(LineSpan span) {
            lines.add(span.line());
            this.minX = Math.min(this.minX, span.minX());
            this.maxX = Math.max(this.maxX, span.maxX());
            this.minY = Math.min(this.minY, span.minY());
            this.maxY = Math.max(this.maxY, span.maxY());
            this.lastY = span.maxY();
            lineCount++;
        }

        String text() {
            if (lines.isEmpty()) return "";
            StringBuilder sb = new StringBuilder(lines.size() * 64);
            boolean first = true;
            for (TextLine line : lines) {
                String lineText = line.text();
                if (lineText.isBlank()) continue;
                if (!first) sb.append('\n');
                sb.append(lineText);
                first = false;
            }
            return sb.toString().strip();
        }
    }
}
