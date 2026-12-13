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

    // Word-boundary model for buildWords. Char boxes from PDFium are ink
    // boxes, so inter-char gaps include side bearings; thresholds are in em
    // (gap / reference font size). Justified layout expands word gaps first
    // and only falls back to uniform letter expansion (Chrome inter-word /
    // inter-character, LibreOffice word-then-character spacing), always
    // leaving kerned pairs tightened relative to their neighbours. PDFium
    // inserts a synthetic space when an advance gap passes its own
    // threshold, which fires both at justified word gaps and inside words
    // expanded by uniform TJ letter-spacing, so synthetic spaces are
    // re-decided from neighbourhood geometry instead of trusted. Gaps with
    // no separator glyph at all (justified TJ word gaps below PDFium's
    // threshold, or Tm/Td-positioned word fragments) break only on a
    // line-relative outlier rule, which keeps uniformly tracked words and
    // ordinary bearings intact.
    private static final double TRACK_MIN_EM = 0.18;
    private static final double TRACK_SIMILARITY = 0.6;
    private static final double JUSTIFIED_GAP_MIN_EM = 0.15;
    private static final double JUSTIFIED_GAP_MEDIAN_FACTOR = 2.5;
    private static final double EGREGIOUS_GAP_EM = 0.5;
    private static final double EGREGIOUS_MEDIAN_FACTOR = 2.0;

    private static List<TextWord> buildWords(List<TextChar> lineChars) {
        // Glyphs only, plus for each glyph how it was separated from its
        // predecessor: none, by a real whitespace glyph (hard break), or
        // only by synthetic space(s) PDFium inserted for a TJ/Tm/Td gap.
        List<TextChar> glyphs = new ArrayList<>(lineChars.size());
        List<Boolean> hardBefore = new ArrayList<>(lineChars.size());
        List<Boolean> syntheticBefore = new ArrayList<>(lineChars.size());
        boolean pendingHard = false;
        boolean pendingSynthetic = false;
        for (TextChar textChar : lineChars) {
            if (isSyntheticSpace(textChar)) {
                pendingSynthetic = true;
            } else if (textChar.isWhitespace() || textChar.isNewline()) {
                pendingHard = true;
            } else {
                boolean first = glyphs.isEmpty();
                glyphs.add(textChar);
                hardBefore.add(!first && pendingHard);
                syntheticBefore.add(!first && pendingSynthetic && !pendingHard);
                pendingHard = false;
                pendingSynthetic = false;
            }
        }
        if (glyphs.isEmpty()) return List.of();

        int n = glyphs.size();
        double[] gapEm = new double[n];
        gapEm[0] = Double.NaN;
        for (int i = 1; i < n; i++) {
            gapEm[i] = gapEmBetween(glyphs.get(i - 1), glyphs.get(i));
        }
        double[] plainStats = plainGapStats(gapEm, hardBefore, syntheticBefore);

        List<TextWord> words = new ArrayList<>();
        List<TextChar> currentWord = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (i > 0 && isWordBreak(i, gapEm, hardBefore, syntheticBefore, plainStats)) {
                words.add(buildWord(currentWord));
                currentWord = new ArrayList<>();
            }
            currentWord.add(glyphs.get(i));
        }
        if (!currentWord.isEmpty()) words.add(buildWord(currentWord));
        return words;
    }

    /** PDFium-inserted spaces carry no glyph box (width and height both zero); real spaces report their advance width. */
    private static boolean isSyntheticSpace(TextChar c) {
        return c.unicode() == ' ' && c.width() == 0f && c.height() == 0f;
    }

    /** Ink gap between two glyphs in em, or NaN when neither carries a usable size. */
    private static double gapEmBetween(TextChar prev, TextChar curr) {
        float ref = Math.max(prev.fontSize(), curr.fontSize());
        if (!(ref > 0f)) ref = Math.max(prev.height(), curr.height());
        if (!(ref > 0f) || !Float.isFinite(ref)) return Double.NaN;
        double gap = (double) curr.x() - ((double) prev.x() + prev.width());
        return gap / ref;
    }

    /**
     * Returns {median, count} over boundaries with no separator glyph: the
     * line's intra-word baseline. The median is NaN when there are no such
     * boundaries.
     */
    private static double[] plainGapStats(double[] gapEm, List<Boolean> hardBefore,
                                          List<Boolean> syntheticBefore) {
        double[] plain = new double[gapEm.length];
        int count = 0;
        for (int i = 1; i < gapEm.length; i++) {
            if (!hardBefore.get(i) && !syntheticBefore.get(i) && Double.isFinite(gapEm[i])) {
                plain[count++] = gapEm[i];
            }
        }
        if (count == 0) return new double[] {Double.NaN, 0};
        java.util.Arrays.sort(plain, 0, count);
        int mid = count / 2;
        double median = count % 2 == 1 ? plain[mid] : (plain[mid - 1] + plain[mid]) / 2.0;
        return new double[] {median, count};
    }

    private static boolean isWordBreak(int boundary, double[] gapEm,
                                       List<Boolean> hardBefore, List<Boolean> syntheticBefore,
                                       double[] plainStats) {
        if (hardBefore.get(boundary)) return true;
        double gap = gapEm[boundary];
        if (syntheticBefore.get(boundary)) {
            return !isTrackingGap(boundary, gapEm, hardBefore);
        }
        if (!Double.isFinite(gap)) return false;
        double median = plainStats[0];
        int plainCount = (int) plainStats[1];
        // Justified word gap with no separator glyph: a clear outlier over
        // the line's own intra-word gaps. The absolute floor keeps ordinary
        // side bearings (and uniformly tracked words, whose median rises
        // with them) from breaking.
        boolean justifiedGap = plainCount >= 3 && gap >= JUSTIFIED_GAP_MIN_EM
                && gap >= JUSTIFIED_GAP_MEDIAN_FACTOR * median;
        // Separator-less gap too large to be bearings or uniform tracking.
        boolean egregiousGap = gap > EGREGIOUS_GAP_EM
                && (Double.isNaN(median) || gap > EGREGIOUS_MEDIAN_FACTOR * median);
        return justifiedGap || egregiousGap;
    }

    /**
     * A synthetic-space gap is letter expansion inside one word when the
     * gaps immediately before and after it are themselves wide and of
     * similar size; at the edge of a run one such neighbour suffices. A
     * word-sized gap next to ordinary intra-word gaps stays a break, and
     * kerned pairs (tight or overlapping ink) never qualify as wide
     * neighbours, so justification cannot distort them into breaks.
     */
    private static boolean isTrackingGap(int boundary, double[] gapEm, List<Boolean> hardBefore) {
        double gap = gapEm[boundary];
        if (!Double.isFinite(gap)) return false;
        boolean hasLeft = boundary >= 2 && !hardBefore.get(boundary - 1);
        boolean hasRight = boundary + 1 < gapEm.length && !hardBefore.get(boundary + 1);
        boolean leftTracked = hasLeft && isSimilarTrackingGap(gapEm[boundary - 1], gap);
        boolean rightTracked = hasRight && isSimilarTrackingGap(gapEm[boundary + 1], gap);
        if (hasLeft && hasRight) return leftTracked && rightTracked;
        if (hasLeft) return leftTracked;
        if (hasRight) return rightTracked;
        return false;
    }

    private static boolean isSimilarTrackingGap(double neighbour, double gap) {
        return Double.isFinite(neighbour) && neighbour >= TRACK_MIN_EM
                && neighbour >= TRACK_SIMILARITY * gap;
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
