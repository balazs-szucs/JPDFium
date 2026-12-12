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
     * Extracts every page, then strips running heads/feet (repeated
     * header/footer furniture) via {@link RunningHeadDetector}. Opt-in only:
     * {@link #extractAll} remains faithful and never removes lines. Page size
     * is taken from page 0, so this assumes a uniform page size.
     */
    public static List<PageText> extractAllWithoutRunningHeads(PdfDocument doc) {
        List<PageText> pages = extractAll(doc);
        if (pages.size() < 2) return pages;
        try (PdfPage first = doc.page(0)) {
            var size = first.size();
            return RunningHeadDetector.strip(pages, size.width(), size.height());
        } catch (RuntimeException _) {
            return pages;
        }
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
        // The bridge can emit scientific notation, and "-0.x" lost its sign
        // via parseIntFast("-0") == 0. Exponents go to Float.parseFloat.
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c == 'e' || c == 'E') {
                try {
                    return Float.parseFloat(s.substring(start, end));
                } catch (NumberFormatException _) {
                    return 0.0f;
                }
            }
        }
        boolean negative = start < end && s.charAt(start) == '-';
        long intPart = 0;
        long fracPart = 0;
        int fracDigits = 0;
        boolean inFrac = false;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            if (c == '.') {
                inFrac = true;
            } else if (c >= '0' && c <= '9') {
                if (inFrac) {
                    fracPart = fracPart * 10 + (c - '0');
                    fracDigits++;
                } else {
                    intPart = intPart * 10 + (c - '0');
                }
            }
        }
        double frac = (double) fracPart;
        for (int i = 0; i < fracDigits; i++) {
            frac /= 10.0;
        }
        double value = (double) intPart + frac;
        return (float) (negative ? -value : value);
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

    /** A char carries usable geometry only with a real glyph box */
    private static boolean hasBox(TextChar c) {
        return c.width() > 0 && c.height() > 0
                && c.height() >= 0.05f * Math.max(c.fontSize(), 1f);
    }

    private static float centerX(TextChar c) { return c.x() + c.width() * 0.5f; }
    private static float centerY(TextChar c) { return c.y() + c.height() * 0.5f; }

    /** Box thickness projected onto the perpendicular of unit dir (dx,dy) */
    private static float perpExtent(TextChar c, float dx, float dy) {
        return c.width() * Math.abs(dy) + c.height() * Math.abs(dx);
    }

    /** Half the box extent along unit dir (dx,dy), from its center */
    private static float halfAlong(TextChar c, float dx, float dy) {
        return (c.width() * Math.abs(dx) + c.height() * Math.abs(dy)) * 0.5f;
    }

    static List<TextLine> buildLines(List<TextChar> characters) {
        if (characters.isEmpty()) return List.of();

        List<TextLine> lines = new ArrayList<>();
        List<TextChar> current = new ArrayList<>();
        float anchorX = 0, anchorY = 0;
        float lastX = 0, lastY = 0;
        float dirX = 1, dirY = 0;
        boolean hasAnchor = false, hasDir = false;
        float maxPerp = 0;
        boolean sawLineBreak = false;

        for (TextChar c : characters) {
            if (!hasBox(c)) {
                if (c.unicode() == '\r' || c.unicode() == '\n') sawLineBreak = true;
                current.add(c);
                continue;
            }
            float cx = centerX(c), cy = centerY(c);
            if (!hasAnchor) {
                anchorX = lastX = cx;
                anchorY = lastY = cy;
                hasAnchor = true;
                maxPerp = perpExtent(c, 1, 0);
                current.add(c);
                continue;
            }
            boolean join;
            if (!hasDir) {
                TextChar first = firstBoxed(current);
                float grow = (float) (Math.hypot(first.width(), first.height())
                        + Math.hypot(c.width(), c.height())) * 0.5f;
                join = Math.abs(cx - centerX(first)) <= (first.width() + c.width()) * 0.5f + grow
                        && Math.abs(cy - centerY(first)) <= (first.height() + c.height()) * 0.5f + grow;
                if (join && (cx != anchorX || cy != anchorY)) {
                    float len = (float) Math.hypot(cx - anchorX, cy - anchorY);
                    dirX = (cx - anchorX) / len;
                    dirY = (cy - anchorY) / len;
                    hasDir = true;
                }
            } else {
                float vx = cx - anchorX, vy = cy - anchorY;
                float perp = Math.abs(vx * dirY - vy * dirX);
                float along = vx * dirX + vy * dirY;
                float cPerp = perpExtent(c, dirX, dirY);
                float tol = Math.max(maxPerp, cPerp) * 0.5f + Math.min(maxPerp, cPerp) * 0.25f;
                join = perp <= tol && along >= -tol;
                if (join && sawLineBreak && perp > 0.5f) join = false;
            }
            sawLineBreak = false;
            if (!join) {
                lines.add(buildLine(current));
                current = new ArrayList<>();
                anchorX = lastX = cx;
                anchorY = lastY = cy;
                dirX = 1; dirY = 0;
                hasDir = false;
                maxPerp = perpExtent(c, 1, 0);
            } else if (hasDir) {
                if (cx != lastX || cy != lastY) {
                    float len = (float) Math.hypot(cx - anchorX, cy - anchorY);
                    if (len > 0) {
                        dirX = (cx - anchorX) / len;
                        dirY = (cy - anchorY) / len;
                    }
                }
                maxPerp = Math.max(maxPerp, perpExtent(c, dirX, dirY));
            }
            lastX = cx;
            lastY = cy;
            current.add(c);
        }

        if (!current.isEmpty()) lines.add(buildLine(current));
        return lines;
    }

    private static TextChar firstBoxed(List<TextChar> chars) {
        for (TextChar c : chars) if (hasBox(c)) return c;
        return chars.getFirst();
    }

    private static TextLine buildLine(List<TextChar> lineChars) {
        List<TextWord> words = buildWords(lineChars);
        float[] box = bbox(lineChars);
        return new TextLine(words, box[0], box[1], box[2], box[3]);
    }

    /** [x, y, w, h] over boxed chars only; all-zero when none carry a box */
    private static float[] bbox(List<TextChar> chars) {
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (TextChar c : chars) {
            if (!hasBox(c)) continue;
            if (c.x() < minX) minX = c.x();
            if (c.y() < minY) minY = c.y();
            float rightX = c.x() + c.width();
            float bottomY = c.y() + c.height();
            if (rightX > maxX) maxX = rightX;
            if (bottomY > maxY) maxY = bottomY;
        }
        if (minX == Float.POSITIVE_INFINITY) return new float[]{0f, 0f, 0f, 0f};
        return new float[]{minX, minY, maxX - minX, maxY - minY};
    }

    private static List<TextWord> buildWords(List<TextChar> lineChars) {
        List<TextWord> words = new ArrayList<>();
        List<TextChar> currentWord = new ArrayList<>();
        float dirX = 1, dirY = 0;
        TextChar first = null, last = null;
        for (TextChar c : lineChars) {
            if (!hasBox(c)) continue;
            if (first == null) first = c;
            last = c;
        }
        if (first != null && last != null && first != last) {
            float dx = centerX(last) - centerX(first);
            float dy = centerY(last) - centerY(first);
            float len = (float) Math.hypot(dx, dy);
            if (len > 0) { dirX = dx / len; dirY = dy / len; }
        }

        float maxFontSize = 0;
        for (TextChar c : lineChars) if (hasBox(c)) maxFontSize = Math.max(maxFontSize, c.fontSize());

        TextChar prev = null;
        for (TextChar c : lineChars) {
            if (c.isWhitespace() || c.isNewline()) {
                if (!currentWord.isEmpty()) {
                    words.add(buildWord(currentWord));
                    currentWord = new ArrayList<>();
                }
                prev = null;
                continue;
            }
            if (prev != null && hasBox(c) && hasBox(prev) && prev.fontSize() >= 0.5f * maxFontSize) {
                float advance = (centerX(c) - centerX(prev)) * dirX + (centerY(c) - centerY(prev)) * dirY;
                float gap = advance - halfAlong(prev, dirX, dirY) - halfAlong(c, dirX, dirY);
                float effSize = Math.max(prev.fontSize(), perpExtent(prev, dirX, dirY));
                effSize = Math.max(effSize, prev.width() * Math.abs(dirX) + prev.height() * Math.abs(dirY));
                if (gap > 0.4f * effSize
                        && (advance > 1.05f * effSize || gap > 0.6f * advance)) {
                    words.add(buildWord(currentWord));
                    currentWord = new ArrayList<>();
                }
            }
            currentWord.add(c);
            if (hasBox(c)) prev = c;
        }

        if (!currentWord.isEmpty()) {
            words.add(buildWord(currentWord));
        }

        return words;
    }

    private static TextWord buildWord(List<TextChar> wordChars) {
        if (wordChars.isEmpty()) return new TextWord(wordChars, 0f, 0f, 0f, 0f);
        float[] box = bbox(wordChars);
        return new TextWord(wordChars, box[0], box[1], box[2], box[3]);
    }
}
