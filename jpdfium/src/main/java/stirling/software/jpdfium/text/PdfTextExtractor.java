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

    /**
     * Groups characters into lines in geometric reading order: lines
     * top-to-bottom, characters within a line left-to-right (ascending
     * {@code x}). Content order is not trusted: producers routinely draw
     * runs out of order (footers first, right-to-left glyph placement,
     * interleaved columns), and PDFium returns characters in content
     * order. Callers needing logical (content) order for bidi text should
     * use {@link PageText#chars()}.
     *
     * <p>Grouping is script-aware: glyphs first cluster into rows by
     * bottom-edge proximity, then script rows (superscripts, subscripts,
     * primes: smaller or short glyphs raised/lowered beside a host row,
     * as TeX math sets them) merge into their host row instead of becoming
     * lines of their own above/below it. Stacked sub+super pairs share one
     * column beside the base glyph, so a script row may overlap a
     * host glyph already carrying a script. Fraction numerator/denominator
     * rows stay separate lines (no horizontal neighbour within reach).
     * Vertical (rotated) runs are not merged into lines here; use
     * {@code PdfColumnExtractor} bounded extraction for those.
     */
    static List<TextLine> buildLines(List<TextChar> characters) {
        if (characters.isEmpty()) return List.of();

        List<TextChar> sorted = new ArrayList<>(characters);
        sorted.sort(Comparator.comparingDouble(TextChar::y));

        List<Row> rows = new ArrayList<>();
        for (TextChar c : sorted) {
            Row row = rows.isEmpty() ? null : rows.getLast();
            // Tolerance from the row's size only: PDFium inserts zero-height
            // space chars (size 1) between runs, and letting their size
            // shrink the tolerance would split the row at every run break.
            if (row != null && Math.abs(c.y() - row.meanY) <= Math.max(0.8f, ROW_TOLERANCE * row.maxSize)) {
                row.add(c);
                continue;
            }
            rows.add(new Row(c));
        }
        for (Row row : rows) {
            row.chars.sort(Comparator.comparingDouble(TextChar::x));
        }
        mergeScriptRows(rows);

        rows.sort((a, b) -> {
            int byTop = Float.compare(b.maxY, a.maxY);
            return byTop != 0 ? byTop : Float.compare(a.minX, b.minX);
        });

        List<TextLine> lines = new ArrayList<>(rows.size());
        for (Row row : rows) {
            lines.add(buildLine(row.chars));
        }
        return lines;
    }

    private static final float ROW_TOLERANCE = 0.3f;

    private static final float SCRIPT_MAX_SHARE = 0.86f;

    private static final float SCRIPT_REACH = 0.62f;

    private static float sizeOf(TextChar c) {
        return c.fontSize() > 0 ? c.fontSize() : Math.max(c.height(), 1f);
    }

    private static float effHeight(TextChar c) {
        // PDFium inserts zero-height space characters; treat them as points.
        return Math.max(c.height(), 0f);
    }

    private static final class Row {
        final List<TextChar> chars = new ArrayList<>();
        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        float maxSize;
        float meanY;
        private double sumY;

        Row(TextChar first) {
            add(first);
        }

        void add(TextChar c) {
            chars.add(c);
            updateStats(c);
        }

        private void addAt(int idx, TextChar c) {
            chars.add(idx, c);
            updateStats(c);
        }

        private void updateStats(TextChar c) {
            sumY += c.y();
            meanY = (float) (sumY / chars.size());
            minY = Math.min(minY, c.y());
            maxY = Math.max(maxY, c.y() + effHeight(c));
            minX = Math.min(minX, c.x());
            maxX = Math.max(maxX, c.x() + c.width());
            maxSize = Math.max(maxSize, sizeOf(c));
        }

        void absorb(Row other) {
            // Insert each script cluster as a block beside its anchor glyph
            // (see insertClusters) instead of appending and re-sorting by
            // x, which would interleave a stacked script column.
            float gapLimit = 0.5f * maxSize;
            float band = 0.25f * maxSize;
            int start = 0;
            for (int i = 1; i <= other.chars.size(); i++) {
                if (i < other.chars.size()
                        && other.chars.get(i).x() - other.chars.get(i - 1).x() - other.chars.get(i - 1).width()
                                <= gapLimit) {
                    continue;
                }
                List<TextChar> cluster = other.chars.subList(start, i);
                float colLeft = cluster.getFirst().x();
                int idx = chars.size();
                for (int k = 0; k < chars.size(); k++) {
                    TextChar h = chars.get(k);
                    if (h.x() > colLeft + band
                            || Math.abs(h.x() - colLeft) <= band && h.index() > cluster.getFirst().index()) {
                        idx = k;
                        break;
                    }
                }
                for (TextChar c : cluster) {
                    addAt(idx++, c);
                }
                start = i;
            }
        }
    }

    private static void mergeScriptRows(List<Row> rows) {
        boolean changed = true;
        while (changed) {
            changed = false;
            // Top row first (rows are in ascending-y creation order):
            // superscripts attach before subscripts, so a wide subscript
            // block later inserts as one block beside its anchor instead of
            // having a superscript inserted into its middle.
            for (int i = rows.size() - 1; i >= 0; i--) {
                Row host = null;
                for (int j = 0; j < rows.size(); j++) {
                    if (j == i) {
                        continue;
                    }
                    Row candidate = rows.get(j);
                    if (isScriptOf(rows.get(i), candidate)
                            && (host == null || candidate.maxSize > host.maxSize)) {
                        host = candidate;
                    }
                }
                if (host != null) {
                    host.absorb(rows.get(i));
                    rows.remove(i);
                    changed = true;
                    break;
                }
            }
        }
    }

    private static boolean isScriptOf(Row s, Row host) {
        float hostSize = host.maxSize;
        boolean lonePrime = s.chars.size() == 1 && s.maxSize <= hostSize
                && s.minY >= host.maxY - 0.25f * effHeight(s.chars.getFirst());
        if ((s.maxSize > SCRIPT_MAX_SHARE * hostSize && !lonePrime)
                || s.chars.size() > Math.max(12, host.chars.size())) {
            return false;
        }
        float vGap = Math.max(host.minY - s.maxY, s.minY - host.maxY);
        if (vGap > SCRIPT_REACH * hostSize) {
            return false;
        }
        List<TextChar> glyphs = new ArrayList<>(s.chars);
        glyphs.sort(Comparator.comparingDouble(TextChar::x));
        float gapLimit = 0.5f * hostSize;
        float clusterLeft = glyphs.getFirst().x();
        float clusterRight = clusterLeft + glyphs.getFirst().width();
        for (int i = 1; i <= glyphs.size(); i++) {
            if (i < glyphs.size() && glyphs.get(i).x() - clusterRight <= gapLimit) {
                clusterRight = Math.max(clusterRight, glyphs.get(i).x() + glyphs.get(i).width());
                continue;
            }
            if (!touchesHost(clusterLeft, clusterRight, s, host)) {
                return false;
            }
            if (i < glyphs.size()) {
                clusterLeft = glyphs.get(i).x();
                clusterRight = clusterLeft + glyphs.get(i).width();
            }
        }
        return true;
    }

    private static boolean touchesHost(float left, float right, Row s, Row host) {
        float clusterWidth = right - left;
        boolean touches = false;
        for (TextChar g : host.chars) {
            float overlapX = Math.min(right, g.x() + g.width()) - Math.max(left, g.x());
            // Main-size host glyphs veto on x-overlap (fraction rows, next
            // lines, accents over a letter); script-size glyphs already in
            // the host share the script column, so they do not veto.
            if (sizeOf(g) > SCRIPT_MAX_SHARE * host.maxSize
                    && overlapX > Math.min(Math.max(g.width(), 0.01f), clusterWidth) * 0.5f) {
                return false;
            }
            float reach = 0.5f * Math.max(s.maxSize, sizeOf(g)) + 0.5f * Math.max(g.width(), 0f);
            if (left >= g.x() && left - (g.x() + g.width()) <= reach) {
                touches = true;
            }
        }
        return touches;
    }

    private static TextLine buildLine(List<TextChar> lineChars) {
        // Rows arrive in reading order (x-sorted, script blocks inserted by
        // absorb); do not re-sort by x here, which would interleave a
        // stacked script column back apart.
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
