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

    public static PageText extractPageWithUnicodeRecovery(PdfDocument doc, int pageIndex) {
        PageText nativePage = extractPage(doc, pageIndex);
        UnicodeRecovery recovery = recoveryFor(doc);
        if (recovery == null) return nativePage;
        try {
            List<TextChar> recovered = recovery.recoverPage(pageIndex, nativePage.chars());
            if (recovered == nativePage.chars()) return nativePage;
            return new PageText(pageIndex, buildLines(recovered), recovered);
        } catch (RuntimeException _) {
            return nativePage;
        }
    }

    public static List<PageText> extractAllWithUnicodeRecovery(PdfDocument doc) {
        UnicodeRecovery recovery = recoveryFor(doc);
        List<PageText> results = new ArrayList<>();
        for (int i = 0; i < doc.pageCount(); i++) {
            PageText nativePage = extractPage(doc, i);
            if (recovery == null) {
                results.add(nativePage);
                continue;
            }
            try {
                List<TextChar> recovered = recovery.recoverPage(i, nativePage.chars());
                results.add(recovered == nativePage.chars()
                        ? nativePage
                        : new PageText(i, buildLines(recovered), recovered));
            } catch (RuntimeException _) {
                results.add(nativePage);
            }
        }
        return results;
    }

    private static UnicodeRecovery recoveryFor(PdfDocument doc) {
        try {
            if (doc == null || doc.isContentModified() || doc.contentGeneration() != 0) return null;
            byte[] bytes = doc.sourceBytes();
            if (bytes == null && doc.sourcePath() != null) {
                bytes = java.nio.file.Files.readAllBytes(doc.sourcePath());
            }
            if (bytes == null || bytes.length > 64 * 1024 * 1024) return null;
            return UnicodeRecovery.parse(bytes);
        } catch (Exception _) {
            return null;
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

    static List<TextLine> buildLines(List<TextChar> characters) {
        if (characters.isEmpty()) return List.of();

        List<TextLine> lines = new ArrayList<>();
        List<TextChar> currentLineChars = new ArrayList<>();
        TextChar lastTextChar = null;
        boolean vertical = false;
        float currentLineY = characters.getFirst().y();
        float lineThreshold = characters.getFirst().height() * 0.5f;

        for (TextChar textChar : characters) {
            if (currentLineChars.isEmpty()) {
                currentLineChars.add(textChar);
                if (!isSyntheticSeparator(textChar)) {
                    lastTextChar = textChar;
                    currentLineY = textChar.y();
                    lineThreshold = textChar.height() * 0.5f;
                }
                continue;
            }
            if (vertical) {
                if (isSyntheticSeparator(textChar)
                        || (lastTextChar != null && followsVertically(lastTextChar, textChar, true))) {
                    currentLineChars.add(textChar);
                    if (!isSyntheticSeparator(textChar)) lastTextChar = textChar;
                } else {
                    emitLine(lines, currentLineChars, true);
                    currentLineChars.clear();
                    vertical = false;
                    currentLineChars.add(textChar);
                    if (!isSyntheticSeparator(textChar)) {
                        lastTextChar = textChar;
                        currentLineY = textChar.y();
                        lineThreshold = textChar.height() * 0.5f;
                    } else {
                        lastTextChar = null;
                    }
                }
                continue;
            }
            if (lastTextChar != null && followsVertically(lastTextChar, textChar, false)) {
                vertical = true;
                currentLineChars.add(textChar);
                lastTextChar = textChar;
                continue;
            }
            if (!isSyntheticSeparator(textChar) && Math.abs(textChar.y() - currentLineY) > lineThreshold) {
                emitLine(lines, currentLineChars, false);
                currentLineChars.clear();
                currentLineChars.add(textChar);
                lastTextChar = textChar;
                currentLineY = textChar.y();
                lineThreshold = textChar.height() * 0.5f;
                continue;
            }
            currentLineChars.add(textChar);
            if (!isSyntheticSeparator(textChar)) {
                lastTextChar = textChar;
                currentLineY = textChar.y();
            }
        }

        emitLine(lines, currentLineChars, vertical);

        return lines;
    }

    private static boolean isSyntheticSeparator(TextChar c) {
        return (c.unicode() == '\n' || c.unicode() == '\r')
                && (c.fontName() == null || c.fontName().isEmpty());
    }

    private static boolean followsVertically(TextChar prev, TextChar c, boolean established) {
        float size = Math.max(prev.fontSize(), c.fontSize());
        if (size <= 0 || prev.fontSize() <= 0 || c.fontSize() <= 0) return false;
        if (Math.abs(c.fontSize() - prev.fontSize()) > 0.1f * size) return false;
        if (!established && !(verticalCapable(prev.unicode()) && verticalCapable(c.unicode()))) return false;
        float centerDx = Math.abs(c.x() + c.width() * 0.5f - (prev.x() + prev.width() * 0.5f));
        float tolerance = established ? 0.4f : 0.2f;
        if (centerDx >= tolerance * size) return false;
        float centerStep = Math.abs(c.y() + c.height() * 0.5f - (prev.y() + prev.height() * 0.5f));
        return centerStep > 0.7f * size && centerStep < 1.7f * size;
    }

    private static boolean verticalCapable(int cp) {
        if (cp < 0x1100) return false;
        Character.UnicodeScript script = Character.UnicodeScript.of(cp);
        if (script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL
                || script == Character.UnicodeScript.MONGOLIAN) {
            return true;
        }
        Character.UnicodeBlock block = Character.UnicodeBlock.of(cp);
        return block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.VERTICAL_FORMS
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_FORMS
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS && cp < 0xFF61;
    }

    /** Emits one accumulated line */
    private static void emitLine(List<TextLine> lines, List<TextChar> lineChars, boolean vertical) {
        if (lineChars.isEmpty()) return;
        if (!vertical) {
            lines.add(buildLine(lineChars));
            return;
        }
        long textCount = lineChars.stream().filter(c -> !isSyntheticSeparator(c)).count();
        if (textCount >= 3) {
            lines.add(buildLine(lineChars));
            return;
        }
        List<TextChar> single = new ArrayList<>(1);
        for (TextChar c : lineChars) {
            if (isSyntheticSeparator(c) && !single.isEmpty()) {
                single.add(c);
                continue;
            }
            if (!single.isEmpty()) {
                lines.add(buildLine(single));
                single.clear();
            }
            single.add(c);
        }
        if (!single.isEmpty()) lines.add(buildLine(single));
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
