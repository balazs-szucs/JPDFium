package stirling.software.jpdfium.text;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Serializes extracted page text to HTML (and XHTML for EPUB content
 * documents), emitting per-span {@code letter-spacing} and per-line
 * {@code word-spacing} CSS derived from glyph geometry.
 *
 * <p>PDF text-showing operators that change glyph advances (TJ array
 * adjustments, Tc character spacing and Tw word spacing) are not part of
 * the {@link TextChar} storage model; they survive extraction only as
 * positions. This writer reconstructs them from ink-box gaps:
 *
 * <ul>
 *   <li>A run of at least two consecutive inter-glyph gaps whose excess
 *       over the page's normal side-bearing gap is uniform becomes one
 *       span with {@code letter-spacing} equal to the median excess
 *       (positive TJ adjustments tighten, so tight runs emit a negative
 *       value). TJ -200 at 12pt therefore emits about {@code 2.40pt}.
 *   <li>Word gaps whose ink gap exceeds the page's normal word gap emit
 *       {@code word-spacing} on the line element equal to the median
 *       excess (e.g. Tw 6 emits about {@code 6pt}). A TJ word gap smaller
 *       than one normal space emits none: the inserted space already
 *       covers it, and the excess clamps at zero.
 *   <li>Uniformly tracked text that extraction split into single-letter
 *       words (synthetic-space glyphs between every letter) is merged
 *       back into one span instead of spaced-out letters.
 * </ul>
 *
 * <p>Baselines are page medians, not font metrics: the bearing baseline
 * is the median intra-word gap up to 0.20em and the word baseline is the
 * median word gap up to 0.40em, with fallbacks of 0.11em and
 * 0.278em + bearing respectively. Values are therefore accurate to the
 * bearing variance of the glyph pairs involved (roughly ±0.6pt at 12pt
 * for the base-14 faces probed; see the tj-html synth README).
 *
 * <p>The XHTML form is well-formed XML suitable as an EPUB 3 content
 * document; pagination/package concerns belong to the EPUB writer.
 */
public final class PdfHtmlConverter {

    /** Median excess (em) at or above which a run counts as tracked/tight. */
    private static final double TRACK_MIN_EM = 0.09;
    /** Every gap in a run must reach at least this excess (em), same sign. */
    private static final double TRACK_GAP_MIN_EM = 0.05;
    /** Run excess spread allowance: max of this (em) and a fraction of the median. */
    private static final double TRACK_UNIFORM_EM = 0.10;
    private static final double TRACK_UNIFORM_FRACTION = 0.6;
    /** A separator-less gap this far above bearings is treated as a word break. */
    private static final double SEPARATORLESS_WORD_EM = 0.20;
    /** Word-spacing is emitted only above this median excess (em). */
    private static final double WORD_SPACING_MIN_EM = 0.05;
    /** Intra-word gaps up to this (em) participate in the bearing baseline. */
    private static final double BEARING_BASELINE_MAX_EM = 0.20;
    /** Word gaps up to this (em) participate in the word baseline. */
    private static final double WORD_BASELINE_MAX_EM = 0.40;
    private static final double FALLBACK_BEARING_EM = 0.11;
    /** Advance of one space for common text faces, in em. */
    private static final double SPACE_ADVANCE_EM = 0.278;

    private PdfHtmlConverter() {}

    /** Serialize one page as a standalone HTML document. */
    public static String toHtml(PageText page) {
        return toHtml(List.of(page));
    }

    /** Serialize all pages as one HTML document, one section per page. */
    public static String toHtml(List<PageText> pages) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n<meta charset=\"utf-8\">\n");
        sb.append("<title>JPDFium HTML export</title>\n</head>\n<body>\n");
        for (PageText page : pages) {
            appendPage(sb, page);
        }
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    /** Serialize one page as a standalone XHTML (EPUB 3 content) document. */
    public static String toXhtml(PageText page) {
        return toXhtml(List.of(page));
    }

    /** Serialize all pages as one XHTML document, one section per page. */
    public static String toXhtml(List<PageText> pages) {
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
        sb.append("<html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"en\" xml:lang=\"en\">\n");
        sb.append("<head>\n<meta charset=\"utf-8\"/>\n");
        sb.append("<title>JPDFium HTML export</title>\n</head>\n<body>\n");
        for (PageText page : pages) {
            appendPage(sb, page);
        }
        sb.append("</body>\n</html>\n");
        return sb.toString();
    }

    /** Alias for {@link #toXhtml(PageText)}: an EPUB 3 chapter content document. */
    public static String toEpubXhtml(PageText page) {
        return toXhtml(page);
    }

    /** Alias for {@link #toXhtml(List)}: EPUB 3 content documents, one per page. */
    public static String toEpubXhtml(List<PageText> pages) {
        return toXhtml(pages);
    }

    // ---------- page / line emission ----------

    private static void appendPage(StringBuilder sb, PageText page) {
        Map<TextChar, Integer> charPositions = positionsByIdentity(page.chars());
        double bearingEm = bearingBaselineEm(page);
        List<LineLayout> layouts = new ArrayList<>();
        List<Double> wordGapEms = new ArrayList<>();
        for (TextLine line : page.lines()) {
            LineLayout layout = layoutLine(line, charPositions, page.chars(), bearingEm);
            layouts.add(layout);
            wordGapEms.addAll(layout.wordGapEms());
        }
        double wordBaselineEm = wordBaselineEm(wordGapEms, bearingEm);

        sb.append("<section class=\"page\" data-page-index=\"")
                .append(page.pageIndex())
                .append("\">\n");
        for (LineLayout layout : layouts) {
            appendLine(sb, layout.segments(), wordBaselineEm);
        }
        sb.append("</section>\n");
    }

    private static void appendLine(StringBuilder sb, List<Segment> segments, double wordBaselineEm) {
        sb.append("<p class=\"line\"");
        Double wordSpacing = wordSpacingPt(segments, wordBaselineEm);
        if (wordSpacing != null) {
            sb.append(" style=\"word-spacing:").append(formatPt(wordSpacing)).append("\"");
        }
        sb.append('>');
        boolean first = true;
        for (Segment segment : segments) {
            if (!first && segment.spaceBefore()) {
                sb.append(' ');
            }
            first = false;
            sb.append("<span");
            if (segment.letterSpacingPt() != null) {
                sb.append(" style=\"letter-spacing:")
                        .append(formatPt(segment.letterSpacingPt()))
                        .append('"');
            }
            sb.append('>');
            appendEscaped(sb, segment.text());
            sb.append("</span>");
        }
        sb.append("</p>\n");
    }

    /**
     * A run of glyphs emitted as one span. {@code wordGapEm} and {@code wordGapRefSizePt}
     * describe the word gap before this segment (unused for the first segment).
     */
    private record Segment(
            String text,
            Double letterSpacingPt,
            boolean spaceBefore,
            double wordGapEm,
            double wordGapRefSizePt) {}

    private record LineLayout(List<Segment> segments, List<Double> wordGapEms) {}

    // ---------- geometry model ----------

    /** One inter-glyph gap within a line. */
    private static final class Gap {
        final double gapEm;
        final double extraEm;
        /** Real (width-bearing) space separator: always a word break, never tracking. */
        final boolean realSeparator;
        /** Extractor word boundary (or real separator): a word break unless in a tracked run. */
        boolean wordBreak;
        /** Tracked/tight run this gap belongs to, or -1. */
        int runId = -1;

        Gap(double gapEm, double bearingEm, boolean realSeparator, boolean wordBreak) {
            this.gapEm = gapEm;
            this.extraEm = gapEm - bearingEm;
            this.realSeparator = realSeparator;
            this.wordBreak = wordBreak;
        }

        boolean isWordSeparator() {
            return runId < 0 && wordBreak;
        }
    }

    private static LineLayout layoutLine(
            TextLine line,
            Map<TextChar, Integer> charPositions,
            List<TextChar> pageChars,
            double bearingEm) {
        List<TextChar> glyphs = new ArrayList<>();
        List<Boolean> boundaryBefore = new ArrayList<>();
        for (TextWord word : line.words()) {
            for (int i = 0; i < word.chars().size(); i++) {
                boolean boundary = i == 0 && !glyphs.isEmpty();
                glyphs.add(word.chars().get(i));
                boundaryBefore.add(boundary);
            }
        }
        if (glyphs.isEmpty()) {
            return new LineLayout(List.of(), List.of());
        }

        List<Gap> gaps = new ArrayList<>();
        for (int i = 0; i + 1 < glyphs.size(); i++) {
            TextChar prev = glyphs.get(i);
            TextChar next = glyphs.get(i + 1);
            boolean realSep = hasRealSeparator(prev, next, charPositions, pageChars);
            gaps.add(new Gap(gapEm(prev, next), bearingEm, realSep, boundaryBefore.get(i + 1) || realSep));
        }
        markTrackedRuns(gaps);
        for (Gap gap : gaps) {
            if (gap.runId < 0 && !gap.realSeparator && gap.extraEm >= SEPARATORLESS_WORD_EM) {
                gap.wordBreak = true;
            }
        }

        List<Segment> segments = new ArrayList<>();
        List<Double> wordGapEms = new ArrayList<>();
        StringBuilder text = new StringBuilder();
        int segmentStart = 0;
        int segmentRunId = -1;
        boolean spaceBefore = false;
        double incomingGapEm = 0;
        double incomingGapRefSize = 0;
        for (int i = 0; i < glyphs.size(); i++) {
            if (i > 0) {
                Gap gap = gaps.get(i - 1);
                boolean cut = gap.isWordSeparator()
                        || (i >= 2 && gaps.get(i - 2).runId != gap.runId);
                if (cut) {
                    segments.add(new Segment(
                            text.toString(),
                            letterSpacingPt(gaps, segmentRunId, glyphs, segmentStart, i),
                            spaceBefore,
                            incomingGapEm,
                            incomingGapRefSize));
                    text.setLength(0);
                    spaceBefore = gap.isWordSeparator();
                    incomingGapEm = gap.gapEm;
                    incomingGapRefSize = refSize(glyphs.get(i - 1));
                    if (spaceBefore) {
                        wordGapEms.add(gap.gapEm);
                    }
                    segmentStart = i;
                    segmentRunId = -1;
                }
                if (segmentRunId < 0 && gap.runId >= 0 && !gap.isWordSeparator()) {
                    segmentRunId = gap.runId;
                }
            }
            text.appendCodePoint(glyphs.get(i).unicode());
        }
        segments.add(new Segment(
                text.toString(),
                letterSpacingPt(gaps, segmentRunId, glyphs, segmentStart, glyphs.size()),
                spaceBefore,
                incomingGapEm,
                incomingGapRefSize));
        return new LineLayout(segments, wordGapEms);
    }

    private static Double letterSpacingPt(
            List<Gap> gaps, int runId, List<TextChar> glyphs, int from, int toExclusive) {
        if (runId < 0) {
            return null;
        }
        List<Double> extras = new ArrayList<>();
        for (Gap gap : gaps) {
            if (gap.runId == runId) {
                extras.add(gap.extraEm);
            }
        }
        if (extras.isEmpty()) {
            return null;
        }
        return median(extras) * refSize(glyphs, from, toExclusive);
    }

    /** Assign run ids to maximal uniform same-sign excess sequences (real separators excluded). */
    private static void markTrackedRuns(List<Gap> gaps) {
        int runId = 0;
        int i = 0;
        while (i < gaps.size()) {
            Gap first = gaps.get(i);
            if (first.realSeparator || Math.abs(first.extraEm) < TRACK_GAP_MIN_EM) {
                i++;
                continue;
            }
            boolean positive = first.extraEm > 0;
            int j = i;
            List<Double> extras = new ArrayList<>();
            while (j < gaps.size()) {
                Gap gap = gaps.get(j);
                if (gap.realSeparator) break;
                boolean sameSign =
                        positive ? gap.extraEm >= TRACK_GAP_MIN_EM : gap.extraEm <= -TRACK_GAP_MIN_EM;
                if (!sameSign) break;
                extras.add(gap.extraEm);
                j++;
            }
            if (extras.size() >= 2) {
                double median = median(extras);
                double spread = max(extras) - min(extras);
                double allowance = Math.max(TRACK_UNIFORM_EM, TRACK_UNIFORM_FRACTION * Math.abs(median));
                if ((positive ? median >= TRACK_MIN_EM : median <= -TRACK_MIN_EM) && spread <= allowance) {
                    for (int k = i; k < j; k++) {
                        gaps.get(k).runId = runId;
                    }
                    runId++;
                }
            }
            i = Math.max(j, i + 1);
        }
    }

    // ---------- baselines ----------

    private static double bearingBaselineEm(PageText page) {
        List<Double> gaps = new ArrayList<>();
        for (TextLine line : page.lines()) {
            for (TextWord word : line.words()) {
                List<TextChar> chars = word.chars();
                for (int i = 0; i + 1 < chars.size(); i++) {
                    double em = gapEm(chars.get(i), chars.get(i + 1));
                    if (em <= BEARING_BASELINE_MAX_EM) {
                        gaps.add(em);
                    }
                }
            }
        }
        return gaps.isEmpty() ? FALLBACK_BEARING_EM : median(gaps);
    }

    private static double wordBaselineEm(List<Double> wordGapEms, double bearingEm) {
        List<Double> normal = new ArrayList<>();
        for (double em : wordGapEms) {
            if (em <= WORD_BASELINE_MAX_EM) {
                normal.add(em);
            }
        }
        return normal.isEmpty() ? SPACE_ADVANCE_EM + bearingEm : median(normal);
    }

    private static Double wordSpacingPt(List<Segment> segments, double wordBaselineEm) {
        List<Double> extrasEm = new ArrayList<>();
        List<Double> extrasPt = new ArrayList<>();
        for (Segment segment : segments) {
            if (segment.spaceBefore()) {
                double extraEm = segment.wordGapEm() - wordBaselineEm;
                extrasEm.add(extraEm);
                extrasPt.add(extraEm * segment.wordGapRefSizePt());
            }
        }
        if (extrasEm.isEmpty() || median(extrasEm) < WORD_SPACING_MIN_EM) {
            return null;
        }
        return median(extrasPt);
    }

    // ---------- small helpers ----------

    private static double gapEm(TextChar prev, TextChar next) {
        return (next.x() - (prev.x() + prev.width())) / refSize(prev);
    }

    private static double refSize(TextChar c) {
        if (c.fontSize() > 0) return c.fontSize();
        if (c.height() > 0) return c.height();
        return 12.0;
    }

    private static double refSize(List<TextChar> glyphs, int from, int toExclusive) {
        double sum = 0;
        int n = 0;
        for (int i = from; i < toExclusive && i < glyphs.size(); i++) {
            sum += refSize(glyphs.get(i));
            n++;
        }
        return n == 0 ? 12.0 : sum / n;
    }

    private static Map<TextChar, Integer> positionsByIdentity(List<TextChar> chars) {
        Map<TextChar, Integer> positions = new IdentityHashMap<>();
        for (int i = 0; i < chars.size(); i++) {
            positions.put(chars.get(i), i);
        }
        return positions;
    }

    /**
     * True when a width-bearing space glyph sits between the two glyphs in
     * page order. Synthetic spaces (zero width and height) do not count:
     * PDFium inserts those for tracked runs as well as word gaps.
     */
    private static boolean hasRealSeparator(
            TextChar prev,
            TextChar next,
            Map<TextChar, Integer> positions,
            List<TextChar> pageChars) {
        Integer a = positions.get(prev);
        Integer b = positions.get(next);
        if (a == null || b == null) {
            return false;
        }
        int from = Math.min(a, b);
        int to = Math.max(a, b);
        for (int i = from + 1; i < to; i++) {
            TextChar between = pageChars.get(i);
            if (Character.isWhitespace(between.unicode())
                    && (between.width() > 0 || between.height() > 0)) {
                return true;
            }
        }
        return false;
    }

    private static double median(List<Double> values) {
        if (values.isEmpty()) return 0;
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(mid) : (sorted.get(mid - 1) + sorted.get(mid)) / 2.0;
    }

    private static double min(List<Double> values) {
        double result = Double.POSITIVE_INFINITY;
        for (double v : values) result = Math.min(result, v);
        return result;
    }

    private static double max(List<Double> values) {
        double result = Double.NEGATIVE_INFINITY;
        for (double v : values) result = Math.max(result, v);
        return result;
    }

    private static String formatPt(double pt) {
        double rounded = Math.round(pt * 100.0) / 100.0;
        if (rounded == 0) rounded = 0; // avoid "-0.00"
        return String.format(Locale.ROOT, "%.2fpt", rounded);
    }

    private static void appendEscaped(StringBuilder sb, String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                default -> sb.append(c);
            }
        }
    }
}
