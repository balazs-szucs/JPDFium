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
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /* Extracts every page, then strips running heads/feet (repeated header/footer furniture) via {@link RunningHeadDetector}. Opt-in only: {@link #extractAll} remains faithful and never removes lines. Page size is taken from page 0, so this assumes a uniform page size. */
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

    private record Row(List<TextChar> chars, float minX, float maxX, float y, int firstSeen) {}

    private record Gutter(float left, float right) {}

    static List<TextLine> buildLines(List<TextChar> characters) {
        if (characters.isEmpty()) return List.of();

        Map<TextChar, Integer> seen = new IdentityHashMap<>();
        for (int i = 0; i < characters.size(); i++) {
            seen.put(characters.get(i), i);
        }

        List<TextChar> byY = new ArrayList<>(characters);
        byY.sort(Comparator.comparingDouble(TextChar::y));

        List<Row> rows = new ArrayList<>();
        List<TextChar> current = new ArrayList<>();
        TextChar previous = null;
        for (TextChar textChar : byY) {
            if (previous != null && textChar.y() - previous.y() > previous.height() * 0.5f) {
                rows.add(row(current, seen));
                current = new ArrayList<>();
            }
            current.add(textChar);
            previous = textChar;
        }
        if (!current.isEmpty()) {
            rows.add(row(current, seen));
        }

        Gutter gutter = rows.size() > 400 ? null : findGutter(rows, characters);
        if (gutter == null) {
            rows.sort(Comparator.comparingInt(Row::firstSeen));
            List<TextLine> lines = new ArrayList<>(rows.size());
            for (Row row : rows) {
                List<TextChar> ordered = new ArrayList<>(row.chars());
                ordered.sort(Comparator.comparingInt(seen::get));
                lines.add(buildLine(ordered));
            }
            return lines;
        }
        return columnOrder(rows, gutter, seen);
    }

    private static Row row(List<TextChar> chars, Map<TextChar, Integer> seen) {
        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        int firstSeen = Integer.MAX_VALUE;
        for (TextChar textChar : chars) {
            minX = Math.min(minX, textChar.x());
            maxX = Math.max(maxX, textChar.x() + textChar.width());
            firstSeen = Math.min(firstSeen, seen.get(textChar));
        }
        return new Row(chars, minX, maxX, chars.getFirst().y(), firstSeen);
    }

    // The widest vertical strip that no character sits in, with at least three rows worth of text on each side. A row drawn across the strip (a running head over two columns) does not disqualify it; such rows stay full width between the column segments they bound.
    private static Gutter findGutter(List<Row> rows, List<TextChar> characters) {
        double[] heights = characters.stream().map(TextChar::height).sorted().mapToDouble(Float::doubleValue).toArray();
        float medianHeight = heights.length == 0 ? 0f : (float) heights[heights.length / 2];
        float minWidth = Math.max(5f, 0.8f * medianHeight);

        List<Gutter> candidates = new ArrayList<>();
        for (Row a : rows) {
            for (Row b : rows) {
                if (b.minX() - a.maxX() >= minWidth) {
                    candidates.add(new Gutter(a.maxX(), b.minX()));
                }
            }
        }
        for (Row row : rows) {
            List<TextChar> ordered = new ArrayList<>(row.chars());
            ordered.sort(Comparator.comparingDouble(TextChar::x));
            for (int i = 1; i < ordered.size(); i++) {
                float gapLeft = ordered.get(i - 1).x() + ordered.get(i - 1).width();
                float gapRight = ordered.get(i).x();
                if (gapRight - gapLeft >= minWidth) {
                    candidates.add(new Gutter(gapLeft, gapRight));
                }
            }
        }
        candidates.sort(Comparator.comparingDouble((Gutter g) -> g.right() - g.left()).reversed());

        Set<Long> tried = new HashSet<>();
        for (Gutter gutter : candidates) {
            long key = ((long) Float.floatToIntBits(gutter.left()) << 32) | Float.floatToIntBits(gutter.right()) & 0xffffffffL;
            if (!tried.add(key)) {
                continue;
            }
            int left = 0;
            int right = 0;
            int both = 0;
            int crossing = 0;
            for (Row row : rows) {
                boolean inStrip = false;
                boolean before = false;
                boolean after = false;
                for (TextChar textChar : row.chars()) {
                    float charRight = textChar.x() + textChar.width();
                    if (textChar.x() < gutter.right() && charRight > gutter.left()) {
                        inStrip = true;
                    } else if (charRight <= gutter.left()) {
                        before = true;
                    } else if (textChar.x() >= gutter.right()) {
                        after = true;
                    }
                }
                if (inStrip) {
                    crossing++;
                } else if (before && after) {
                    both++;
                } else if (before) {
                    left++;
                } else if (after) {
                    right++;
                }
            }
            int leftSide = left + both;
            int rightSide = right + both;
            int placed = left + right + both;
            if (leftSide >= 3 && rightSide >= 3 && placed * 5 >= rows.size() * 3 && crossing * 4 <= rows.size()) {
                return gutter;
            }
        }
        return null;
    }

    private static List<TextLine> columnOrder(List<Row> rows, Gutter gutter, Map<TextChar, Integer> seen) {
        List<Row> byFirstSeen = new ArrayList<>(rows);
        byFirstSeen.sort(Comparator.comparingInt(Row::firstSeen));
        int rising = 0;
        int falling = 0;
        for (int i = 1; i < byFirstSeen.size(); i++) {
            float delta = byFirstSeen.get(i).y() - byFirstSeen.get(i - 1).y();
            if (delta > 0) {
                rising++;
            } else if (delta < 0) {
                falling++;
            }
        }
        float direction = rising >= falling ? 1f : -1f;
        Comparator<Row> reading = Comparator.comparingDouble(row -> row.y() * direction);

        List<Row> crossing = new ArrayList<>();
        List<Row> placed = new ArrayList<>();
        for (Row row : rows) {
            boolean inStrip = false;
            for (TextChar textChar : row.chars()) {
                if (textChar.x() < gutter.right() && textChar.x() + textChar.width() > gutter.left()) {
                    inStrip = true;
                    break;
                }
            }
            (inStrip ? crossing : placed).add(row);
        }
        crossing.sort(reading);

        List<TextLine> lines = new ArrayList<>();
        for (int s = 0; s <= crossing.size(); s++) {
            float from = s == 0 ? Float.NEGATIVE_INFINITY : crossing.get(s - 1).y() * direction;
            float to = s == crossing.size() ? Float.POSITIVE_INFINITY : crossing.get(s).y() * direction;
            List<Row> segment = new ArrayList<>();
            for (Row row : placed) {
                float key = row.y() * direction;
                if (key > from && key < to) {
                    segment.add(row);
                }
            }
            segment.sort(reading);
            for (Row row : segment) {
                List<TextChar> leftChars = side(row, gutter, true, seen);
                if (!leftChars.isEmpty()) {
                    lines.add(buildLine(leftChars));
                }
            }
            for (Row row : segment) {
                List<TextChar> rightChars = side(row, gutter, false, seen);
                if (!rightChars.isEmpty()) {
                    lines.add(buildLine(rightChars));
                }
            }
            if (s < crossing.size()) {
                List<TextChar> ordered = new ArrayList<>(crossing.get(s).chars());
                ordered.sort(Comparator.comparingInt(seen::get));
                lines.add(buildLine(ordered));
            }
        }
        return lines;
    }

    private static List<TextChar> side(Row row, Gutter gutter, boolean leftSide, Map<TextChar, Integer> seen) {
        List<TextChar> chars = new ArrayList<>();
        for (TextChar textChar : row.chars()) {
            boolean before = textChar.x() + textChar.width() <= gutter.left();
            boolean after = textChar.x() >= gutter.right();
            if (leftSide ? before : after) {
                chars.add(textChar);
            }
        }
        chars.sort(Comparator.comparingInt(seen::get));
        return chars;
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
