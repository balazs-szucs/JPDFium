package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.exception.JPDFiumException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rewrites the named-destination tree of a serialized PDF by appending an
 * incremental revision, in the same style as {@link PdfBookmarkEditor}:
 * revised catalog (and revised {@code /Names} object when the catalog holds
 * one by reference), a new name-tree leaf, a classic xref section and a
 * trailer that preserves {@code /Info}, {@code /ID} and {@code /Encrypt}
 * from the previous trailer.
 *
 * <p>Input must be a classic-xref serialization (the output of a PDFium full
 * save, optionally already extended by {@link PdfBookmarkEditor}), because
 * the previous trailer chain is walked to locate the catalog and
 * {@code /Names} objects. Destination arrays use the page <em>number</em>
 * form ({@code [2 /Fit]}), which every reader resolves against the page
 * tree order, so no page-object lookup is needed.
 *
 * <p>Only the view parameters retained by {@link NamedDestination} survive:
 * {@code /FitR} rectangles are flattened to {@code /Fit} because the record
 * carries no right/bottom values, and {@code null} XYZ components (read back
 * as {@code 0}) are written as {@code 0}.
 */
public final class PdfNamedDestinationEditor {

    private static final Pattern REF_PATTERN = Pattern.compile("(\\d+)\\s+(\\d+)\\s+R");

    private PdfNamedDestinationEditor() {}

    /**
     * Return {@code pdfBytes} with its named destinations replaced by
     * {@code dests} (page indices are positions in the serialized document).
     * A direct catalog {@code /Dests} dictionary, when present, is removed:
     * the replacement tree supersedes it, and keeping both would resurrect
     * stale entries. Entries with a negative page index are skipped.
     */
    public static byte[] rewrite(byte[] pdfBytes, List<NamedDestination> dests) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            throw new IllegalArgumentException("pdfBytes must not be null or empty");
        }
        List<NamedDestination> usable = new ArrayList<>();
        if (dests != null) {
            for (NamedDestination dest : dests) {
                if (dest != null && dest.pageIndex() >= 0) usable.add(dest);
            }
        }
        if (usable.isEmpty()) return pdfBytes;

        Trailer trailer = readTrailer(pdfBytes);
        long rootOffset = findObjectOffset(pdfBytes, trailer.xrefStart(), trailer.rootObjNum());
        if (rootOffset < 0) {
            throw new JPDFiumException("Catalog object " + trailer.rootObjNum()
                    + " not found in a classic xref table");
        }
        String catalog = extractObjectDict(pdfBytes, rootOffset);
        if (catalog == null) {
            throw new JPDFiumException("Catalog object " + trailer.rootObjNum()
                    + " is not a readable dictionary");
        }

        int leafObjNum = trailer.size();
        String leafDict = buildLeafDict(usable);

        StringBuilder appendix = new StringBuilder(512 + catalog.length() + leafDict.length());
        List<long[]> xrefEntries = new ArrayList<>();
        long appendOffset = pdfBytes.length;

        String revisedCatalog = catalog;
        Span directDests = findTopLevelKey(revisedCatalog, "/Dests");
        if (directDests != null) {
            revisedCatalog = revisedCatalog.substring(0, directDests.keyStart())
                    + revisedCatalog.substring(directDests.valueEnd());
        }

        Integer revisedNamesObjNum = null;
        String revisedNamesDict = null;
        Span namesSpan = findTopLevelKey(revisedCatalog, "/Names");
        if (namesSpan == null) {
            revisedCatalog = insertEntry(revisedCatalog, "/Names << /Dests " + leafObjNum + " 0 R >>");
        } else {
            String namesValue = revisedCatalog.substring(namesSpan.valueStart(), namesSpan.valueEnd()).trim();
            Matcher ref = REF_PATTERN.matcher(namesValue);
            if (ref.matches()) {
                int namesObjNum = Integer.parseInt(ref.group(1));
                long namesOffset = findObjectOffset(pdfBytes, trailer.xrefStart(), namesObjNum);
                if (namesOffset < 0) {
                    throw new JPDFiumException("/Names object " + namesObjNum
                            + " not found in a classic xref table");
                }
                String namesDict = extractObjectDict(pdfBytes, namesOffset);
                if (namesDict == null) {
                    throw new JPDFiumException("/Names object " + namesObjNum
                            + " is not a readable dictionary");
                }
                revisedNamesDict = setDestsEntry(namesDict, leafObjNum);
                revisedNamesObjNum = namesObjNum;
            } else if (namesValue.startsWith("<<")) {
                String edited = setDestsEntry(namesValue, leafObjNum);
                revisedCatalog = revisedCatalog.substring(0, namesSpan.valueStart())
                        + edited + revisedCatalog.substring(namesSpan.valueEnd());
            } else {
                throw new JPDFiumException("Unsupported /Names value in catalog: " + namesValue);
            }
        }

        appendObject(appendix, xrefEntries, trailer.rootObjNum(), revisedCatalog, appendOffset);
        if (revisedNamesObjNum != null) {
            appendObject(appendix, xrefEntries, revisedNamesObjNum, revisedNamesDict, appendOffset);
        }
        appendObject(appendix, xrefEntries, leafObjNum, leafDict, appendOffset);
        writeXrefAndTrailer(appendix, xrefEntries, trailer, leafObjNum, appendOffset);

        byte[] appendixBytes = appendix.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = new byte[pdfBytes.length + appendixBytes.length];
        System.arraycopy(pdfBytes, 0, out, 0, pdfBytes.length);
        System.arraycopy(appendixBytes, 0, out, pdfBytes.length, appendixBytes.length);
        return out;
    }

    // -- leaf construction ---------------------------------------------------

    private static String buildLeafDict(List<NamedDestination> dests) {
        List<byte[]> keys = new ArrayList<>(dests.size());
        for (NamedDestination dest : dests) keys.add(keyBytes(dest.name()));
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < dests.size(); i++) order.add(i);
        order.sort(Comparator.comparing((Integer i) -> keys.get(i), PdfNamedDestinationEditor::compareBytes));

        StringBuilder sb = new StringBuilder("<< /Names [");
        for (int i : order) {
            sb.append(hexString(keys.get(i))).append(' ').append(destArray(dests.get(i))).append(' ');
        }
        return sb.append("] >>").toString();
    }

    private static int compareBytes(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        for (int i = 0; i < n; i++) {
            int cmp = Byte.compareUnsigned(a[i], b[i]);
            if (cmp != 0) return cmp;
        }
        return Integer.compare(a.length, b.length);
    }

    /**
     * Bytes of a name-tree key as stored in the file: single-byte
     * PDFDocEncoding for ASCII/Latin-1 names, UTF-16BE with BOM otherwise.
     */
    private static byte[] keyBytes(String name) {
        boolean singleByte = true;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c > 0xFF || (c >= 0x80 && c < 0xA1)) {
                singleByte = false;
                break;
            }
        }
        if (singleByte) return name.getBytes(StandardCharsets.ISO_8859_1);
        byte[] be = name.getBytes(StandardCharsets.UTF_16BE);
        byte[] out = new byte[be.length + 2];
        out[0] = (byte) 0xFE;
        out[1] = (byte) 0xFF;
        System.arraycopy(be, 0, out, 2, be.length);
        return out;
    }

    private static String hexString(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2 + 2).append('<');
        for (byte b : bytes) sb.append(String.format("%02X", b & 0xFF));
        return sb.append('>').toString();
    }

    private static String destArray(NamedDestination dest) {
        int page = dest.pageIndex();
        return switch (dest.viewType()) {
            case XYZ -> "[" + page + " /XYZ " + num(dest.x()) + " " + num(dest.y()) + " " + num(dest.zoom()) + "]";
            case FIT_H -> "[" + page + " /FitH " + num(dest.y()) + "]";
            case FIT_V -> "[" + page + " /FitV " + num(dest.x()) + "]";
            case FIT_BH -> "[" + page + " /FitBH " + num(dest.y()) + "]";
            case FIT_BV -> "[" + page + " /FitBV " + num(dest.x()) + "]";
            case FIT_B -> "[" + page + " /FitB]";
            // FIT_R rectangles and UNKNOWN views: the retained record has no
            // right/bottom values, so keep the page with a plain fit view.
            default -> "[" + page + " /Fit]";
        };
    }

    private static String num(float value) {
        if (!Float.isFinite(value)) return "0";
        return new BigDecimal(Float.toString(value)).stripTrailingZeros().toPlainString();
    }

    // -- dictionary text editing ---------------------------------------------

    private record Span(int keyStart, int valueStart, int valueEnd) {}

    private static String setDestsEntry(String namesDict, int leafObjNum) {
        Span dests = findTopLevelKey(namesDict, "/Dests");
        String entry = "/Dests " + leafObjNum + " 0 R";
        if (dests != null) {
            return namesDict.substring(0, dests.keyStart()) + entry
                    + namesDict.substring(dests.valueEnd());
        }
        return insertEntry(namesDict, entry);
    }

    /** Insert {@code entry} just before the closing {@code >>} of a dict text. */
    private static String insertEntry(String dict, String entry) {
        int closing = dict.lastIndexOf(">>");
        if (closing < 0) return dict;
        return dict.substring(0, closing) + " " + entry + " " + dict.substring(closing);
    }

    /**
     * Find a top-level {@code /Key value} pair in a dictionary text (the text
     * starts at {@code <<}). Keys nested inside inner dictionaries are not
     * matched. Returns null when absent or malformed.
     */
    private static Span findTopLevelKey(String dict, String key) {
        int depth = 0;
        int i = 0;
        while (i < dict.length()) {
            char c = dict.charAt(i);
            if (c == '(') {
                i = skipLiteralString(dict, i);
            } else if (c == '<' && i + 1 < dict.length() && dict.charAt(i + 1) == '<') {
                depth++;
                i += 2;
            } else if (c == '>' && i + 1 < dict.length() && dict.charAt(i + 1) == '>') {
                depth--;
                i += 2;
                if (depth == 0) return null;
            } else if (c == '<') {
                i = skipHexString(dict, i);
            } else if (c == '[') {
                i = skipArray(dict, i);
            } else if (depth == 1 && c == '/' && dict.startsWith(key, i) && isKeyBoundary(dict, i + key.length())) {
                int valueStart = skipWhitespace(dict, i + key.length());
                int valueEnd = valueEnd(dict, valueStart);
                return valueEnd < 0 ? null : new Span(i, valueStart, valueEnd);
            } else {
                i++;
            }
        }
        return null;
    }

    private static boolean isKeyBoundary(String s, int pos) {
        if (pos >= s.length()) return true;
        char c = s.charAt(pos);
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '<' || c == '/'
                || c == '[' || c == '(' || c == '>' || c == ']';
    }

    /** Index just past the value starting at {@code start}, or -1 if unreadable. */
    private static int valueEnd(String s, int start) {
        if (start >= s.length()) return -1;
        char c = s.charAt(start);
        if (c == '<' && start + 1 < s.length() && s.charAt(start + 1) == '<') {
            return dictEnd(s, start);
        }
        if (c == '<') return skipHexString(s, start);
        if (c == '(') return skipLiteralString(s, start);
        if (c == '[') return skipArray(s, start);
        Matcher ref = REF_PATTERN.matcher(s).region(start, s.length());
        if (ref.lookingAt()) return ref.end();
        int i = start;
        while (i < s.length() && !isDelimiter(s.charAt(i))) i++;
        return i > start ? i : -1;
    }

    private static boolean isDelimiter(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '<' || c == '>'
                || c == '[' || c == ']' || c == '(' || c == ')' || c == '/' || c == '%';
    }

    private static int skipWhitespace(String s, int i) {
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == '\t'
                || s.charAt(i) == '\r' || s.charAt(i) == '\n')) {
            i++;
        }
        return i;
    }

    /** Index just past the matching {@code >>} for a dict starting at {@code start} ({@code <<}). */
    private static int dictEnd(String s, int start) {
        int depth = 0;
        int i = start;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '(') {
                i = skipLiteralString(s, i);
            } else if (c == '<' && i + 1 < s.length() && s.charAt(i + 1) == '<') {
                depth++;
                i += 2;
            } else if (c == '>' && i + 1 < s.length() && s.charAt(i + 1) == '>') {
                depth--;
                i += 2;
                if (depth == 0) return i;
            } else if (c == '<') {
                i = skipHexString(s, i);
            } else {
                i++;
            }
        }
        return -1;
    }

    private static int skipArray(String s, int start) {
        int depth = 0;
        int i = start;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '(') {
                i = skipLiteralString(s, i);
            } else if (c == '[') {
                depth++;
                i++;
            } else if (c == ']') {
                depth--;
                i++;
                if (depth == 0) return i;
            } else if (c == '<' && i + 1 < s.length() && s.charAt(i + 1) == '<') {
                int end = dictEnd(s, i);
                if (end < 0) return s.length();
                i = end;
            } else if (c == '<') {
                i = skipHexString(s, i);
            } else {
                i++;
            }
        }
        return s.length();
    }

    private static int skipLiteralString(String s, int start) {
        int depth = 0;
        int i = start;
        while (i < s.length()) {
            char c = s.charAt(i++);
            if (c == '\\') {
                i++;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return s.length();
    }

    private static int skipHexString(String s, int start) {
        int i = start + 1;
        while (i < s.length() && s.charAt(i) != '>') i++;
        return Math.min(i + 1, s.length());
    }

    // -- classic xref / trailer reading ---------------------------------------

    private record Trailer(long xrefStart, int size, int rootObjNum, String dict) {}

    private static Trailer readTrailer(byte[] pdf) {
        int tailLen = (int) Math.min(pdf.length, 8192L);
        String tail = new String(pdf, pdf.length - tailLen, tailLen, StandardCharsets.ISO_8859_1);
        long xrefStart = parseStartxref(tail);
        int trailerAt = tail.lastIndexOf("trailer");
        String dict = null;
        if (trailerAt >= 0) {
            int dictStart = tail.indexOf("<<", trailerAt);
            if (dictStart >= 0) {
                int end = dictEnd(tail, dictStart);
                if (end > 0) dict = tail.substring(dictStart, end);
            }
        }
        if (dict == null) {
            throw new JPDFiumException("No readable trailer in a classic xref table");
        }
        int size = parseIntAfter(dict, "/Size", 0);
        int root = parseRefObjNumAfter(dict, "/Root", 1);
        return new Trailer(xrefStart, size, root, dict);
    }

    private static long parseStartxref(String tail) {
        int idx = tail.lastIndexOf("startxref");
        if (idx < 0) return 0;
        int i = skipWhitespace(tail, idx + "startxref".length());
        long value = 0;
        boolean any = false;
        while (i < tail.length() && Character.isDigit(tail.charAt(i))) {
            value = value * 10 + (tail.charAt(i) - '0');
            i++;
            any = true;
        }
        return any ? value : 0;
    }

    private static int parseIntAfter(String dict, String key, int fallback) {
        Span span = findTopLevelKey(dict, key);
        if (span == null) return fallback;
        try {
            return Integer.parseInt(dict.substring(span.valueStart(), span.valueEnd()).trim());
        } catch (NumberFormatException _) {
            return fallback;
        }
    }

    private static int parseRefObjNumAfter(String dict, String key, int fallback) {
        Span span = findTopLevelKey(dict, key);
        if (span == null) return fallback;
        Matcher ref = REF_PATTERN.matcher(dict.substring(span.valueStart(), span.valueEnd()).trim());
        return ref.matches() ? Integer.parseInt(ref.group(1)) : fallback;
    }

    /**
     * Offset of an indirect object, walking the xref chain from the latest
     * section through {@code /Prev} trailers (latest revision wins).
     */
    private static long findObjectOffset(byte[] pdf, long xrefStart, int objNum) {
        long xref = xrefStart;
        for (int section = 0; section < 100 && xref > 0 && xref < pdf.length; section++) {
            int pos = (int) xref;
            pos = skipWhitespace(pdf, pos);
            if (!startsWith(pdf, pos, "xref")) return -1;
            pos += 4;
            long prev = -1;
            boolean done = false;
            while (!done && pos < pdf.length) {
                pos = skipWhitespace(pdf, pos);
                if (startsWith(pdf, pos, "trailer")) {
                    String slice = sliceString(pdf, pos, 8192);
                    int dictStart = slice.indexOf("<<");
                    if (dictStart >= 0) {
                        int end = dictEnd(slice, dictStart);
                        if (end > 0) {
                            String prevText = "0";
                            Span span = findTopLevelKey(slice.substring(dictStart, end), "/Prev");
                            if (span != null) {
                                String dict = slice.substring(dictStart, end);
                                prevText = dict.substring(span.valueStart(), span.valueEnd()).trim();
                            }
                            try {
                                prev = Long.parseLong(prevText);
                            } catch (NumberFormatException _) {
                                prev = -1;
                            }
                        }
                    }
                    done = true;
                } else {
                    int lineEnd = nextLineEnd(pdf, pos);
                    String[] header = line(pdf, pos, lineEnd).split("\\s+");
                    if (header.length < 2) return -1;
                    int startObj;
                    int count;
                    try {
                        startObj = Integer.parseInt(header[0]);
                        count = Integer.parseInt(header[1]);
                    } catch (NumberFormatException _) {
                        return -1;
                    }
                    pos = lineEnd + 1;
                    for (int i = 0; i < count; i++) {
                        int entryEnd = nextLineEnd(pdf, pos);
                        if (startObj + i == objNum) {
                            String[] parts = line(pdf, pos, entryEnd).split("\\s+");
                            if (parts.length < 3 || !parts[2].startsWith("n")) return -1;
                            try {
                                return Long.parseLong(parts[0]);
                            } catch (NumberFormatException _) {
                                return -1;
                            }
                        }
                        pos = entryEnd + 1;
                    }
                }
            }
            xref = prev;
        }
        return -1;
    }

    private static String extractObjectDict(byte[] pdf, long offset) {
        if (offset < 0 || offset >= pdf.length) return null;
        String window = sliceString(pdf, (int) offset, 1 << 20);
        int start = window.indexOf("<<");
        if (start < 0) return null;
        int end = dictEnd(window, start);
        return end > 0 ? window.substring(start, end) : null;
    }

    private static String sliceString(byte[] pdf, int from, int maxLen) {
        int len = Math.min(pdf.length - from, maxLen);
        return new String(pdf, from, len, StandardCharsets.ISO_8859_1);
    }

    private static boolean startsWith(byte[] pdf, int pos, String prefix) {
        if (pos + prefix.length() > pdf.length) return false;
        for (int i = 0; i < prefix.length(); i++) {
            if (pdf[pos + i] != (byte) prefix.charAt(i)) return false;
        }
        return true;
    }

    private static int skipWhitespace(byte[] pdf, int pos) {
        while (pos < pdf.length) {
            byte b = pdf[pos];
            if (b == ' ' || b == '\t' || b == '\r' || b == '\n') pos++;
            else break;
        }
        return pos;
    }

    private static int nextLineEnd(byte[] pdf, int pos) {
        int i = pos;
        while (i < pdf.length && pdf[i] != '\n') i++;
        return i;
    }

    private static String line(byte[] pdf, int from, int to) {
        return new String(pdf, from, Math.max(0, to - from), StandardCharsets.ISO_8859_1).trim();
    }

    // -- appendix writing ------------------------------------------------------

    private static void appendObject(StringBuilder appendix, List<long[]> xrefEntries,
                                     int objNum, String dictText, long appendOffset) {
        xrefEntries.add(new long[] {objNum, appendOffset + appendix.length()});
        appendix.append(objNum).append(" 0 obj\n").append(dictText).append("\nendobj\n");
    }

    private static void writeXrefAndTrailer(StringBuilder appendix, List<long[]> xrefEntries,
                                            Trailer trailer, int leafObjNum, long appendOffset) {
        long xrefOffset = appendOffset + appendix.length();
        int maxObjNum = leafObjNum;
        for (long[] entry : xrefEntries) {
            maxObjNum = Math.max(maxObjNum, (int) entry[0]);
        }
        int newSize = maxObjNum + 1;
        xrefEntries.sort(Comparator.comparingLong(a -> a[0]));

        appendix.append("xref\n");
        int i = 0;
        while (i < xrefEntries.size()) {
            long startObj = xrefEntries.get(i)[0];
            int count = 1;
            while (i + count < xrefEntries.size()
                    && xrefEntries.get(i + count)[0] == startObj + count) {
                count++;
            }
            appendix.append(startObj).append(' ').append(count).append('\n');
            for (int j = 0; j < count; j++) {
                appendix.append(String.format("%010d 00000 n \n", xrefEntries.get(i + j)[1]));
            }
            i += count;
        }

        appendix.append("trailer\n<< /Size ").append(newSize)
                .append(" /Prev ").append(trailer.xrefStart())
                .append(" /Root ").append(trailer.rootObjNum()).append(" 0 R");
        for (String key : List.of("/Info", "/ID", "/Encrypt")) {
            Span span = findTopLevelKey(trailer.dict(), key);
            if (span != null) {
                appendix.append(' ').append(key).append(' ')
                        .append(trailer.dict(), span.valueStart(), span.valueEnd());
            }
        }
        appendix.append(" >>\nstartxref\n").append(xrefOffset).append("\n%%EOF\n");
    }
}
