package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * High-level structured text extraction from PDF documents.
 *
 * <p>Parses the raw character-level JSON from PDFium into structured
 * {@link PageText} objects with lines, words, and characters.
 *
 * <p><b>Usage Example</b></p>
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("document.pdf"))) {
 *     // Extract text from page 0
 *     PageText pageText = PdfTextExtractor.extractPage(doc, 0);
 *     System.out.println(pageText.plainText());
 *
 *     // Extract from all pages
 *     List<PageText> allPages = PdfTextExtractor.extractAll(doc);
 *     for (PageText pt : allPages) {
 *         System.out.printf("Page %d: %d words, %d lines%n",
 *             pt.pageIndex(), pt.wordCount(), pt.lineCount());
 *     }
 * }
 * }</pre>
 */
public final class PdfTextExtractor {

    private static final int PACKED_RECORD_BYTES = 32;

    private PdfTextExtractor() {}

    /**
     * Extract structured text from a single page.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @return structured page text
     */
    public static PageText extractPage(PdfDocument doc, int pageIndex) {
        try (PdfPage page = doc.page(pageIndex)) {
            byte[] packed = page.extractTextCharsPacked();
            List<TextChar> chars = packed != null
                    ? parseCharsPacked(packed)
                    : parseCharsJson(page.extractTextJson());
            List<TextLine> lines = buildLines(chars);
            return new PageText(pageIndex, lines, chars);
        }
    }

    /**
     * Extract structured text from all pages.
     *
     * @param doc open PDF document
     * @return list of page text results
     */
    public static List<PageText> extractAll(PdfDocument doc) {
        List<PageText> results = new ArrayList<>();
        for (int i = 0; i < doc.pageCount(); i++) {
            results.add(extractPage(doc, i));
        }
        return results;
    }

    /**
     * Extract structured text from a file path.
     *
     * @param path path to the PDF file
     * @return list of page text results (caller must NOT close the document due to internal lifecycle management)
     */
    public static List<PageText> extractAll(Path path) {
        try (PdfDocument doc = PdfDocument.open(path)) {
            return extractAll(doc);
        }
    }

    /**
     * Parses the compact JSON character array returned by the C bridge.
     * Format: [{"i":0,"u":65,"x":10.1,"y":20.2,"w":8.3,"h":12.4,"font":"Arial","size":12.0}, ...]
     *
     * <p>Single index-based sweep with substring views for values: no regex
     * {@code split}, no per-field {@code String.replace}. Quoted values are
     * JSON-unescaped (handling {@code \"} and {@code \\}); number values are
     * handed to {@code Integer.parseInt}/{@code Float.parseFloat} as substrings.
     * Malformed objects are skipped wholesale.
     */
    static List<TextChar> parseCharsPacked(byte[] packed) {
        try {
            return decodeCharsPacked(packed);
        } catch (BufferUnderflowException | IllegalArgumentException | IndexOutOfBoundsException e) {
            throw new JPDFiumException("malformed packed text characters", e);
        }
    }

    private static List<TextChar> decodeCharsPacked(byte[] packed) {
        ByteBuffer buf = ByteBuffer.wrap(packed).order(ByteOrder.LITTLE_ENDIAN);
        int count = buf.getInt();
        int fontCount = buf.getInt();
        int recordsStart = buf.position();
        long recordsEnd = recordsStart + (long) count * PACKED_RECORD_BYTES;
        if (count < 0 || fontCount < 0 || recordsEnd > packed.length) {
            throw new IllegalArgumentException("counts exceed the buffer");
        }
        buf.position((int) recordsEnd);
        String[] fonts = new String[fontCount];
        for (int f = 0; f < fontCount; f++) {
            int len = buf.getInt();
            if (len < 0 || len > buf.remaining()) {
                throw new IllegalArgumentException("font name exceeds the buffer");
            }
            fonts[f] = new String(packed, buf.position(), len, StandardCharsets.UTF_8);
            buf.position(buf.position() + len);
        }
        buf.position(recordsStart);
        List<TextChar> chars = new ArrayList<>(count);
        for (int c = 0; c < count; c++) {
            int index = buf.getInt();
            int unicode = buf.getInt();
            float x = buf.getFloat();
            float y = buf.getFloat();
            float w = buf.getFloat();
            float h = buf.getFloat();
            float size = buf.getFloat();
            int fontId = buf.getInt();
            if (fontId < 0 || fontId >= fontCount) {
                throw new IllegalArgumentException("font id " + fontId + " out of range");
            }
            chars.add(new TextChar(index, unicode, x, y, w, h, fonts[fontId], size));
        }
        return chars;
    }

    static List<TextChar> parseCharsJson(String json) {
        if (json == null || json.isEmpty() || "[]".equals(json)) return new ArrayList<>();
        final int jsonLength = json.length();
        List<TextChar> characters = new ArrayList<>(Math.max(8, jsonLength / 56));
        int searchPosition = 0;
        String lastFontName = null;
        while (true) {
            int objectStart = json.indexOf('{', searchPosition);
            if (objectStart < 0) break;
            int cursor = objectStart + 1;
            int index = 0;
            int unicode = 0;
            float x = 0;
            float y = 0;
            float width = 0;
            float height = 0;
            float fontSize = 0;
            String fontName = "";
            boolean complete = false;
            try {
                while (cursor < jsonLength) {
                    char ch = json.charAt(cursor);
                    if (ch == '}') {
                        cursor++;
                        complete = true;
                        break;
                    }
                    if (ch == ',' || Character.isWhitespace(ch)) {
                        cursor++;
                        continue;
                    }
                    if (ch != '"') break;
                    int keyEnd = json.indexOf('"', cursor + 1);
                    if (keyEnd < 0) break;
                    int colon = json.indexOf(':', keyEnd + 1);
                    if (colon < 0) break;
                    char keyInitial = json.charAt(cursor + 1);
                    int valueStart = colon + 1;
                    while (valueStart < jsonLength && Character.isWhitespace(json.charAt(valueStart))) valueStart++;
                    if (valueStart >= jsonLength) break;
                    if (json.charAt(valueStart) == '"') {
                        int quoteClose = endOfQuoted(json, valueStart + 1);
                        if (quoteClose < 0) break;
                        if (keyInitial == 'f') {
                            int qStart = valueStart + 1;
                            int qLen = quoteClose - qStart;
                            if (lastFontName != null && lastFontName.length() == qLen
                                    && json.regionMatches(qStart, lastFontName, 0, qLen)) {
                                fontName = lastFontName;
                            } else {
                                fontName = unescape(json, qStart, quoteClose);
                                lastFontName = fontName;
                            }
                        }
                        cursor = quoteClose + 1;
                    } else {
                        int valueEnd = valueStart;
                        while (valueEnd < jsonLength) {
                            char delimiter = json.charAt(valueEnd);
                            if (delimiter == ',' || delimiter == '}') break;
                            valueEnd++;
                        }
                        switch (keyInitial) {
                            case 'i' -> index = parseIntFast(json, valueStart, valueEnd);
                            case 'u' -> unicode = parseIntFast(json, valueStart, valueEnd);
                            case 'x' -> x = parseFloatFast(json, valueStart, valueEnd);
                            case 'y' -> y = parseFloatFast(json, valueStart, valueEnd);
                            case 'w' -> width = parseFloatFast(json, valueStart, valueEnd);
                            case 'h' -> height = parseFloatFast(json, valueStart, valueEnd);
                            case 's' -> fontSize = parseFloatFast(json, valueStart, valueEnd);
                            default -> {}
                        }
                        cursor = valueEnd;
                    }
                }
                if (complete) characters.add(new TextChar(index, unicode, x, y, width, height, fontName, fontSize));
            } catch (NumberFormatException _) {
                // Skip malformed entries
            }
            searchPosition = cursor;
        }
        return characters;
    }

    private static int parseIntFast(String s, int start, int end) {
        int result = 0;
        boolean negative = false;
        int i = start;
        if (i < end && s.charAt(i) == '-') {
            negative = true;
            i++;
        }
        while (i < end) {
            char c = s.charAt(i);
            i++;
            if (c >= '0' && c <= '9') {
                result = result * 10 + (c - '0');
            }
        }
        return negative ? -result : result;
    }

    private static float parseFloatFast(String s, int start, int end) {
        try {
            for (int i = start; i < end; i++) {
                char c = s.charAt(i);
                if (c == 'e' || c == 'E') {
                    return Float.parseFloat(s.substring(start, end));
                }
            }
            int dot = -1;
            for (int i = start; i < end; i++) {
                if (s.charAt(i) == '.') {
                    dot = i;
                    break;
                }
            }
            if (dot < 0) {
                return (float) parseIntFast(s, start, end);
            }
            boolean negative = start < end && s.charAt(start) == '-';
            int digitsStart = negative ? start + 1 : start;
            int intPart = parseIntFast(s, digitsStart, dot);
            int fracPart = parseIntFast(s, dot + 1, end);
            int fracDigits = end - (dot + 1);
            float frac = fracPart;
            for (int i = 0; i < fracDigits; i++) {
                frac /= 10.0f;
            }
            float value = intPart + frac;
            return negative ? -value : value;
        } catch (NumberFormatException | IndexOutOfBoundsException _) {
            try {
                return Float.parseFloat(s.substring(start, end));
            } catch (NumberFormatException _) {
                return 0.0f;
            }
        }
    }

    private static int endOfQuoted(String json, int from) {
        final int jsonLength = json.length();
        for (int i = from; i < jsonLength; ) {
            char ch = json.charAt(i);
            if (ch == '\\') {
                i += 2;
                continue;
            }
            if (ch == '"') return i;
            i++;
        }
        return -1;
    }

    private static String unescape(String json, int start, int end) {
        if (start >= end) return "";
        for (int i = start; i < end; i++) {
            if (json.charAt(i) == '\\') {
                StringBuilder builder = new StringBuilder(end - start);
                for (int pos = start; pos < end; ) {
                    char ch = json.charAt(pos);
                    if (ch == '\\' && pos + 1 < end) {
                        builder.append(switch (json.charAt(pos + 1)) {
                            case '"' -> '"'; case '\\' -> '\\'; case '/' -> '/';
                            case 'n' -> '\n'; case 't' -> '\t'; case 'r' -> '\r';
                            case 'b' -> '\b'; case 'f' -> '\f';
                            default -> json.charAt(pos + 1);
                        });
                        pos += 2;
                    } else {
                        builder.append(ch);
                        pos++;
                    }
                }
                return builder.toString();
            }
        }
        return json.substring(start, end);
    }

    static List<TextLine> buildLines(List<TextChar> characters) {
        if (characters.isEmpty()) return List.of();

        List<TextLine> lines = new ArrayList<>();
        List<TextChar> currentLineChars = new ArrayList<>();
        float currentLineY = characters.getFirst().y();
        float lineThreshold = characters.getFirst().height() * 0.5f;

        for (TextChar textChar : characters) {
            if (!currentLineChars.isEmpty() && Math.abs(textChar.y() - currentLineY) > lineThreshold) {
                lines.add(buildLine(currentLineChars));
                currentLineChars.clear();
                lineThreshold = textChar.height() * 0.5f;
            }
            currentLineChars.add(textChar);
            currentLineY = textChar.y();
        }

        lines.add(buildLine(currentLineChars));

        return lines;
    }

    private static TextLine buildLine(List<TextChar> lineChars) {
        List<TextWord> words = buildWords(lineChars);
        if (lineChars.isEmpty()) return new TextLine(words, 0f, 0f, 0f, 0f);
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (TextChar textChar : lineChars) {
            float charX = textChar.x();
            float charY = textChar.y();
            if (charX < minX) minX = charX;
            if (charY < minY) minY = charY;
            float rightX = charX + textChar.width();
            float bottomY = charY + textChar.height();
            if (rightX > maxX) maxX = rightX;
            if (bottomY > maxY) maxY = bottomY;
        }
        return new TextLine(words, minX, minY, maxX - minX, maxY - minY);
    }

    private static List<TextWord> buildWords(List<TextChar> lineChars) {
        List<TextWord> hangulWords = tryBuildHangulWords(lineChars);
        if (hangulWords != null) return hangulWords;

        List<TextWord> words = new ArrayList<>();
        List<TextChar> currentWord = new ArrayList<>();

        for (TextChar textChar : lineChars) {
            if (textChar.isWhitespace() || textChar.isNewline()) {
                if (!currentWord.isEmpty()) {
                    words.add(buildWord(currentWord));
                    currentWord = new ArrayList<>();
                }
            } else {
                currentWord.add(textChar);
            }
        }

        if (!currentWord.isEmpty()) {
            words.add(buildWord(currentWord));
        }

        return words;
    }

    private static boolean isHangul(int unicode) {
        return (unicode >= 0xAC00 && unicode <= 0xD7A3)      // syllables
                || (unicode >= 0x1100 && unicode <= 0x11FF)   // jamo
                || (unicode >= 0x3130 && unicode <= 0x318F)   // compatibility jamo
                || (unicode >= 0xA960 && unicode <= 0xA97F)   // jamo extended-A
                || (unicode >= 0xD7B0 && unicode <= 0xD7FF);  // jamo extended-B
    }

    private static boolean isPhantomSpace(TextChar c) {
        // PDFium-inserted spaces report a zero-sized box; a drawn space glyph
        // reports its advance width. Inserted spaces are a threshold guess by
        // the text layer, not evidence of a word break in justified text.
        return c.isWhitespace() && c.width() == 0f && c.height() == 0f;
    }

    /**
     * Word building for Hangul lines: eojeol breaks are decided geometrically.
     * Justified Korean stretches inter-syllable gaps past the text layer's
     * space-insertion threshold, which otherwise splits every syllable into
     * its own word. A drawn space glyph always breaks; an inserted (phantom)
     * space or bare gap breaks only when it stands out from the line's typical
     * Hangul-to-Hangul spacing. Returns null to fall back to whitespace splitting
     * when the line gives no clear geometric signal (short, rotated, or
     * uniformly spaced).
     */
    private static List<TextWord> tryBuildHangulWords(List<TextChar> lineChars) {
        List<TextChar> glyphs = new ArrayList<>();
        boolean hasHangul = false;
        for (TextChar c : lineChars) {
            if (!c.isWhitespace() && !c.isNewline()) {
                glyphs.add(c);
                if (isHangul(c.unicode())) hasHangul = true;
            }
        }
        if (!hasHangul || glyphs.size() < 4) return null;

        float refFontSize = medianFontSize(glyphs);
        if (!(refFontSize > 0f)) return null;

        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < glyphs.size(); i++) {
            TextChar c = glyphs.get(i);
            if (c.y() < minY) minY = c.y();
            if (c.y() > maxY) maxY = c.y();
            if (i > 0 && c.x() < glyphs.get(i - 1).x() - refFontSize * 0.5f) return null;
        }
        if (maxY - minY > refFontSize * 0.35f) return null;

        int gaps = glyphs.size() - 1;
        float[] gapWidth = new float[gaps];
        boolean[] realBreak = new boolean[gaps];
        boolean[] phantomBreak = new boolean[gaps];
        int glyphIndex = -1;
        for (TextChar c : lineChars) {
            if (c.isWhitespace() || c.isNewline()) {
                if (glyphIndex >= 0 && glyphIndex < gaps) {
                    if (c.isNewline() || !isPhantomSpace(c)) {
                        realBreak[glyphIndex] = true;
                    } else {
                        phantomBreak[glyphIndex] = true;
                    }
                }
            } else {
                glyphIndex++;
            }
        }
        float[] stepWidth = new float[gaps];
        List<Float> baselineSteps = new ArrayList<>();
        List<Float> baselineGaps = new ArrayList<>();
        for (int i = 0; i < gaps; i++) {
            TextChar prev = glyphs.get(i);
            TextChar next = glyphs.get(i + 1);
            gapWidth[i] = next.x() - (prev.x() + prev.width());
            stepWidth[i] = next.x() - prev.x();
            if (!realBreak[i] && isHangul(prev.unicode()) && isHangul(next.unicode())
                    && similarFontSize(prev.fontSize(), refFontSize)
                    && similarFontSize(next.fontSize(), refFontSize)) {
                baselineSteps.add(stepWidth[i]);
                baselineGaps.add(gapWidth[i]);
            }
        }
        if (baselineSteps.size() < 3) return null;
        float medianStep = median(baselineSteps);
        float medianGap = median(baselineGaps);
        if (!(medianStep > 0f)) return null;

        List<TextWord> words = new ArrayList<>();
        List<TextChar> currentWord = new ArrayList<>();
        int softBreaks = 0;
        for (int i = 0; i < glyphs.size(); i++) {
            currentWord.add(glyphs.get(i));
            if (i < gaps) {
                TextChar prev = glyphs.get(i);
                TextChar next = glyphs.get(i + 1);
                float fontSize = prev.fontSize() > 0f ? prev.fontSize() : refFontSize;
                boolean bothHangul = isHangul(prev.unicode()) && isHangul(next.unicode())
                        && similarFontSize(prev.fontSize(), refFontSize)
                        && similarFontSize(next.fontSize(), refFontSize);
                // Hangul syllables are monowidth in CJK fonts, so the step
                // between successive syllables is far steadier than the
                // bounding-box gap (which mixes in per-glyph bearings).
                boolean stepBreak = bothHangul
                        && stepWidth[i] > medianStep
                                + Math.max(fontSize * 0.08f, medianStep * 0.06f);
                float gapThreshold = medianGap
                        + Math.max(fontSize * 0.12f, medianGap * 0.25f);
                boolean phantomHonored = phantomBreak[i] && gapWidth[i] > gapThreshold;
                boolean crossBreak = !bothHangul && gapWidth[i] > gapThreshold;
                if (stepBreak || phantomHonored || crossBreak) softBreaks++;
                if (realBreak[i] || stepBreak || phantomHonored || crossBreak) {
                    words.add(buildWord(currentWord));
                    currentWord = new ArrayList<>();
                }
            }
        }
        if (softBreaks == 0) return null;
        if (!currentWord.isEmpty()) words.add(buildWord(currentWord));
        return words;
    }

    private static boolean similarFontSize(float fontSize, float refFontSize) {
        return fontSize > 0f
                && fontSize >= refFontSize * 0.8f
                && fontSize <= refFontSize * 1.25f;
    }

    private static float medianFontSize(List<TextChar> glyphs) {
        List<Float> sizes = new ArrayList<>();
        for (TextChar c : glyphs) {
            if (c.fontSize() > 0f) sizes.add(c.fontSize());
        }
        return sizes.isEmpty() ? 0f : median(sizes);
    }

    private static float median(List<Float> values) {
        List<Float> sorted = new ArrayList<>(values);
        sorted.sort(Float::compare);
        int mid = sorted.size() / 2;
        if (sorted.size() % 2 == 1) return sorted.get(mid);
        return (sorted.get(mid - 1) + sorted.get(mid)) * 0.5f;
    }

    private static TextWord buildWord(List<TextChar> wordChars) {
        if (wordChars.isEmpty()) return new TextWord(wordChars, 0f, 0f, 0f, 0f);
        float minX = Float.POSITIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (TextChar textChar : wordChars) {
            float charX = textChar.x();
            float charY = textChar.y();
            if (charX < minX) minX = charX;
            if (charY < minY) minY = charY;
            float rightX = charX + textChar.width();
            float bottomY = charY + textChar.height();
            if (rightX > maxX) maxX = rightX;
            if (bottomY > maxY) maxY = bottomY;
        }
        return new TextWord(wordChars, minX, minY, maxX - minX, maxY - minY);
    }
}
