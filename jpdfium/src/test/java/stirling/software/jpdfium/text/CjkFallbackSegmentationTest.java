package stirling.software.jpdfium.text;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Word segmentation for mixed CJK text rendered with per-script font
 * fallback (SC/TC/JP/KR fonts switching per segment).
 *
 * <p>Two separator shapes reach {@link PdfTextExtractor} from such pages:
 * real space glyphs, which CJK fonts often map to U+00A0 instead of
 * U+0020, and gap separators with no font info (empty font name, size 1)
 * that PDFium inserts between glyphs whose advance leaves a gap. The
 * former are word breaks; the latter are not, when they fall between two
 * CJK glyphs (justified CJK text has intra-word gaps and no space glyphs).
 */
class CjkFallbackSegmentationTest {

    private static final String SC = "HiraginoSansGB-W3";
    private static final String TC = "Heiti TC Medium";
    private static final String JP = "Hiragino Sans W4";
    private static final String KR = "Apple SD Gothic Neo Regular";
    private static final float SIZE = 16f;

    /** A glyph at x with a full-width advance of SIZE (one em). */
    private static TextChar glyph(int idx, int cp, float x, String font) {
        return new TextChar(idx, cp, x, 100f, SIZE, SIZE, font, SIZE);
    }

    /** A run of same-font glyphs starting at x; returns the next free x. */
    private static float run(List<TextChar> chars, String text, float x, String font) {
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            chars.add(glyph(chars.size(), cp, x, font));
            x += SIZE;
        }
        return x;
    }

    /** PDFium-inserted gap separator: U+0020, no font, zero box. */
    private static TextChar gapSeparator(float x) {
        return new TextChar(-1, ' ', x, 100f, 0f, 0f, "", 1f);
    }

    /** PDFium-inserted line-break separator: newline, no font. */
    private static TextChar gapNewline(float x) {
        return new TextChar(-1, '\n', x, 100f, 0f, 0f, "", 1f);
    }

    private static List<String> wordTexts(List<TextChar> chars) {
        List<TextLine> lines = PdfTextExtractor.buildLines(chars);
        assertEquals(1, lines.size());
        return lines.getFirst().words().stream().map(TextWord::text).toList();
    }

    private static String lineText(List<TextChar> chars) {
        return PdfTextExtractor.buildLines(chars).getFirst().text();
    }

    @Test
    void nbspSpacesFromCjkFontsSplitWords() {
        // Real space glyphs: SC/JP/KR fonts map ' ' to U+00A0, TC to U+0020.
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        x = run(chars, "你好", x, SC);
        chars.add(glyph(chars.size(), 0x00A0, x, SC));
        x += 6f;
        x = run(chars, "繁體", x, TC);
        chars.add(glyph(chars.size(), ' ', x, TC));
        x += 6f;
        x = run(chars, "こんにちは", x, JP);
        chars.add(glyph(chars.size(), 0x00A0, x, JP));
        x += 6f;
        x = run(chars, "안녕", x, KR);
        chars.add(glyph(chars.size(), 0x00A0, x, KR));
        x += 6f;
        run(chars, "Hello", x, "Helvetica");

        assertEquals(List.of("你好", "繁體", "こんにちは", "안녕", "Hello"), wordTexts(chars));
        assertEquals("你好 繁體 こんにちは 안녕 Hello", lineText(chars));
    }

    @Test
    void koreanNbspSpacesSplitWords() {
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        x = run(chars, "모든", x, KR);
        chars.add(glyph(chars.size(), 0x00A0, x, KR));
        x += 6f;
        x = run(chars, "인간은", x, KR);
        chars.add(glyph(chars.size(), 0x00A0, x, KR));
        x += 6f;
        run(chars, "자유롭다", x, KR);

        assertEquals(List.of("모든", "인간은", "자유롭다"), wordTexts(chars));
    }

    @Test
    void syntheticGapSpacesBetweenCjkGlyphsDoNotSplit() {
        // Justified Japanese: 3pt positioning gaps at chunk boundaries,
        // no space glyphs in the source.
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        for (String chunk : List.of("東京", "は", "日本", "の", "首都", "です")) {
            x = run(chars, chunk, x, JP);
            chars.add(gapSeparator(x));
            x += 3f;
        }

        assertEquals(List.of("東京は日本の首都です"), wordTexts(chars));
        assertEquals("東京は日本の首都です", lineText(chars));
    }

    @Test
    void syntheticGapSpacesBetweenHanGlyphsDoNotSplit() {
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        for (String ch : List.of("你", "好", "世", "界", "中", "文")) {
            x = run(chars, ch, x, SC);
            chars.add(gapSeparator(x));
            x += 3f;
        }

        assertEquals(List.of("你好世界中文"), wordTexts(chars));
    }

    @Test
    void syntheticGapSpaceBetweenCjkAndLatinStillSplits() {
        List<TextChar> chars = new ArrayList<>();
        float x = run(chars, "你好", 72f, SC);
        chars.add(gapSeparator(x));
        x += 6f;
        run(chars, "Hello", x, "Helvetica");

        assertEquals(List.of("你好", "Hello"), wordTexts(chars));
    }

    @Test
    void syntheticGapSpacesAroundNonCjkStillSplit() {
        // Latin -> Latin
        List<TextChar> latin = new ArrayList<>();
        float x = run(latin, "Hello", 72f, "Helvetica");
        latin.add(gapSeparator(x));
        run(latin, "World", x + 8f, "Helvetica");
        assertEquals(List.of("Hello", "World"), wordTexts(latin));

        // Digit -> Han
        List<TextChar> digit = new ArrayList<>();
        x = run(digit, "2026", 72f, "Helvetica");
        digit.add(gapSeparator(x));
        run(digit, "年北京", x + 3f, SC);
        assertEquals(List.of("2026", "年北京"), wordTexts(digit));

        // Latin -> Han
        List<TextChar> toHan = new ArrayList<>();
        x = run(toHan, "Hello", 72f, "Helvetica");
        toHan.add(gapSeparator(x));
        run(toHan, "世界", x + 3f, SC);
        assertEquals(List.of("Hello", "世界"), wordTexts(toHan));
    }

    @Test
    void tightFontSwitchesStayOneWord() {
        List<TextChar> chars = new ArrayList<>();
        float x = 72f;
        x = run(chars, "你好", x, SC);
        x = run(chars, "世界", x, JP);
        run(chars, "中文", x, TC);

        assertEquals(List.of("你好世界中文"), wordTexts(chars));
    }

    @Test
    void explicitSpaceBetweenCjkStillSplits() {
        List<TextChar> chars = new ArrayList<>();
        float x = run(chars, "你好", 72f, SC);
        chars.add(glyph(chars.size(), ' ', x, TC));
        run(chars, "世界", x + 6f, TC);

        assertEquals(List.of("你好", "世界"), wordTexts(chars));
    }

    @Test
    void syntheticNewlineBetweenCjkStillSplits() {
        List<TextChar> chars = new ArrayList<>();
        float x = run(chars, "你好", 72f, SC);
        chars.add(gapNewline(x));
        run(chars, "世界", x + 6f, SC);

        assertEquals(List.of("你好", "世界"), wordTexts(chars));
    }

    @Test
    void wideSyntheticGapBetweenCjkStillSplits() {
        // A gap wider than one em cell is a positioning boundary (e.g. a
        // table column), not justification stretch inside a CJK phrase.
        List<TextChar> chars = new ArrayList<>();
        float x = run(chars, "你好", 72f, SC);
        chars.add(gapSeparator(x));
        run(chars, "世界", x + 40f, SC);

        assertEquals(List.of("你好", "世界"), wordTexts(chars));
    }

    @Test
    void syntheticGapSpaceBetweenFullwidthAndHanDoNotSplit() {
        List<TextChar> chars = new ArrayList<>();
        String fullwidth = "Ｈｅｌｌｏ";
        float x = 72f;
        for (int i = 0; i < fullwidth.length(); ) {
            int cp = fullwidth.codePointAt(i);
            i += Character.charCount(cp);
            chars.add(glyph(chars.size(), cp, x, "Arial Unicode MS"));
            x += SIZE;
        }
        chars.add(gapSeparator(x));
        run(chars, "世界", x + 3f, "Arial Unicode MS");

        assertEquals(List.of("Ｈｅｌｌｏ世界"), wordTexts(chars));
    }

    @Test
    void syntheticGapSpaceBetweenSupplementaryHanDoNotSplit() {
        List<TextChar> chars = new ArrayList<>();
        chars.add(glyph(0, 0x20000, 72f, SC));
        chars.add(gapSeparator(72f + SIZE));
        float x = run(chars, "你好", 72f + SIZE + 3f, SC);

        assertEquals(List.of("\uD840\uDC00你好"), wordTexts(chars));
    }
}
