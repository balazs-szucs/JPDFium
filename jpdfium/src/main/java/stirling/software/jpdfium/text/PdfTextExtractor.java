package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.PdfFontAuditor;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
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
        return extractPage(doc, pageIndex, new AbsentEncodingFonts(doc));
    }

    private static PageText extractPage(PdfDocument doc, int pageIndex, AbsentEncodingFonts absentEncoding) {
        List<TextChar> chars;
        try (PdfPage page = doc.page(pageIndex)) {
            byte[] packed = page.extractTextCharsPacked();
            chars = packed != null
                    ? parseCharsPacked(packed)
                    : parseCharsJson(page.extractTextJson());
        }
        // The page is closed before the font inventory runs: inventorying a
        // modified document serializes it, which must not race an open page.
        chars = absentEncoding.remapIfNeeded(chars, pageIndex);
        List<TextLine> lines = buildLines(chars);
        return new PageText(pageIndex, lines, chars);
    }

    /**
     * Extract structured text from all pages.
     *
     * @param doc open PDF document
     * @return list of page text results
     */
    public static List<PageText> extractAll(PdfDocument doc) {
        AbsentEncodingFonts absentEncoding = new AbsentEncodingFonts(doc);
        List<PageText> results = new ArrayList<>();
        for (int i = 0; i < doc.pageCount(); i++) {
            results.add(extractPage(doc, i, absentEncoding));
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

    // ---------- absent-/Encoding default resolution ----------
    //
    // PDFium (like PDFBox) decodes a simple font with no /Encoding entry as
    // StandardEncoding when the font is non-symbolic, so a producer that
    // wrote WinAnsi bytes but omitted /Encoding extracts as cafe-acute ->
    // caf + Oslash (0xE9) and copyright sign -> quotesingle (0xA9).
    // Producers in the wild overwhelmingly emit WinAnsi/Latin-1 bytes in
    // that situation, so extraction re-decodes those fonts as WinAnsi:
    // recover the Standard code from the delivered unicode, then map the
    // code through WinAnsi. Fonts that carry any /Encoding (name or
    // dictionary), a /ToUnicode CMap, or the symbolic flag are untouched,
    // as are ASCII-range characters (the two Standard/WinAnsi ambiguities
    // below 0x80 never arise from a Standard-decoded ASCII stream: PDFium
    // maps 0x27/0x60 there to U+2019/U+2018, so a delivered U+0027/U+0060
    // can only have come from a high code).

    /** PDFium StandardEncoding table entries for codes 0x80..0xFF (0 = undefined). */
    private static final int[] STANDARD_HIGH = {
            0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0000, 0x00A1, 0x00A2, 0x00A3, 0x2044, 0x00A5, 0x0192, 0x00A7,
            0x00A4, 0x0027, 0x201C, 0x00AB, 0x2039, 0x203A, 0xFB01, 0xFB02,
            0x0000, 0x2013, 0x2020, 0x2021, 0x00B7, 0x0000, 0x00B6, 0x2022,
            0x201A, 0x201E, 0x201D, 0x00BB, 0x2026, 0x2030, 0x0000, 0x00BF,
            0x0000, 0x0060, 0x00B4, 0x02C6, 0x02DC, 0x00AF, 0x02D8, 0x02D9,
            0x00A8, 0x0000, 0x02DA, 0x00B8, 0x0000, 0x02DD, 0x02DB, 0x02C7,
            0x2014, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0000, 0x00C6, 0x0000, 0x00AA, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0141, 0x00D8, 0x0152, 0x00BA, 0x0000, 0x0000, 0x0000, 0x0000,
            0x0000, 0x00E6, 0x0000, 0x0000, 0x0000, 0x0131, 0x0000, 0x0000,
            0x0142, 0x00F8, 0x0153, 0x00DF, 0x0000, 0x0000, 0x0000, 0x0000,
    };

    /** PDFium Adobe WinAnsi table entries for codes 0x80..0x9F. */
    private static final int[] WINANSI_80_9F = {
            0x20AC, 0x2022, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021,
            0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0x2022, 0x017D, 0x2022,
            0x2022, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014,
            0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0x2022, 0x017E, 0x0178,
    };

    /** Unicode -> Standard code (0x80..0xFF) inverse; the high table has no duplicates. */
    private static final Map<Integer, Integer> STANDARD_HIGH_INVERSE = buildStandardHighInverse();

    private static Map<Integer, Integer> buildStandardHighInverse() {
        Map<Integer, Integer> inverse = new HashMap<>();
        for (int code = 0x80; code <= 0xFF; code++) {
            int unicode = STANDARD_HIGH[code - 0x80];
            if (unicode != 0) inverse.putIfAbsent(unicode, code);
        }
        return Map.copyOf(inverse);
    }

    static int winAnsiUnicode(int code) {
        if (code < 0x80) return code;
        if (code < 0xA0) return WINANSI_80_9F[code - 0x80];
        if (code == 0xA0) return 0x20;
        if (code == 0xAD) return 0x2D;
        return code;
    }

    /** Strip a six-letter subset prefix ("ABCDEF+Arial" -&gt; "Arial"); null becomes empty. */
    static String normalizeFontName(String fontName) {
        if (fontName == null) return "";
        if (fontName.length() > 7 && fontName.charAt(6) == '+') {
            boolean subset = true;
            for (int i = 0; i < 6; i++) {
                char c = fontName.charAt(i);
                if (c < 'A' || c > 'Z') {
                    subset = false;
                    break;
                }
            }
            if (subset) return fontName.substring(7);
        }
        return fontName;
    }

    /**
     * Re-decode high characters of absent-{@code /Encoding} candidate fonts
     * from PDFium's Standard default to WinAnsi. {@code candidateNames} holds
     * normalized font names (see {@link #normalizeFontName(String)}).
     */
    static List<TextChar> remapAbsentEncodingHighChars(List<TextChar> chars, Set<String> candidateNames) {
        if (candidateNames.isEmpty()) return chars;
        List<TextChar> remapped = new ArrayList<>(chars.size());
        for (TextChar ch : chars) {
            int unicode = ch.unicode();
            int code = -1;
            if (candidateNames.contains(normalizeFontName(ch.fontName()))) {
                Integer standardCode = STANDARD_HIGH_INVERSE.get(unicode);
                if (standardCode != null) {
                    code = standardCode;
                } else if (unicode >= 0x80 && unicode <= 0xFF && STANDARD_HIGH[unicode - 0x80] == 0) {
                    // Undefined Standard slot: PDFium delivers the raw code
                    // as the unicode (identity fallback), so the code is the
                    // delivered value itself.
                    code = unicode;
                }
            }
            if (code >= 0x80) {
                int winAnsi = winAnsiUnicode(code);
                if (winAnsi != unicode) {
                    remapped.add(new TextChar(ch.index(), winAnsi, ch.x(), ch.y(),
                            ch.width(), ch.height(), ch.fontName(), ch.fontSize()));
                    continue;
                }
            }
            remapped.add(ch);
        }
        return remapped;
    }

    /**
     * Lazily resolves, per page, the normalized names of simple non-symbolic
     * fonts that carry no {@code /Encoding} and no {@code /ToUnicode}. Matching
     * is by font name only (the packed record carries no resource name), so a
     * name is a candidate only when every font resource with that name on the
     * page is eligible; mixed-encoding reuse of one base name is left alone.
     * Any inventory/audit failure degrades to no remapping, never to a failed
     * extraction. The inventory is loaded at most once per resolver (shared
     * across {@link #extractAll(PdfDocument)} pages) and only when a page
     * actually contains a high character.
     */
    private static final class AbsentEncodingFonts {
        private final PdfDocument doc;
        private List<PdfFontAuditor.FontResource> inventory;
        private Map<String, Integer> auditFlagsByName;
        private final Map<Integer, Set<String>> candidatesByPage = new HashMap<>();

        AbsentEncodingFonts(PdfDocument doc) {
            this.doc = doc;
        }

        List<TextChar> remapIfNeeded(List<TextChar> chars, int pageIndex) {
            boolean hasHigh = false;
            for (TextChar ch : chars) {
                if (ch.unicode() >= 0x80) {
                    hasHigh = true;
                    break;
                }
            }
            if (!hasHigh) return chars;
            Set<String> candidates = candidatesByPage.computeIfAbsent(pageIndex, this::computeCandidates);
            return remapAbsentEncodingHighChars(chars, candidates);
        }

        private Set<String> computeCandidates(int pageIndex) {
            try {
                if (inventory == null) {
                    inventory = PdfFontAuditor.inventoryAvailable()
                            ? PdfFontAuditor.inventory(doc)
                            : List.of();
                }
                Map<String, Boolean> eligibleByName = new HashMap<>();
                boolean anyEligible = false;
                for (PdfFontAuditor.FontResource resource : inventory) {
                    if (!resource.pages().contains(pageIndex)) continue;
                    String name = normalizeFontName(resource.baseName());
                    boolean eligible = isEligible(resource, name);
                    anyEligible |= eligible;
                    eligibleByName.merge(name, eligible, (a, b) -> a && b);
                }
                if (!anyEligible) return Set.of();
                Map<String, Integer> flags = auditFlags();
                Set<String> candidates = new HashSet<>();
                for (PdfFontAuditor.FontResource resource : inventory) {
                    if (!resource.pages().contains(pageIndex)) continue;
                    String name = normalizeFontName(resource.baseName());
                    if (!Boolean.TRUE.equals(eligibleByName.get(name))) continue;
                    Integer fontFlags = flags.get(name);
                    if (fontFlags != null && (fontFlags & PdfFontAuditor.FLAG_SYMBOLIC) != 0) continue;
                    candidates.add(name);
                }
                return Set.copyOf(candidates);
            } catch (RuntimeException e) {
                return Set.of();
            }
        }

        private Map<String, Integer> auditFlags() {
            if (auditFlagsByName == null) {
                Map<String, Integer> flags = new HashMap<>();
                if (PdfFontAuditor.isSupported()) {
                    for (PdfFontAuditor.FontInfo font : PdfFontAuditor.audit(doc).fonts()) {
                        flags.put(normalizeFontName(font.baseName()), font.flags());
                    }
                }
                auditFlagsByName = flags;
            }
            return auditFlagsByName;
        }

        private static boolean isEligible(PdfFontAuditor.FontResource resource, String name) {
            String subtype = resource.subtype();
            if (!"Type1".equals(subtype) && !"MMType1".equals(subtype) && !"TrueType".equals(subtype)) {
                return false;
            }
            if (!resource.encoding().isEmpty() || resource.hasToUnicode() || resource.cid()) return false;
            return !"Symbol".equals(name) && !"ZapfDingbats".equals(name);
        }
    }
}
