package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.OutputTransaction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Writes the {@code /PageLabels} number tree of a PDF with an incremental update.
 *
 * <p>Each {@link Range} starts a new label sequence at a zero-based page index.
 * The tree is written as an incremental revision so existing pages and objects
 * stay untouched; classic cross-reference tables are supported and encrypted
 * documents are refused. Use {@link PdfPageLabels} to read the resulting labels.
 *
 * <pre>{@code
 * byte[] labelled = PdfPageLabelEditor.setLabels(pdfBytes, List.of(
 *     new PdfPageLabelEditor.Range(0, PdfPageLabelEditor.Style.LOWER_ROMAN),
 *     new PdfPageLabelEditor.Range(2, PdfPageLabelEditor.Style.DECIMAL, "", 1)));
 * }</pre>
 */
public final class PdfPageLabelEditor {

    private static final Pattern EXISTING_PAGE_LABELS =
            Pattern.compile("/PageLabels\\s+\\d+\\s+\\d+\\s+R");
    private static final int MAX_DICTIONARY_BYTES = 1 << 20;

    private PdfPageLabelEditor() {}

    /** Page numbering style, matching the PDF {@code /PageLabels} style names. */
    public enum Style {
        DECIMAL("D"),
        ROMAN_UPPER("R"),
        ROMAN_LOWER("r"),
        ALPHA_UPPER("A"),
        ALPHA_LOWER("a"),
        NONE(null);

        private final String pdfName;

        Style(String pdfName) {
            this.pdfName = pdfName;
        }
    }

    /**
     * Label sequence start.
     *
     * @param startPage   zero-based page index where this sequence starts
     * @param style       numbering style
     * @param prefix      label prefix, empty for none
     * @param startNumber first number in the sequence, at least 1
     */
    public record Range(int startPage, Style style, String prefix, int startNumber) {
        public Range {
            if (startPage < 0) {
                throw new IllegalArgumentException("startPage must be >= 0");
            }
            Objects.requireNonNull(style, "style");
            Objects.requireNonNull(prefix, "prefix");
            if (startNumber < 1) {
                throw new IllegalArgumentException("startNumber must be >= 1");
            }
            if (style == Style.NONE && prefix.isEmpty()) {
                throw new IllegalArgumentException("a label range needs a style or a prefix");
            }
        }

        /** Range with an empty prefix and first number 1. */
        public Range(int startPage, Style style) {
            this(startPage, style, "", 1);
        }
    }

    /**
     * Apply page labels to raw PDF bytes and return the updated bytes.
     *
     * @param pdfBytes input PDF
     * @param ranges   label ranges, at most one per start page
     * @return PDF bytes with an incremental {@code /PageLabels} revision appended
     */
    public static byte[] setLabels(byte[] pdfBytes, List<Range> ranges) {
        Objects.requireNonNull(pdfBytes, "pdfBytes");
        List<Range> sorted = validated(ranges);
        if (pdfBytes.length == 0) {
            throw new JPDFiumException("Cannot label an empty PDF");
        }
        CatalogInfo info = readCatalogInfo(pdfBytes);
        return appendLabels(pdfBytes, sorted, info);
    }

    /**
     * Apply page labels to an open document's saved bytes. The open document is not modified.
     *
     * @param document open document
     * @param ranges   label ranges
     * @return updated PDF bytes
     */
    public static byte[] setLabels(PdfDocument document, List<Range> ranges) {
        Objects.requireNonNull(document, "document");
        List<Range> sorted = validated(ranges);
        int pageCount = document.pageCount();
        Range last = sorted.getLast();
        if (last.startPage() >= pageCount) {
            throw new IllegalArgumentException("startPage " + last.startPage()
                    + " is outside the document's " + pageCount + " pages");
        }
        return setLabels(document.saveBytes(), sorted);
    }

    /**
     * Apply page labels and write the result to a file atomically.
     *
     * @param input  source PDF
     * @param output destination PDF
     * @param ranges label ranges
     * @throws IOException if reading or writing fails
     */
    public static void setLabels(Path input, Path output, List<Range> ranges) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(output, "output");
        byte[] result = setLabels(Files.readAllBytes(input), ranges);
        try (OutputTransaction tx = OutputTransaction.begin(output)) {
            Files.write(tx.staging(), result);
            tx.publish(null);
        }
    }

    private static List<Range> validated(List<Range> ranges) {
        if (ranges == null || ranges.isEmpty()) {
            throw new IllegalArgumentException("ranges must not be empty");
        }
        List<Range> sorted = new ArrayList<>(ranges);
        sorted.sort(Comparator.comparingInt(Range::startPage));
        Set<Integer> seen = new HashSet<>();
        for (Range range : sorted) {
            if (!seen.add(range.startPage())) {
                throw new IllegalArgumentException("Duplicate page label range at page " + range.startPage());
            }
        }
        return sorted;
    }

    private static byte[] appendLabels(byte[] pdf, List<Range> ranges, CatalogInfo info) {
        int newObjNum = Math.max(info.trailerSize(), info.rootObjNum() + 1);
        int newSize = Math.max(info.trailerSize(), newObjNum + 1);
        StringBuilder labelsDict = new StringBuilder(ranges.size() * 32 + 16);
        labelsDict.append("<< /Nums [");
        for (Range range : ranges) {
            labelsDict.append(range.startPage()).append(" <<");
            if (range.style() != Style.NONE) {
                labelsDict.append(" /S /").append(range.style().pdfName);
            }
            if (!range.prefix().isEmpty()) {
                labelsDict.append(" /P ").append(pdfString(range.prefix()));
            }
            if (range.startNumber() != 1) {
                labelsDict.append(" /St ").append(range.startNumber());
            }
            labelsDict.append(" >> ");
        }
        labelsDict.append("] >>");

        String catalog = injectPageLabels(info.rootDict(), newObjNum);
        byte[] prefix = pdf;
        boolean addNewline = prefix.length > 0 && prefix[prefix.length - 1] != '\n';
        long base = prefix.length + (addNewline ? 1L : 0L);
        StringBuilder appendix = new StringBuilder(512);
        long rootOffset = base;
        appendix.append(info.rootObjNum()).append(' ').append(info.rootGen()).append(" obj\n")
                .append(catalog).append("\nendobj\n");
        long labelsOffset = base + appendix.length();
        appendix.append(newObjNum).append(" 0 obj\n")
                .append(labelsDict).append("\nendobj\n");
        long xrefOffset = base + appendix.length();
        appendix.append("xref\n");
        List<long[]> entries = new ArrayList<>(List.of(
                new long[] {info.rootObjNum(), rootOffset, info.rootGen()},
                new long[] {newObjNum, labelsOffset, 0L}));
        entries.sort(Comparator.comparingLong(e -> e[0]));
        for (int i = 0; i < entries.size(); ) {
            long startObj = entries.get(i)[0];
            int count = 1;
            while (i + count < entries.size() && entries.get(i + count)[0] == startObj + count) {
                count++;
            }
            appendix.append(startObj).append(' ').append(count).append('\n');
            for (int j = 0; j < count; j++) {
                long[] entry = entries.get(i + j);
                appendix.append(String.format("%010d %05d n \n", entry[1], entry[2]));
            }
            i += count;
        }
        appendix.append("trailer\n<< /Size ").append(newSize)
                .append(" /Prev ").append(info.previousXref())
                .append(" /Root ").append(info.rootObjNum()).append(' ').append(info.rootGen()).append(" R >>\n")
                .append("startxref\n").append(xrefOffset).append("\n%%EOF\n");

        byte[] tail = appendix.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = new byte[prefix.length + (addNewline ? 1 : 0) + tail.length];
        System.arraycopy(prefix, 0, out, 0, prefix.length);
        if (addNewline) {
            out[prefix.length] = '\n';
        }
        System.arraycopy(tail, 0, out, out.length - tail.length, tail.length);
        return out;
    }

    private static String injectPageLabels(String catalog, int labelsObjNum) {
        String cleaned = EXISTING_PAGE_LABELS.matcher(catalog).replaceAll(" ");
        int closing = cleaned.lastIndexOf(">>");
        if (closing < 0) {
            throw new JPDFiumException("Catalog dictionary is not terminated");
        }
        return cleaned.substring(0, closing)
                + " /PageLabels " + labelsObjNum + " 0 R "
                + cleaned.substring(closing);
    }

    private static String pdfString(String value) {
        StringBuilder sb = new StringBuilder(value.length() * 4 + 6);
        sb.append("<FEFF");
        for (int i = 0; i < value.length(); i++) {
            sb.append(String.format("%04X", (int) value.charAt(i)));
        }
        sb.append('>');
        return sb.toString();
    }

    private record CatalogInfo(long previousXref, int trailerSize, int rootObjNum,
            int rootGen, String rootDict) {}

    private static CatalogInfo readCatalogInfo(byte[] pdf) {
        String text = new String(pdf, StandardCharsets.ISO_8859_1);
        int startXrefAt = text.lastIndexOf("startxref");
        if (startXrefAt < 0) {
            throw new JPDFiumException("PDF has no startxref");
        }
        long xrefOffset = parseUnsignedLong(text, skipSpace(text, startXrefAt + "startxref".length()));
        if (xrefOffset <= 0 || xrefOffset >= pdf.length) {
            throw new JPDFiumException("PDF startxref is outside the file");
        }
        XrefTable table = parseClassicXref(text, (int) xrefOffset);
        String trailer = extractDictionary(text, table.trailerDictStart());
        if (trailer == null) {
            throw new JPDFiumException("PDF trailer dictionary is unreadable");
        }
        if (trailer.contains("/Encrypt")) {
            throw new JPDFiumException("Page label editing does not support encrypted documents");
        }
        int trailerSize = (int) intValue(trailer, "/Size", -1);
        if (trailerSize <= 0) {
            throw new JPDFiumException("PDF trailer has no valid /Size");
        }
        int[] rootRef = refValue(trailer, "/Root");
        if (rootRef == null) {
            throw new JPDFiumException("PDF trailer has no /Root reference");
        }
        XrefEntry rootEntry = table.entries().stream()
                .filter(e -> e.objNum == rootRef[0])
                .findFirst()
                .orElse(null);
        if (rootEntry == null || !rootEntry.inUse) {
            throw new JPDFiumException("Catalog object " + rootRef[0] + " is not in the classic xref table");
        }
        String rootDict = extractDictionary(text, rootEntry.offset);
        if (rootDict == null) {
            throw new JPDFiumException("Catalog object " + rootRef[0] + " is unreadable");
        }
        return new CatalogInfo(xrefOffset, trailerSize, rootRef[0], rootRef[1], rootDict);
    }

    private record XrefEntry(int objNum, int offset, int gen, boolean inUse) {}

    private record XrefTable(List<XrefEntry> entries, int trailerDictStart) {}

    private static XrefTable parseClassicXref(String text, int offset) {
        int pos = skipSpace(text, offset);
        if (!text.startsWith("xref", pos)) {
            throw new JPDFiumException("Page label editing requires a classic cross-reference table");
        }
        pos += 4;
        List<XrefEntry> entries = new ArrayList<>();
        while (true) {
            pos = skipSpace(text, pos);
            if (pos >= text.length()) {
                throw new JPDFiumException("Truncated xref table");
            }
            if (text.startsWith("trailer", pos)) {
                int dictStart = skipSpace(text, pos + "trailer".length());
                return new XrefTable(entries, dictStart);
            }
            int lineEnd = text.indexOf('\n', pos);
            if (lineEnd < 0) {
                throw new JPDFiumException("Truncated xref subsection header");
            }
            String header = text.substring(pos, lineEnd).trim();
            String[] parts = header.split("\\s+");
            if (parts.length != 2) {
                throw new JPDFiumException("Malformed xref subsection header");
            }
            int startObj;
            int count;
            try {
                startObj = Integer.parseInt(parts[0]);
                count = Integer.parseInt(parts[1]);
            } catch (NumberFormatException e) {
                throw new JPDFiumException("Malformed xref subsection numbers", e);
            }
            pos = lineEnd + 1;
            for (int i = 0; i < count; i++) {
                int entryEnd = text.indexOf('\n', pos);
                if (entryEnd < 0) entryEnd = text.length();
                String entry = text.substring(pos, entryEnd).trim();
                pos = entryEnd + 1;
                String[] fields = entry.split("\\s+");
                if (fields.length < 3) {
                    throw new JPDFiumException("Malformed xref entry");
                }
                try {
                    int entryOffset = Integer.parseInt(fields[0]);
                    int gen = Integer.parseInt(fields[1]);
                    boolean inUse = "n".equals(fields[2]);
                    entries.add(new XrefEntry(startObj + i, entryOffset, gen, inUse));
                } catch (NumberFormatException e) {
                    throw new JPDFiumException("Malformed xref entry values", e);
                }
            }
        }
    }

    private static String extractDictionary(String text, int offset) {
        int pos = skipSpace(text, offset);
        int dictStart;
        if (pos + 1 < text.length() && text.charAt(pos) == '<' && text.charAt(pos + 1) == '<') {
            dictStart = pos;
        } else {
            int objKeyword = indexOfToken(text, "obj", pos);
            if (objKeyword < 0 || objKeyword - pos > 64) {
                return null;
            }
            dictStart = skipSpace(text, objKeyword + 3);
        }
        if (dictStart + 1 >= text.length() || text.charAt(dictStart) != '<' || text.charAt(dictStart + 1) != '<') {
            return null;
        }
        int endLimit = Math.min(text.length(), dictStart + MAX_DICTIONARY_BYTES);
        int depth = 0;
        int i = dictStart;
        while (i + 1 < endLimit) {
            if (text.charAt(i) == '<' && text.charAt(i + 1) == '<') {
                depth++;
                i += 2;
            } else if (text.charAt(i) == '>' && text.charAt(i + 1) == '>') {
                depth--;
                i += 2;
                if (depth == 0) {
                    return text.substring(dictStart, i);
                }
            } else {
                i++;
            }
        }
        return null;
    }

    private static int indexOfToken(String text, String token, int from) {
        int at = text.indexOf(token, from);
        while (at >= 0) {
            boolean before = at == 0 || Character.isWhitespace(text.charAt(at - 1));
            int after = at + token.length();
            boolean end = after >= text.length() || Character.isWhitespace(text.charAt(after));
            if (before && end) {
                return at;
            }
            at = text.indexOf(token, at + 1);
        }
        return -1;
    }

    private static long intValue(String dict, String key, long fallback) {
        int at = dict.indexOf(key);
        if (at < 0) {
            return fallback;
        }
        int i = skipSpace(dict, at + key.length());
        long value = 0;
        boolean digits = false;
        while (i < dict.length() && Character.isDigit(dict.charAt(i))) {
            value = value * 10 + (dict.charAt(i) - '0');
            digits = true;
            i++;
        }
        return digits ? value : fallback;
    }

    private static int[] refValue(String dict, String key) {
        int at = dict.indexOf(key);
        if (at < 0) {
            return null;
        }
        int i = skipSpace(dict, at + key.length());
        long first = parseUnsignedLong(dict, i);
        if (first < 0) return null;
        i = skipSpace(dict, (int) firstEnd(dict, i));
        long second = parseUnsignedLong(dict, i);
        if (second < 0) return null;
        i = skipSpace(dict, (int) firstEnd(dict, i));
        if (i >= dict.length() || dict.charAt(i) != 'R') {
            return null;
        }
        return new int[] {(int) first, (int) second};
    }

    private static long parseUnsignedLong(String text, int start) {
        int i = skipSpace(text, start);
        if (i >= text.length() || !Character.isDigit(text.charAt(i))) {
            return -1;
        }
        long value = 0;
        while (i < text.length() && Character.isDigit(text.charAt(i))) {
            value = value * 10 + (text.charAt(i) - '0');
            i++;
        }
        return value;
    }

    private static long firstEnd(String text, int start) {
        int i = skipSpace(text, start);
        while (i < text.length() && Character.isDigit(text.charAt(i))) {
            i++;
        }
        return i;
    }

    private static int skipSpace(String text, int pos) {
        while (pos < text.length()) {
            char c = text.charAt(pos);
            if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\f' || c == 0) {
                pos++;
            } else {
                break;
            }
        }
        return pos;
    }
}
