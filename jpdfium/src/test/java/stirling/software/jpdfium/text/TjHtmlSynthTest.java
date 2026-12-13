package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TJ/Tc/Tw adjustments emitted as letter-spacing / word-spacing CSS
 * by {@link PdfHtmlConverter}. Integration case uses the synth trio under
 * synth/tj-html/; unit cases construct TextChar geometry directly.
 */
class TjHtmlSynthTest {

    private static final Pattern LINE_PATTERN =
            Pattern.compile("<p class=\"line\"(?: style=\"word-spacing:(-?[\\d.]+)pt\")?>(.*?)</p>");
    private static final Pattern SPAN_PATTERN =
            Pattern.compile("<span(?: style=\"letter-spacing:(-?[\\d.]+)pt\")?>(.*?)</span>");

    private record Span(Double letterSpacingPt, String text) {}

    private record Line(Double wordSpacingPt, List<Span> spans) {}

    // ---------- integration: synth trio ----------

    @Test
    void synthTjHtmlMatchesExpectedHtml() throws Exception {
        String expected = resourceText("/synth/tj-html/expected.html");
        PageText page = extractSynth();
        assertEquals(expected.replace("\r\n", "\n"), PdfHtmlConverter.toHtml(page).replace("\r\n", "\n"));
    }

    @Test
    void synthTjAdjustmentsBecomeCssSpacingWithinTolerance() throws Exception {
        List<Line> lines = parseLines(PdfHtmlConverter.toHtml(extractSynth()));
        assertEquals(9, lines.size());

        // 1: normal text, no spacing CSS.
        assertNull(lines.get(0).wordSpacingPt());
        assertSpans(lines.get(0), 0, new Span(null, "Hello"), new Span(null, "world"));

        // 2: TJ -200 uniform tracking -> +2.40pt letter-spacing, one merged span.
        // Ink geometry recovers TJ values to bearing variance; tolerance is 0.75pt.
        assertSpans(lines.get(1), 0.75, new Span(2.40, "Hello"));

        // 3: TJ -400 heading -> +4.80pt.
        assertSpans(lines.get(2), 0.75, new Span(4.80, "SPACED"));

        // 4: TJ +150 tight kerning -> -1.80pt letter-spacing.
        assertSpans(lines.get(3), 0.75, new Span(-1.80, "AVance"));

        // 5: TJ -450 word gap (5.40pt) minus one normal space (3.336pt) -> ~2.06pt word-spacing.
        assertWordSpacing(lines.get(4), 2.06, 0.75);
        assertSpans(lines.get(4), 0, new Span(null, "Hello"), new Span(null, "world"));

        // 6: TJ -250 word gap (3.00pt) is narrower than a normal space -> no word-spacing.
        assertNull(lines.get(5).wordSpacingPt());
        assertSpans(lines.get(5), 0, new Span(null, "Hello"), new Span(null, "world"));

        // 7: Tw 6 -> ~6pt word-spacing.
        assertWordSpacing(lines.get(6), 6.0, 0.75);

        // 8: Tc 2 -> ~2pt letter-spacing.
        assertSpans(lines.get(7), 0.75, new Span(2.0, "Tracked"));

        // 9: TJ -120 small tracking -> +1.44pt, still emitted as letter-spacing.
        assertSpans(lines.get(8), 0.75, new Span(1.44, "Hello"));
    }

    @Test
    void xhtmlOutputIsWellFormedForEpub() throws Exception {
        String xhtml = PdfHtmlConverter.toEpubXhtml(extractSynth());
        assertTrue(xhtml.startsWith("<?xml version=\"1.0\" encoding=\"utf-8\"?>"));
        assertTrue(xhtml.contains("<html xmlns=\"http://www.w3.org/1999/xhtml\""));
        assertTrue(xhtml.contains("<meta charset=\"utf-8\"/>"));
        assertTrue(xhtml.contains("letter-spacing:"), "tracked spans must carry CSS in XHTML too");
    }

    // ---------- unit: constructed geometry ----------

    @Test
    void uniformTrackedRunEmitsMedianLetterSpacing() {
        PageText page = pageOf(List.of(
                lineOf(wordOf(glyphs("Hello", 72f, 6f, 12f, 1.2f))),
                lineOf(wordOf(glyphs("Hello", 72f, 6f, 12f, 3.6f)))));
        List<Line> lines = parseLines(PdfHtmlConverter.toHtml(page));
        assertSpans(lines.get(0), 0, new Span(null, "Hello"));
        // Bearing baseline is 1.2pt (0.1em); tracked gaps are 3.6pt -> +2.40pt exactly.
        assertSpans(lines.get(1), 0, new Span(2.40, "Hello"));
    }

    @Test
    void tightRunEmitsNegativeLetterSpacing() {
        PageText page = pageOf(List.of(
                lineOf(wordOf(glyphs("Hello", 72f, 6f, 12f, 1.2f))),
                lineOf(wordOf(glyphs("AVa", 72f, 6f, 12f, -1.2f)))));
        List<Line> lines = parseLines(PdfHtmlConverter.toHtml(page));
        // Gaps -1.2pt vs 1.2pt baseline -> -2.40pt.
        assertSpans(lines.get(1), 0, new Span(-2.40, "AVa"));
    }

    @Test
    void enlargedWordGapEmitsWordSpacing() {
        // Normal line establishes the word baseline: 0.1em bearing + 0.278em space.
        TextLine normal = twoWordsLine(4.536f);
        TextLine wide = twoWordsLine(4.536f + 6f);
        PageText page = pageOf(List.of(normal, wide));
        List<Line> lines = parseLines(PdfHtmlConverter.toHtml(page));
        assertNull(lines.get(0).wordSpacingPt());
        assertEquals(6.0, lines.get(1).wordSpacingPt(), 0.01);
    }

    @Test
    void syntheticSpacesBetweenTrackedLettersMergeIntoOneSpan() {
        List<TextChar> lineChars = new ArrayList<>();
        List<TextWord> words = new ArrayList<>();
        float x = 72f;
        for (char c : "SPACED".toCharArray()) {
            if (!lineChars.isEmpty()) {
                lineChars.add(syntheticSpace(x - 1f, 12f));
            }
            TextChar glyph = ch(c, x, 6f, 12f);
            lineChars.add(glyph);
            words.add(wordOf(List.of(glyph)));
            // Ink gap 6pt = 0.5em: 0.1em bearing + 4.8pt tracking.
            x += 6f + 6f;
        }
        TextLine normal = lineOf(wordOf(glyphs("Hello", 72f, 6f, 12f, 1.2f)));
        PageText page = pageOf(List.of(normal, new TextLine(words, 72f, 500f, 100f, 12f)), lineChars);
        List<Line> lines = parseLines(PdfHtmlConverter.toHtml(page));
        assertSpans(lines.get(1), 0, new Span(4.80, "SPACED"));
    }

    @Test
    void realSpacesAlwaysBreakTrackedRuns() {
        List<TextChar> lineChars = new ArrayList<>();
        List<TextWord> words = new ArrayList<>();
        float x = 72f;
        for (char c : "AB".toCharArray()) {
            if (!lineChars.isEmpty()) {
                lineChars.add(realSpace(x, 3.3f, 12f));
                x += 3.3f;
            }
            TextChar glyph = ch(c, x, 6f, 12f);
            lineChars.add(glyph);
            words.add(wordOf(List.of(glyph)));
            x += 6f + 3.6f;
        }
        TextLine normal = lineOf(wordOf(glyphs("Hello", 72f, 6f, 12f, 1.2f)));
        PageText page = pageOf(List.of(normal, new TextLine(words, 72f, 500f, 100f, 12f)), lineChars);
        List<Line> lines = parseLines(PdfHtmlConverter.toHtml(page));
        assertSpans(lines.get(1), 0, new Span(null, "A"), new Span(null, "B"));
    }

    @Test
    void textIsEscaped() {
        PageText page = pageOf(List.of(lineOf(wordOf(glyphs("a<&>", 72f, 6f, 12f, 1.2f)))));
        String html = PdfHtmlConverter.toHtml(page);
        assertTrue(html.contains("a&lt;&amp;&gt;"), html);
    }

    // ---------- helpers ----------

    private static PageText extractSynth() throws Exception {
        byte[] pdf;
        try (InputStream in = TjHtmlSynthTest.class.getResourceAsStream("/synth/tj-html/input.pdf")) {
            assertNotNull(in, "synth/tj-html/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return PdfTextExtractor.extractPage(doc, 0);
        }
    }

    private static String resourceText(String path) throws Exception {
        try (InputStream in = TjHtmlSynthTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path + " missing from test resources");
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing() + "\n";
        }
    }

    private static List<Line> parseLines(String html) {
        List<Line> lines = new ArrayList<>();
        Matcher lineMatcher = LINE_PATTERN.matcher(html);
        while (lineMatcher.find()) {
            String wordSpacing = lineMatcher.group(1);
            List<Span> spans = new ArrayList<>();
            Matcher spanMatcher = SPAN_PATTERN.matcher(lineMatcher.group(2));
            while (spanMatcher.find()) {
                String ls = spanMatcher.group(1);
                spans.add(new Span(ls == null ? null : rounded(Double.parseDouble(ls)), spanMatcher.group(2)));
            }
            lines.add(new Line(wordSpacing == null ? null : rounded(Double.parseDouble(wordSpacing)), spans));
        }
        return lines;
    }

    private static double rounded(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** Span texts must match exactly; letter-spacing values within {@code tolerancePt}. */
    private static void assertSpans(Line line, double tolerancePt, Span... expected) {
        assertEquals(expected.length, line.spans().size(), "span count in " + line.spans());
        for (int i = 0; i < expected.length; i++) {
            Span actual = line.spans().get(i);
            assertEquals(expected[i].text(), actual.text(), "span " + i + " text");
            if (expected[i].letterSpacingPt() == null) {
                assertNull(actual.letterSpacingPt(), "span " + i + " letter-spacing must be absent");
            } else {
                assertNotNull(actual.letterSpacingPt(), "span " + i + " letter-spacing must be present");
                assertEquals(expected[i].letterSpacingPt(), actual.letterSpacingPt(), tolerancePt);
            }
        }
    }

    private static void assertWordSpacing(Line line, double expectedPt, double tolerancePt) {
        assertNotNull(line.wordSpacingPt(), "expected word-spacing");
        assertEquals(expectedPt, line.wordSpacingPt(), tolerancePt);
    }

    private static TextChar ch(char c, float x, float w, float size) {
        return new TextChar(0, c, x, 100f, w, size, "Helvetica", size);
    }

    private static TextChar syntheticSpace(float x, float size) {
        return new TextChar(0, ' ', x, 100f, 0f, 0f, "Helvetica", size);
    }

    private static TextChar realSpace(float x, float w, float size) {
        return new TextChar(0, ' ', x, 100f, w, 0.01f, "Helvetica", size);
    }

    /** Glyphs of fixed ink width separated by a constant ink gap (points). */
    private static List<TextChar> glyphs(String s, float x, float w, float size, float gapPt) {
        List<TextChar> out = new ArrayList<>();
        float cx = x;
        for (char c : s.toCharArray()) {
            out.add(ch(c, cx, w, size));
            cx += w + gapPt;
        }
        return out;
    }

    private static TextWord wordOf(List<TextChar> chars) {
        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        for (TextChar c : chars) {
            minX = Math.min(minX, c.x());
            maxX = Math.max(maxX, c.x() + c.width());
        }
        return new TextWord(chars, minX, 100f, maxX - minX, 12f);
    }

    private static TextLine lineOf(TextWord... words) {
        return new TextLine(List.of(words), 72f, 100f, 200f, 12f);
    }

    private static TextLine twoWordsLine(float wordGapPt) {
        List<TextChar> hello = glyphs("Hello", 72f, 6f, 12f, 1.2f);
        TextChar last = hello.get(hello.size() - 1);
        List<TextChar> world = glyphs("world", last.x() + last.width() + wordGapPt, 6f, 12f, 1.2f);
        return new TextLine(List.of(wordOf(hello), wordOf(world)), 72f, 100f, 300f, 12f);
    }

    /** Page whose chars are the lines' word glyphs flattened in order. */
    private static PageText pageOf(List<TextLine> lines) {
        List<TextChar> all = new ArrayList<>();
        for (TextLine line : lines) {
            for (TextWord word : line.words()) {
                all.addAll(word.chars());
            }
        }
        return new PageText(0, lines, all);
    }

    /** Page with explicit chars tail (separators for the last line, in page order). */
    private static PageText pageOf(List<TextLine> lines, List<TextChar> lastLineChars) {
        List<TextChar> all = new ArrayList<>();
        for (int i = 0; i + 1 < lines.size(); i++) {
            for (TextWord word : lines.get(i).words()) {
                all.addAll(word.chars());
            }
        }
        all.addAll(lastLineChars);
        return new PageText(0, lines, all);
    }
}
