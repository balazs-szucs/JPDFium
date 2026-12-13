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
        // 0 = horizontal/unknown, -1 = column advancing toward smaller y,
        // +1 = column advancing toward larger y (PDFium y is the bottom ink
        // edge, origin at page bottom-left). A vertical column (rotated Tm
        // text or CID vertical writing) advances along y at (nearly) constant
        // x, so the horizontal y-proximity rule alone shreds it into one
        // line per glyph; columns are therefore recognised step by step.
        int verticalDir = 0;
        float lineMinX = Float.POSITIVE_INFINITY;
        float lineMaxX = Float.NEGATIVE_INFINITY;

        for (TextChar textChar : characters) {
            if (textChar.isNewline() || textChar.isWhitespace()) {
                // Separators never start a line: PDFium CR/LF and synthetic
                // spaces after a run would otherwise form wordless lines
                // (blank lines between vertical columns, whose trailing
                // separators sit off the horizontal-line path). They attach
                // to the current line (wordless at its end) or are dropped
                // from lines when leading; chars() still carries them.
                // Attaching must still allow column-direction locking: in a
                // vertical column the first step often lands on a synthetic
                // space (TJ gaps), and PDFium places it near the next glyph.
                if (!currentLineChars.isEmpty()) {
                    if (verticalDir == 0) {
                        TextChar prev = currentLineChars.get(currentLineChars.size() - 1);
                        int stepDir = verticalStepDir(prev, textChar);
                        if (stepDir != 0
                                && (Math.abs(textChar.y() - currentLineY) > lineThreshold
                                        || strongColumnStep(prev, textChar))) {
                            verticalDir = stepDir;
                        }
                    }
                    currentLineChars.add(textChar);
                    currentLineY = textChar.y();
                }
                continue;
            }
            if (!currentLineChars.isEmpty()) {
                TextChar prev = currentLineChars.get(currentLineChars.size() - 1);
                int stepDir = verticalStepDir(prev, textChar);
                boolean horizontal = Math.abs(textChar.y() - currentLineY) <= lineThreshold;
                boolean continues;
                if (verticalDir != 0) {
                    // Locked column: pairwise dominance is too strict for
                    // ink-shifted narrow glyphs (e.g. '.' after 'i' in rotated
                    // text), so continuation is judged against the column's
                    // accumulated x interval instead of the previous glyph.
                    // A zero-size separator as previous char (PDFium places
                    // vertical synthetics at the next glyph's bottom, dy ~ 0)
                    // steps from the glyph before it instead.
                    TextChar effectivePrev = prev;
                    if ((prev.width() == 0f && prev.height() == 0f) && currentLineChars.size() >= 2) {
                        effectivePrev = currentLineChars.get(currentLineChars.size() - 2);
                    }
                    continues = columnStepMatches(effectivePrev, textChar, verticalDir)
                            && xAlignsWithColumn(textChar, lineMinX, lineMaxX);
                } else if (stepDir != 0 && !horizontal) {
                    continues = true;
                    verticalDir = stepDir;
                } else if (stepDir != 0 && horizontal && strongColumnStep(prev, textChar)) {
                    // Both rules accept: a tight column step (e.g. CID vertical
                    // metrics advancing only ~0.2em per glyph) also satisfies
                    // y-proximity chaining. Strong x-alignment decides column.
                    continues = true;
                    verticalDir = stepDir;
                } else {
                    continues = horizontal;
                }
                if (!continues) {
                    lines.add(buildLine(currentLineChars, verticalDir));
                    currentLineChars.clear();
                    lineThreshold = textChar.height() * 0.5f;
                    verticalDir = 0;
                    lineMinX = Float.POSITIVE_INFINITY;
                    lineMaxX = Float.NEGATIVE_INFINITY;
                }
            }
            currentLineChars.add(textChar);
            currentLineY = textChar.y();
            if (textChar.x() < lineMinX) lineMinX = textChar.x();
            float rightX = textChar.x() + textChar.width();
            if (rightX > lineMaxX) lineMaxX = rightX;
        }

        lines.add(buildLine(currentLineChars, verticalDir));

        return lines;
    }

    /**
     * Direction of a vertical column step from prev to curr, or 0 when the step
     * is not column-like: the advance must be along y (dominant over x drift,
     * between 0.08em and 3em) and the glyphs' x intervals must align (same
     * column). Zero-width glyphs (PDFium synthetic spaces) align by point.
     */
    private static int verticalStepDir(TextChar prev, TextChar curr) {
        float ref = refSize(prev, curr);
        if (!(ref > 0f) || !Float.isFinite(ref)) return 0;
        double dy = (double) curr.y() - prev.y();
        if (dy == 0.0) return 0;
        double advance = Math.abs(dy);
        if (advance < 0.08 * ref || advance > 3.0 * ref) return 0;
        double centerDx = ((double) curr.x() + curr.width() / 2.0) - ((double) prev.x() + prev.width() / 2.0);
        if (advance <= 1.5 * Math.abs(centerDx)) return 0;
        if (!xAligned(prev, curr, ref)) return 0;
        return dy > 0 ? 1 : -1;
    }

    /** Locked-column step: advance along the column direction within sane bounds. */
    private static boolean columnStepMatches(TextChar prev, TextChar curr, int verticalDir) {
        float ref = refSize(prev, curr);
        if (!(ref > 0f) || !Float.isFinite(ref)) return false;
        double dy = (double) curr.y() - prev.y();
        if (verticalDir < 0 ? dy >= 0.0 : dy <= 0.0) return false;
        double advance = Math.abs(dy);
        return advance >= 0.02 * ref && advance <= 3.0 * ref;
    }

    /** Whether curr's x interval (or point, when zero-width) meets the column interval. */
    private static boolean xAlignsWithColumn(TextChar curr, float minX, float maxX) {
        float ref = refSize(curr, curr);
        double tol = ref > 0f ? 0.35 * ref : 0.0;
        if (curr.width() == 0f) {
            return curr.x() >= minX - tol && curr.x() <= maxX + tol;
        }
        double overlap = Math.min((double) maxX, (double) curr.x() + curr.width()) - Math.max((double) minX, curr.x());
        return overlap >= -(ref > 0f ? 0.05 * ref : 0.0);
    }

    private static boolean xAligned(TextChar prev, TextChar curr, float ref) {
        double prevLeft = prev.x();
        double prevRight = prevLeft + prev.width();
        double currLeft = curr.x();
        double currRight = currLeft + curr.width();
        if (prev.width() == 0f || curr.width() == 0f) {
            double tol = 0.35 * ref;
            if (prev.width() == 0f && curr.width() == 0f) return Math.abs(currLeft - prevLeft) <= tol;
            if (prev.width() == 0f) return prevLeft >= currLeft - tol && prevLeft <= currRight + tol;
            return currLeft >= prevLeft - tol && currLeft <= prevRight + tol;
        }
        double overlap = Math.min(prevRight, currRight) - Math.max(prevLeft, currLeft);
        return overlap >= -0.05 * ref;
    }

    /** Column step with near-identical x centre: too aligned to be baseline drift. */
    private static boolean strongColumnStep(TextChar prev, TextChar curr) {
        float ref = refSize(prev, curr);
        if (!(ref > 0f)) return false;
        double centerDx = ((double) curr.x() + curr.width() / 2.0) - ((double) prev.x() + prev.width() / 2.0);
        return Math.abs(centerDx) <= 0.1 * ref;
    }

    private static float refSize(TextChar a, TextChar b) {
        float ref = Math.max(a.fontSize(), b.fontSize());
        if (!(ref > 0f)) {
            ref = Math.max(Math.max(a.height(), b.height()), Math.max(a.width(), b.width()));
        }
        return ref;
    }

    private static TextLine buildLine(List<TextChar> lineChars, int verticalDir) {
        List<TextWord> words = buildWords(lineChars, verticalDir);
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
    // boxes, so inter-char gaps include side bearings; all thresholds are
    // therefore expressed in em (gap / reference font size), not points.
    // A TJ adjustment inserts a synthetic space once the advance gap passes
    // PDFium's own threshold (between -100 and -150 thousandths of an em in
    // probes), so synthetic spaces are re-decided here instead of trusted:
    // a word-sized gap flanked by similar word-sized gaps is letter
    // tracking inside one word, not a word break. Gaps with no separator at
    // all (TJ/Tm/Td fragments PDFium did not split) break only when they are
    // unambiguous: over half an em and over twice the line's median
    // intra-word gap, which keeps uniformly tracked (Tc) words intact.
    // The same model runs along y for vertical columns (verticalDir != 0):
    // TJ adjustments displace glyphs along the writing direction, so
    // rotated-Tm text and CID vertical writing (WMode 1 / Identity-V,
    // DW2/W2 advances) get vertical ink gaps instead of horizontal ones.
    private static final double TRACK_MIN_EM = 0.25;
    private static final double TRACK_SIMILARITY = 0.6;
    // Vertical ink gaps from PDFium vary more per glyph pair (rotated glyph
    // boxes shift bottoms by bearing differences; CID upright boxes come
    // from substitute-glyph bboxes), so a tracked neighbour must match the
    // boundary gap more closely, and not exceed it by a large factor (a
    // much larger neighbour means the boundary gap is the small one, e.g.
    // a TJ word gap whose ink gap came out smaller than plain gaps).
    // Uniform TJ/Tc tracking also shows up as uniform bottom-to-bottom
    // steps even when ink gaps do not, so vertical tracking accepts
    // either signal (gated to non-word-sized ink gaps, see below).
    private static final double TRACK_SIMILARITY_VERTICAL = 0.70;
    private static final double TRACK_SIMILARITY_VERTICAL_MAX = 2.5;
    private static final double TRACK_STEP_MIN_RATIO = 0.8;
    private static final double TRACK_STEP_MAX_RATIO = 1.25;
    // Step uniformity only rescues a synthetic boundary whose ink gap is
    // not word-sized: a word-sized ink gap (>= this) is decided by the
    // ink-gap test alone, since rotated bottom steps are bearing-noisy
    // enough that a TJ word-gap step can look uniform (probes: V8).
    private static final double TRACK_STEP_MAX_GAP_EM = 0.30;
    private static final double GEOMETRY_BREAK_EM = 0.5;
    private static final double GEOMETRY_MEDIAN_FACTOR = 2.0;

    private static List<TextWord> buildWords(List<TextChar> lineChars, int verticalDir) {
        // Glyphs only, plus for each glyph how it was separated from its
        // predecessor: none, by a real whitespace glyph (hard), or only by
        // synthetic space(s) PDFium inserted for a TJ/Tm/Td gap (candidate).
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
        double[] stepEm = verticalDir != 0 ? new double[n] : null;
        gapEm[0] = Double.NaN;
        if (stepEm != null) stepEm[0] = Double.NaN;
        for (int i = 1; i < n; i++) {
            gapEm[i] = gapEmBetween(glyphs.get(i - 1), glyphs.get(i), verticalDir);
            if (stepEm != null) {
                stepEm[i] = stepEmBetween(glyphs.get(i - 1), glyphs.get(i), verticalDir);
            }
        }
        double medianPlainGap = medianPlainGap(gapEm, hardBefore, syntheticBefore);

        List<TextWord> words = new ArrayList<>();
        List<TextChar> currentWord = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (i > 0 && isWordBreak(i, gapEm, stepEm, hardBefore, syntheticBefore, medianPlainGap, verticalDir)) {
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

    /** Ink gap between two glyphs in em along the line direction, or NaN when neither carries a usable size. */
    private static double gapEmBetween(TextChar prev, TextChar curr, int verticalDir) {
        float ref = Math.max(prev.fontSize(), curr.fontSize());
        if (!(ref > 0f)) ref = Math.max(prev.height(), curr.height());
        if (!(ref > 0f) || !Float.isFinite(ref)) return Double.NaN;
        double gap;
        if (verticalDir < 0) {
            gap = (double) prev.y() - ((double) curr.y() + curr.height());
        } else if (verticalDir > 0) {
            gap = (double) curr.y() - ((double) prev.y() + prev.height());
        } else {
            gap = (double) curr.x() - ((double) prev.x() + prev.width());
        }
        return gap / ref;
    }

    /** Median gap (in em) over boundaries with no separator glyph: the line's intra-word baseline. */
    private static double medianPlainGap(double[] gapEm, List<Boolean> hardBefore, List<Boolean> syntheticBefore) {
        double[] plain = new double[gapEm.length];
        int count = 0;
        for (int i = 1; i < gapEm.length; i++) {
            if (!hardBefore.get(i) && !syntheticBefore.get(i) && Double.isFinite(gapEm[i])) {
                plain[count++] = gapEm[i];
            }
        }
        if (count == 0) return Double.NaN;
        java.util.Arrays.sort(plain, 0, count);
        int mid = count / 2;
        return count % 2 == 1 ? plain[mid] : (plain[mid - 1] + plain[mid]) / 2.0;
    }

    /** Bottom-to-bottom advance between glyphs in em, signed along the column direction. */
    private static double stepEmBetween(TextChar prev, TextChar curr, int verticalDir) {
        float ref = Math.max(prev.fontSize(), curr.fontSize());
        if (!(ref > 0f)) ref = Math.max(prev.height(), curr.height());
        if (!(ref > 0f) || !Float.isFinite(ref)) return Double.NaN;
        double step = verticalDir < 0
                ? (double) prev.y() - curr.y()
                : (double) curr.y() - prev.y();
        return step / ref;
    }

    private static boolean isWordBreak(int boundary, double[] gapEm, double[] stepEm,
                                       List<Boolean> hardBefore, List<Boolean> syntheticBefore,
                                       double medianPlainGap, int verticalDir) {
        if (hardBefore.get(boundary)) return true;
        double gap = gapEm[boundary];
        if (syntheticBefore.get(boundary)) {
            return !isTrackingGap(boundary, gapEm, stepEm, hardBefore, verticalDir);
        }
        // No separator glyph: PDFium saw no word gap. Break only on a gap
        // that cannot be bearings or uniform tracking.
        return Double.isFinite(gap) && gap > GEOMETRY_BREAK_EM
                && (Double.isNaN(medianPlainGap) || gap > GEOMETRY_MEDIAN_FACTOR * medianPlainGap);
    }

    /**
     * A synthetic-space gap is tracking (inside one word) when the gaps
     * immediately before and after it are themselves word-sized and of
     * similar size; at the edge of a run one tracked neighbour suffices.
     * A word gap next to ordinary intra-word gaps stays a break.
     */
    private static boolean isTrackingGap(int boundary, double[] gapEm, double[] stepEm,
                                         List<Boolean> hardBefore, int verticalDir) {
        double gap = gapEm[boundary];
        if (!Double.isFinite(gap)) return false;
        boolean hasLeft = boundary >= 2 && !hardBefore.get(boundary - 1);
        boolean hasRight = boundary + 1 < gapEm.length && !hardBefore.get(boundary + 1);
        if (verticalDir != 0) {
            return isTrackingGapVertical(boundary, gap, gapEm, stepEm, hasLeft, hasRight);
        }
        boolean leftTracked = hasLeft && isSimilarTrackingGap(gapEm[boundary - 1], gap, TRACK_SIMILARITY);
        boolean rightTracked = hasRight && isSimilarTrackingGap(gapEm[boundary + 1], gap, TRACK_SIMILARITY);
        if (hasLeft && hasRight) return leftTracked && rightTracked;
        if (hasLeft) return leftTracked;
        if (hasRight) return rightTracked;
        return false;
    }

    /**
     * Vertical tracking accepts either of the two signals PDFium boxes carry:
     * ink gaps similar to the boundary gap (two-sided, at the stricter
     * vertical similarity), or bottom-to-bottom steps uniform with the
     * boundary step (the surviving signal when substitute-glyph ink boxes
     * make ink gaps vary per glyph pair, e.g. CID upright text).
     */
    private static boolean isTrackingGapVertical(int boundary, double gap, double[] gapEm, double[] stepEm,
                                                 boolean hasLeft, boolean hasRight) {
        boolean leftInk = hasLeft && isSimilarTrackingGapVertical(gapEm[boundary - 1], gap);
        boolean rightInk = hasRight && isSimilarTrackingGapVertical(gapEm[boundary + 1], gap);
        boolean inkTracked;
        if (hasLeft && hasRight) inkTracked = leftInk && rightInk;
        else if (hasLeft) inkTracked = leftInk;
        else if (hasRight) inkTracked = rightInk;
        else inkTracked = false;
        if (inkTracked) return true;

        if (gap >= TRACK_STEP_MAX_GAP_EM) return false;
        if (stepEm == null || !Double.isFinite(stepEm[boundary]) || stepEm[boundary] <= 0) return false;
        double step = stepEm[boundary];
        if (hasLeft && !isUniformStep(stepEm[boundary - 1], step)) return false;
        if (hasRight && !isUniformStep(stepEm[boundary + 1], step)) return false;
        return hasLeft || hasRight;
    }

    private static boolean isSimilarTrackingGapVertical(double neighbour, double gap) {
        return Double.isFinite(neighbour) && neighbour >= TRACK_MIN_EM
                && neighbour >= TRACK_SIMILARITY_VERTICAL * gap
                && neighbour <= TRACK_SIMILARITY_VERTICAL_MAX * gap;
    }

    private static boolean isUniformStep(double neighbour, double step) {
        return Double.isFinite(neighbour) && neighbour > 0
                && neighbour >= TRACK_STEP_MIN_RATIO * step
                && neighbour <= TRACK_STEP_MAX_RATIO * step;
    }

    private static boolean isSimilarTrackingGap(double neighbour, double gap, double similarity) {
        return Double.isFinite(neighbour) && neighbour >= TRACK_MIN_EM
                && neighbour >= similarity * gap;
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
