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
import java.util.Collections;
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

    // ------------------------------------------------------------------
    // Reading-order line assembly.
    //
    // PDFium hands us characters in content-stream order, which is not
    // reading order: two-column pages may interleave columns line by
    // line, a sidebar may be drawn before the body, right-column-first
    // streams exist, and rotated text advances in y instead of x. The
    // previous assembler trusted stream order and split lines only on
    // y jumps between consecutive characters, so same-baseline columns
    // merged into one line, rotated strings shattered into one line per
    // character, and line order followed the stream instead of the page.
    //
    // This assembler is purely geometric (native character order is
    // PDFium's and is preserved in PageText.chars):
    //   1. group consecutive stream neighbours into runs and classify
    //      each run's advance direction (horizontal / vertical /
    //      diagonal) from centre-to-centre steps;
    //   2. merge horizontal runs into lines by baseline proximity
    //      (short vertical/diagonal fragments such as superscripts and
    //      spaces attach to the baseline they sit on);
    //   3. merge vertical runs by x-baseline proximity and order them
    //      by writing direction; diagonal runs stay whole and merge
    //      only when collinear and close;
    //   4. split horizontal lines into segments at large gaps
    //      (column gutters / table-cell candidates). When the segments
    //      form a genuine two-column layout (exactly two start-x
    //      clusters, side by side, with a clear gutter), emit them
    //      column by column, with full-width spanning lines separating
    //      bands. Otherwise fall back to geometric row-major order
    //      (top-to-bottom, left-to-right, as in MuPDF sort=True), which
    //      keeps tables row-major;
    //   5. split words on whitespace characters and on geometric gaps
    //      (many generators position words without emitting a space).
    // ------------------------------------------------------------------

    private enum Orient { H, V, D }

    private enum StepKind { NONE, TINY, H, V, D }

    private record Frag(List<TextChar> chars, Orient orient) {}

    private static final class MutLine {
        final Orient orient;
        final List<TextChar> chars = new ArrayList<>();
        float dirX;
        float dirY;
        int stepPos;
        int stepNeg;

        MutLine(Orient orient) {
            this.orient = orient;
        }

        void addChars(List<TextChar> fragChars) {
            for (int i = 1; i < fragChars.size(); i++) {
                float dx = centreX(fragChars.get(i)) - centreX(fragChars.get(i - 1));
                if (dx > 0.5f) stepPos++;
                else if (dx < -0.5f) stepNeg++;
            }
            chars.addAll(fragChars);
        }

        boolean descending() {
            int total = stepPos + stepNeg;
            return total >= 2 && stepNeg > stepPos && stepNeg * 10 > total * 7;
        }
    }

    private static final class Item {
        Orient orient;
        List<TextChar> chars;
        boolean desc;
        float x;
        float right;
        float topY;
        float bottomY;
        float medSize;
        int cluster = -1;
        boolean spanning;
    }

    static List<TextLine> buildLines(List<TextChar> characters) {
        if (characters.isEmpty()) return List.of();

        List<Frag> frags = buildRuns(characters);
        List<MutLine> hLines = mergeHorizontalLines(frags);
        List<MutLine> vLines = mergeVerticalLines(frags, hLines);
        List<MutLine> dLines = mergeDiagonalLines(frags, hLines);

        List<Item> segmentItems = new ArrayList<>();
        List<Item> lineItems = new ArrayList<>();
        for (MutLine line : hLines) {
            boolean desc = line.descending();
            List<TextChar> sorted = sortHorizontal(line.chars, desc);
            lineItems.add(horizontalItem(sorted, desc));
            for (List<TextChar> seg : splitSegments(sorted, desc)) {
                if (hasNonWhitespace(seg)) segmentItems.add(horizontalItem(seg, desc));
            }
        }

        boolean columnMode = detectColumns(segmentItems);
        List<Item> items = new ArrayList<>();
        if (columnMode) {
            items.addAll(segmentItems);
        } else {
            items.addAll(lineItems);
        }
        for (MutLine line : vLines) {
            Item it = new Item();
            it.orient = Orient.V;
            it.chars = line.chars;
            finishItem(it);
            items.add(it);
        }
        for (MutLine line : dLines) {
            Item it = new Item();
            it.orient = Orient.D;
            it.chars = line.chars;
            finishItem(it);
            items.add(it);
        }
        items.removeIf(it -> !hasNonWhitespace(it.chars));
        items.sort((a, b) -> {
            int byTop = Float.compare(b.topY, a.topY);
            return byTop != 0 ? byTop : Float.compare(a.x, b.x);
        });

        List<Item> ordered = new ArrayList<>();
        if (columnMode) {
            List<Item> band = new ArrayList<>();
            for (Item it : items) {
                if (it.orient == Orient.H && !it.spanning) {
                    band.add(it);
                } else {
                    flushBand(band, ordered);
                    ordered.add(it);
                }
            }
            flushBand(band, ordered);
        } else {
            ordered.addAll(items);
        }

        List<TextLine> lines = new ArrayList<>(ordered.size());
        for (Item it : ordered) {
            List<TextWord> words = buildWords(it.chars, it.orient, it.desc);
            if (words.isEmpty()) continue;
            lines.add(buildLine(it.chars, words));
        }
        return lines;
    }

    private static void flushBand(List<Item> band, List<Item> out) {
        if (band.isEmpty()) return;
        List<Item> sorted = new ArrayList<>(band);
        sorted.sort((a, b) -> {
            int byCluster = Integer.compare(a.cluster, b.cluster);
            if (byCluster != 0) return byCluster;
            int byTop = Float.compare(b.topY, a.topY);
            return byTop != 0 ? byTop : Float.compare(a.x, b.x);
        });
        out.addAll(sorted);
        band.clear();
    }

    private static Item horizontalItem(List<TextChar> sortedChars, boolean desc) {
        Item it = new Item();
        it.orient = Orient.H;
        it.chars = sortedChars;
        it.desc = desc;
        finishItem(it);
        return it;
    }

    private static void finishItem(Item it) {
        float minX = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY;
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        List<Float> sizes = new ArrayList<>();
        for (TextChar c : it.chars) {
            if (c.isWhitespace() || c.isNewline()) continue;
            sizes.add(effSize(c));
            minX = Math.min(minX, c.x());
            maxX = Math.max(maxX, c.x() + c.width());
            minY = Math.min(minY, c.y());
            maxY = Math.max(maxY, c.y() + effHeight(c));
        }
        if (sizes.isEmpty()) {
            it.x = it.right = it.topY = it.bottomY = it.medSize = 0;
            return;
        }
        it.x = minX;
        it.right = maxX;
        it.bottomY = minY;
        it.topY = maxY;
        it.medSize = median(sizes);
    }

    private static boolean hasNonWhitespace(List<TextChar> chars) {
        for (TextChar c : chars) {
            if (!c.isWhitespace() && !c.isNewline()) return true;
        }
        return false;
    }

    // -- runs ------------------------------------------------------------

    private static List<Frag> buildRuns(List<TextChar> chars) {
        List<Frag> frags = new ArrayList<>();
        List<TextChar> run = new ArrayList<>();
        Orient runOrient = null;
        float runDirX = 0f;
        float runDirY = 0f;
        run.add(chars.getFirst());
        for (int i = 1; i < chars.size(); i++) {
            TextChar prev = chars.get(i - 1);
            TextChar curr = chars.get(i);
            StepKind kind = stepKind(prev, curr);
            if (kind == StepKind.NONE) {
                frags.add(new Frag(run, runOrient == null ? Orient.H : runOrient));
                run = new ArrayList<>();
                run.add(curr);
                runOrient = null;
                runDirX = 0f;
                runDirY = 0f;
                continue;
            }
            if (kind == StepKind.TINY && runOrient != null) {
                run.add(curr);
                continue;
            }
            Orient o = kind == StepKind.TINY
                    ? angleOrient(prev, curr)
                    : Orient.valueOf(kind.name());
            float dx = centreX(curr) - centreX(prev);
            float dy = centreY(curr) - centreY(prev);
            float len = (float) Math.hypot(dx, dy);
            if (runOrient == null) {
                if (o != Orient.H && !confirmedAhead(chars, i, o)) {
                    frags.add(new Frag(run, Orient.H));
                    run = new ArrayList<>();
                    run.add(curr);
                    continue;
                }
                runOrient = o;
                run.add(curr);
            } else if (o == runOrient) {
                run.add(curr);
            } else if (absorbableStep(prev, curr, dx, dy, len, runDirX, runDirY)) {
                // Off-baseline glyphs (underscore, hyphen, accents,
                // superscripts) step diagonally from their neighbours
                // although they belong to the established run: absorb
                // short forward steps with small cross-axis deviation.
                run.add(curr);
            } else {
                frags.add(new Frag(run, runOrient));
                run = new ArrayList<>();
                run.add(curr);
                runOrient = null;
                runDirX = 0f;
                runDirY = 0f;
                continue;
            }
            if (len > 1e-6f) {
                runDirX = dx / len;
                runDirY = dy / len;
            }
        }
        frags.add(new Frag(run, runOrient == null ? Orient.H : runOrient));
        return frags;
    }

    private static boolean absorbableStep(
            TextChar prev, TextChar curr, float dx, float dy, float len, float runDirX, float runDirY) {
        if (runDirX == 0 && runDirY == 0) return false;
        float size = Math.max(effSize(prev), effSize(curr));
        if (len > 2.0f * size) return false;
        float dot = dx * runDirX + dy * runDirY;
        if (dot <= 0) return false;
        float cross = Math.abs(dx * runDirY - dy * runDirX);
        return cross <= 0.8f * size;
    }

    private static boolean confirmedAhead(List<TextChar> chars, int i, Orient o) {
        if (i + 1 >= chars.size()) return false;
        StepKind next = stepKind(chars.get(i), chars.get(i + 1));
        return next == StepKind.TINY || next.name().equals(o.name());
    }

    private static StepKind stepKind(TextChar a, TextChar b) {
        float dx = centreX(b) - centreX(a);
        float dy = centreY(b) - centreY(a);
        float len = (float) Math.hypot(dx, dy);
        float size = Math.max(effSize(a), effSize(b));
        if (len <= 0.35f * Math.min(effSize(a), effSize(b))) return StepKind.TINY;
        if (len > 3.5f * size) return StepKind.NONE;
        float adx = Math.abs(dx);
        float ady = Math.abs(dy);
        if (ady <= 0.35f * len) {
            return ady <= 0.8f * size ? StepKind.H : StepKind.NONE;
        }
        if (adx <= 0.35f * len) {
            return adx <= 0.8f * size ? StepKind.V : StepKind.NONE;
        }
        return len <= 3.0f * size ? StepKind.D : StepKind.NONE;
    }

    private static Orient angleOrient(TextChar a, TextChar b) {
        float dx = Math.abs(centreX(b) - centreX(a));
        float dy = Math.abs(centreY(b) - centreY(a));
        float len = Math.max(dx, dy);
        if (len < 1e-6f) return Orient.H;
        if (dy <= 0.35f * (float) Math.hypot(dx, dy)) return Orient.H;
        if (dx <= 0.35f * (float) Math.hypot(dx, dy)) return Orient.V;
        return Orient.D;
    }

    // -- horizontal lines --------------------------------------------------

    private static List<MutLine> mergeHorizontalLines(List<Frag> frags) {
        List<Frag> hFrags = new ArrayList<>();
        for (Frag f : frags) {
            if (f.orient() == Orient.H) hFrags.add(f);
        }
        hFrags.sort((a, b) -> {
            int byY = Float.compare(medianY(b.chars()), medianY(a.chars()));
            return byY != 0 ? byY : Float.compare(minX(a.chars()), minX(b.chars()));
        });
        List<MutLine> lines = new ArrayList<>();
        for (Frag frag : hFrags) {
            MutLine best = null;
            float bestDist = Float.POSITIVE_INFINITY;
            float bestOverlap = -1f;
            for (MutLine line : lines) {
                float dist = baselineDistance(frag.chars(), line.chars);
                float overlap = yIntervalOverlap(frag.chars(), line.chars);
                if (!baselineAcceptable(frag.chars(), line.chars, dist, overlap)) continue;
                if (dist < bestDist || (dist == bestDist && overlap > bestOverlap)) {
                    best = line;
                    bestDist = dist;
                    bestOverlap = overlap;
                }
            }
            if (best == null) {
                best = new MutLine(Orient.H);
                lines.add(best);
            }
            best.addChars(frag.chars());
        }
        // Short non-horizontal fragments (superscripts, accents, spaces
        // whose step classified diagonal) attach to the baseline they
        // geometrically sit on.
        for (Frag frag : frags) {
            if (frag.orient() == Orient.H || !hasNonWhitespace(frag.chars())) continue;
            if (!isShort(frag.chars())) continue;
            MutLine best = findBaselineLine(frag.chars(), lines);
            if (best != null) best.addChars(frag.chars());
        }
        return lines;
    }

    private static boolean isShort(List<TextChar> chars) {
        // Glyph-box heights vary wildly within a fragment (an
        // underscore is ~1pt tall); scale by font size instead.
        return spanY(chars) <= 1.6f * medEffSize(chars) && spanX(chars) <= 3.5f * medEffSize(chars);
    }

    private static MutLine findBaselineLine(List<TextChar> fragChars, List<MutLine> lines) {
        MutLine best = null;
        float bestDist = Float.POSITIVE_INFINITY;
        for (MutLine line : lines) {
            float dist = baselineDistance(fragChars, line.chars);
            float overlap = yIntervalOverlap(fragChars, line.chars);
            if (!baselineAcceptable(fragChars, line.chars, dist, overlap)) continue;
            if (dist < bestDist) {
                best = line;
                bestDist = dist;
            }
        }
        return best;
    }

    private static boolean baselineAcceptable(List<TextChar> frag, List<TextChar> line, float dist, float overlap) {
        float tol = 0.5f * Math.min(medEffH(frag), medEffH(line));
        if (dist <= tol) return true;
        return overlap >= 0.4f * Math.min(spanY(frag), spanY(line));
    }

    private static float baselineDistance(List<TextChar> frag, List<TextChar> line) {
        float y = medianY(frag);
        float lo = Float.POSITIVE_INFINITY;
        float hi = Float.NEGATIVE_INFINITY;
        for (TextChar c : line) {
            lo = Math.min(lo, c.y());
            hi = Math.max(hi, c.y());
        }
        if (y < lo) return lo - y;
        if (y > hi) return y - hi;
        return 0f;
    }

    private static float yIntervalOverlap(List<TextChar> a, List<TextChar> b) {
        float lo = Math.max(minY(a), minY(b));
        float hi = Math.min(maxTopY(a), maxTopY(b));
        return Math.max(0f, hi - lo);
    }

    // -- vertical lines ------------------------------------------------------

    private static List<MutLine> mergeVerticalLines(List<Frag> frags, List<MutLine> hLines) {
        List<Frag> vFrags = new ArrayList<>();
        for (Frag f : frags) {
            if (f.orient() != Orient.V || !hasNonWhitespace(f.chars())) continue;
            // Skip fragments mergeHorizontalLines already attached to a
            // horizontal baseline (short superscripts and the like):
            // after attachment the fragment sits inside that line, so
            // its baseline distance to it is zero.
            if (isShort(f.chars()) && findBaselineLine(f.chars(), hLines) != null) continue;
            vFrags.add(f);
        }

        List<MutLine> lines = new ArrayList<>();
        List<List<Frag>> lineFrags = new ArrayList<>();
        for (Frag frag : vFrags) {
            int bestIdx = -1;
            float bestDist = Float.POSITIVE_INFINITY;
            for (int li = 0; li < lines.size(); li++) {
                List<TextChar> lineChars = lines.get(li).chars;
                float dist = xBaselineDistance(frag.chars(), lineChars);
                float tol = 0.5f * Math.min(medEffW(frag.chars()), medEffW(lineChars));
                float overlap = xIntervalOverlap(frag.chars(), lineChars);
                boolean xOk = dist <= tol
                        || overlap >= 0.4f * Math.min(spanX(frag.chars()), spanX(lineChars));
                if (!xOk) continue;
                float gap = yIntervalGap(frag.chars(), lineChars);
                float alongTol = 1.5f * Math.max(medEffSize(frag.chars()), medEffSize(lineChars));
                if (gap > alongTol) continue;
                if (dist < bestDist) {
                    bestDist = dist;
                    bestIdx = li;
                }
            }
            if (bestIdx < 0) {
                MutLine line = new MutLine(Orient.V);
                line.addChars(frag.chars());
                lines.add(line);
                List<Frag> lf = new ArrayList<>();
                lf.add(frag);
                lineFrags.add(lf);
            } else {
                lines.get(bestIdx).addChars(frag.chars());
                lineFrags.get(bestIdx).add(frag);
            }
        }
        // Order chars by writing direction: sign of dy summed over the
        // fragments' internal (native-order) steps.
        for (int li = 0; li < lines.size(); li++) {
            float sumDy = 0f;
            for (Frag f : lineFrags.get(li)) {
                List<TextChar> fc = f.chars();
                for (int i = 1; i < fc.size(); i++) {
                    sumDy += centreY(fc.get(i)) - centreY(fc.get(i - 1));
                }
            }
            List<TextChar> ordered = new ArrayList<>(lines.get(li).chars);
            if (sumDy >= 0) {
                ordered.sort((a, b) -> Float.compare(centreY(a), centreY(b)));
            } else {
                ordered.sort((a, b) -> Float.compare(centreY(b), centreY(a)));
            }
            lines.get(li).chars.clear();
            lines.get(li).chars.addAll(ordered);
        }
        return lines;
    }

    private static float xBaselineDistance(List<TextChar> frag, List<TextChar> line) {
        float x = medianX(frag);
        float lo = Float.POSITIVE_INFINITY;
        float hi = Float.NEGATIVE_INFINITY;
        for (TextChar c : line) {
            lo = Math.min(lo, c.x());
            hi = Math.max(hi, c.x());
        }
        if (x < lo) return lo - x;
        if (x > hi) return x - hi;
        return 0f;
    }

    private static float xIntervalOverlap(List<TextChar> a, List<TextChar> b) {
        float lo = Math.max(minX(a), minX(b));
        float hi = Math.min(maxRightX(a), maxRightX(b));
        return Math.max(0f, hi - lo);
    }

    private static float yIntervalGap(List<TextChar> a, List<TextChar> b) {
        if (maxTopY(a) < minY(b)) return minY(b) - maxTopY(a);
        if (maxTopY(b) < minY(a)) return minY(a) - maxTopY(b);
        return 0f;
    }

    // -- diagonal lines -------------------------------------------------------

    private static List<MutLine> mergeDiagonalLines(List<Frag> frags, List<MutLine> hLines) {
        List<MutLine> lines = new ArrayList<>();
        for (Frag f : frags) {
            if (f.orient() != Orient.D || !hasNonWhitespace(f.chars())) continue;
            if (isShort(f.chars()) && findBaselineLine(f.chars(), hLines) != null) continue;
            MutLine line = new MutLine(Orient.D);
            line.addChars(f.chars());
            float[] d = fragDirection(f.chars());
            line.dirX = d[0];
            line.dirY = d[1];
            lines.add(line);
        }
        boolean merged = true;
        while (merged) {
            merged = false;
            for (int i = 0; i < lines.size() && !merged; i++) {
                for (int j = i + 1; j < lines.size(); j++) {
                    if (collinearClose(lines.get(i), lines.get(j))) {
                        MutLine a = lines.get(i);
                        MutLine b = lines.get(j);
                        if (b.chars.size() > a.chars.size()) {
                            a.dirX = b.dirX;
                            a.dirY = b.dirY;
                        }
                        a.chars.addAll(b.chars);
                        lines.remove(j);
                        merged = true;
                        break;
                    }
                }
            }
        }
        for (MutLine line : lines) {
            float ux = line.dirX;
            float uy = line.dirY;
            line.chars.sort((a, b) -> Float.compare(
                    centreX(a) * ux + centreY(a) * uy,
                    centreX(b) * ux + centreY(b) * uy));
        }
        return lines;
    }

    private static float[] fragDirection(List<TextChar> chars) {
        List<TextChar> nonWs = new ArrayList<>();
        for (TextChar c : chars) {
            if (!c.isWhitespace() && !c.isNewline()) nonWs.add(c);
        }
        if (nonWs.size() < 2) return new float[] {1f, 0f};
        TextChar first = nonWs.getFirst();
        TextChar last = nonWs.getLast();
        float dx = centreX(last) - centreX(first);
        float dy = centreY(last) - centreY(first);
        float len = (float) Math.hypot(dx, dy);
        if (len < 1e-6f) return new float[] {1f, 0f};
        return new float[] {dx / len, dy / len};
    }

    private static boolean collinearClose(MutLine a, MutLine b) {
        MutLine base = a.chars.size() >= b.chars.size() ? a : b;
        MutLine other = base == a ? b : a;
        float ux = base.dirX;
        float uy = base.dirY;
        if (ux == 0 && uy == 0) return false;
        TextChar origin = base.chars.getFirst();
        float ox = centreX(origin);
        float oy = centreY(origin);
        float size = Math.max(medEffSize(base.chars), medEffSize(other.chars));
        float minPerp = Float.POSITIVE_INFINITY;
        float maxPerp = 0f;
        float loA = Float.POSITIVE_INFINITY;
        float hiA = Float.NEGATIVE_INFINITY;
        float loB = Float.POSITIVE_INFINITY;
        float hiB = Float.NEGATIVE_INFINITY;
        for (TextChar c : base.chars) {
            float p = projection(c, ox, oy, ux, uy);
            loA = Math.min(loA, p);
            hiA = Math.max(hiA, p);
        }
        for (TextChar c : other.chars) {
            float perp = Math.abs((centreX(c) - ox) * uy - (centreY(c) - oy) * ux);
            minPerp = Math.min(minPerp, perp);
            maxPerp = Math.max(maxPerp, perp);
            float p = projection(c, ox, oy, ux, uy);
            loB = Math.min(loB, p);
            hiB = Math.max(hiB, p);
        }
        if (minPerp > 0.6f * size || maxPerp > 1.2f * size) return false;
        float gap = 0f;
        if (hiA < loB) gap = loB - hiA;
        else if (hiB < loA) gap = loA - hiB;
        return gap <= 1.5f * size;
    }

    private static float projection(TextChar c, float ox, float oy, float ux, float uy) {
        return (centreX(c) - ox) * ux + (centreY(c) - oy) * uy;
    }

    // -- horizontal ordering / segments ----------------------------------------

    private static List<TextChar> sortHorizontal(List<TextChar> chars, boolean desc) {
        List<TextChar> sorted = new ArrayList<>(chars);
        if (desc) {
            sorted.sort((a, b) -> Float.compare(b.x(), a.x()));
        } else {
            sorted.sort((a, b) -> Float.compare(a.x(), b.x()));
        }
        return sorted;
    }

    private static List<List<TextChar>> splitSegments(List<TextChar> sorted, boolean desc) {
        List<List<TextChar>> segs = new ArrayList<>();
        List<TextChar> cur = new ArrayList<>();
        TextChar prevNonWs = null;
        for (TextChar c : sorted) {
            boolean ws = c.isWhitespace() || c.isNewline();
            if (!ws && prevNonWs != null) {
                float gap = desc
                        ? prevNonWs.x() - (c.x() + c.width())
                        : c.x() - (prevNonWs.x() + prevNonWs.width());
                if (gap > 1.5f * effSize(prevNonWs)) {
                    segs.add(cur);
                    cur = new ArrayList<>();
                    prevNonWs = null;
                }
            }
            cur.add(c);
            if (!ws) prevNonWs = c;
        }
        segs.add(cur);
        return segs;
    }

    private static boolean detectColumns(List<Item> segments) {
        if (segments.size() < 4) return false;
        float medSize = median(segments.stream().map(s -> s.medSize).toList());
        float tol = Math.max(4f, 1.25f * medSize);
        List<Item> byStart = new ArrayList<>(segments);
        byStart.sort((a, b) -> Float.compare(a.x, b.x));
        List<List<Item>> clusters = new ArrayList<>();
        List<Item> cur = new ArrayList<>();
        float clusterStart = byStart.getFirst().x;
        for (Item s : byStart) {
            if (!cur.isEmpty() && s.x - clusterStart > tol) {
                clusters.add(cur);
                cur = new ArrayList<>();
                clusterStart = s.x;
            }
            cur.add(s);
        }
        clusters.add(cur);
        if (clusters.size() != 2) return false;
        List<Item> c0 = clusters.get(0);
        List<Item> c1 = clusters.get(1);
        if (c0.size() < 2 || c1.size() < 2) return false;

        float start0 = median(c0.stream().map(s -> s.x).toList());
        float start1 = median(c1.stream().map(s -> s.x).toList());
        float pitch = start1 - start0;
        if (pitch <= 0) return false;
        float medW0 = median(c0.stream().map(s -> s.right - s.x).toList());
        float medW1 = median(c1.stream().map(s -> s.right - s.x).toList());
        // Short cells on both sides are a table, not prose columns:
        // tables keep row-major order.
        if (medW0 < 0.25f * pitch && medW1 < 0.25f * pitch) return false;

        float rightLim0 = median(c0.stream().map(s -> s.right).toList());
        if (start1 - rightLim0 < 1.0f * medSize) return false;
        float gutter = (rightLim0 + start1) * 0.5f;

        float lo0 = Float.POSITIVE_INFINITY;
        float hi0 = Float.NEGATIVE_INFINITY;
        float lo1 = Float.POSITIVE_INFINITY;
        float hi1 = Float.NEGATIVE_INFINITY;
        for (Item s : c0) {
            lo0 = Math.min(lo0, s.bottomY);
            hi0 = Math.max(hi0, s.topY);
        }
        for (Item s : c1) {
            lo1 = Math.min(lo1, s.bottomY);
            hi1 = Math.max(hi1, s.topY);
        }
        if (Math.min(hi0, hi1) - Math.max(lo0, lo1) <= 0) return false;

        for (Item s : c0) s.cluster = 0;
        for (Item s : c1) s.cluster = 1;
        for (Item s : segments) {
            s.spanning = s.x < gutter && s.right > gutter;
        }
        return true;
    }

    // -- words -------------------------------------------------------------------

    private static float gapAlong(TextChar prev, TextChar curr, Orient orient, boolean desc) {
        return switch (orient) {
            case H -> desc
                    ? prev.x() - (curr.x() + curr.width())
                    : curr.x() - (prev.x() + prev.width());
            case V -> centreY(curr) >= centreY(prev)
                    ? curr.y() - (prev.y() + prev.height())
                    : prev.y() - (curr.y() + curr.height());
            case D -> (float) Math.hypot(centreX(curr) - centreX(prev), centreY(curr) - centreY(prev));
        };
    }

    private static List<TextWord> buildWords(List<TextChar> lineChars, Orient orient, boolean desc) {
        List<TextWord> words = new ArrayList<>();
        List<TextChar> currentWord = new ArrayList<>();
        // Adaptive word-gap threshold: tracked-out text has uniformly
        // large intra-word gaps, so scale by the line's median gap.
        List<Float> positiveGaps = new ArrayList<>();
        List<Float> steps = new ArrayList<>();
        TextChar prevForStats = null;
        for (TextChar c : lineChars) {
            if (c.isWhitespace() || c.isNewline()) {
                prevForStats = null;
                continue;
            }
            if (prevForStats != null) {
                float g = gapAlong(prevForStats, c, orient, desc);
                if (orient != Orient.D && g > 0) positiveGaps.add(g);
                steps.add((float) Math.hypot(centreX(c) - centreX(prevForStats), centreY(c) - centreY(prevForStats)));
            }
            prevForStats = c;
        }
        float medianGap = positiveGaps.size() >= 4 ? median(positiveGaps) : 0f;
        float medianStep = steps.size() >= 3 ? median(steps) : 0f;
        float[] dir = orient == Orient.D ? fragDirection(lineChars) : null;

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
            if (prev != null && !currentWord.isEmpty()) {
                float threshold = Math.max(0.25f * effSize(prev),
                        Math.min(2.5f * medianGap, 1.0f * effSize(prev)));
                boolean split;
                if (orient == Orient.D) {
                    float extent = effWidth(prev) * Math.abs(dir[0]) + effHeight(prev) * Math.abs(dir[1]);
                    float step = (float) Math.hypot(centreX(c) - centreX(prev), centreY(c) - centreY(prev));
                    float alongGap = step - extent;
                    split = alongGap > threshold
                            || (medianStep > 0 && step > 1.8f * medianStep && step > 0.9f * effSize(prev));
                } else {
                    split = gapAlong(prev, c, orient, desc) > threshold;
                }
                if (split) {
                    words.add(buildWord(currentWord));
                    currentWord = new ArrayList<>();
                }
            }
            currentWord.add(c);
            prev = c;
        }
        if (!currentWord.isEmpty()) {
            words.add(buildWord(currentWord));
        }
        return words;
    }

    private static TextLine buildLine(List<TextChar> lineChars, List<TextWord> words) {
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

    // -- metrics -------------------------------------------------------------------

    private static float effSize(TextChar c) {
        if (c.fontSize() > 0) return c.fontSize();
        if (c.height() > 0) return c.height();
        if (c.width() > 0) return c.width();
        return 10f;
    }

    private static float effHeight(TextChar c) {
        return c.height() > 0 ? c.height() : effSize(c);
    }

    private static float effWidth(TextChar c) {
        return c.width() > 0 ? c.width() : effSize(c);
    }

    private static float centreX(TextChar c) {
        return c.x() + c.width() * 0.5f;
    }

    private static float centreY(TextChar c) {
        return c.y() + c.height() * 0.5f;
    }

    private static float median(List<Float> values) {
        if (values.isEmpty()) return 0f;
        List<Float> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int mid = sorted.size() / 2;
        return sorted.size() % 2 == 1 ? sorted.get(mid) : (sorted.get(mid - 1) + sorted.get(mid)) * 0.5f;
    }

    private static float medianY(List<TextChar> chars) {
        List<Float> v = new ArrayList<>(chars.size());
        for (TextChar c : chars) v.add(c.y());
        return median(v);
    }

    private static float medianX(List<TextChar> chars) {
        List<Float> v = new ArrayList<>(chars.size());
        for (TextChar c : chars) v.add(c.x());
        return median(v);
    }

    private static float medEffH(List<TextChar> chars) {
        List<Float> v = new ArrayList<>(chars.size());
        for (TextChar c : chars) v.add(effHeight(c));
        return median(v);
    }

    private static float medEffW(List<TextChar> chars) {
        List<Float> v = new ArrayList<>(chars.size());
        for (TextChar c : chars) v.add(effWidth(c));
        return median(v);
    }

    private static float medEffSize(List<TextChar> chars) {
        List<Float> v = new ArrayList<>(chars.size());
        for (TextChar c : chars) v.add(effSize(c));
        return median(v);
    }

    private static float minX(List<TextChar> chars) {
        float m = Float.POSITIVE_INFINITY;
        for (TextChar c : chars) m = Math.min(m, c.x());
        return m;
    }

    private static float maxRightX(List<TextChar> chars) {
        float m = Float.NEGATIVE_INFINITY;
        for (TextChar c : chars) m = Math.max(m, c.x() + c.width());
        return m;
    }

    private static float minY(List<TextChar> chars) {
        float m = Float.POSITIVE_INFINITY;
        for (TextChar c : chars) m = Math.min(m, c.y());
        return m;
    }

    private static float maxTopY(List<TextChar> chars) {
        float m = Float.NEGATIVE_INFINITY;
        for (TextChar c : chars) m = Math.max(m, c.y() + effHeight(c));
        return m;
    }

    private static float spanX(List<TextChar> chars) {
        if (chars.isEmpty()) return 0f;
        return maxRightX(chars) - minX(chars);
    }

    private static float spanY(List<TextChar> chars) {
        if (chars.isEmpty()) return 0f;
        return maxTopY(chars) - minY(chars);
    }
}
