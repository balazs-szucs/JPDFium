package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * Read PDF page labels (the logical page numbers like i, ii, iii, 1, 2, 3
 * shown in viewers, distinct from physical page indices).
 *
 * <p>Uses PDFium's {@code FPDF_GetPageLabel} to read labels defined by the
 * document's {@code /PageLabels} number tree.
 *
 * <p>The first query against a document scans every page through the native
 * API once and compresses the result into a parsed label-range table (see
 * {@link PageLabelTable}), tagged with the document's content generation
 * (see {@link PdfDocument#pageLabelCacheEpoch()}). Later queries derive the
 * requested label from that table with a binary search over range starts
 * instead of paying two native calls per page, and {@link #list} returns the
 * table's materialised list. Any content mutation or structural reload moves
 * the generation and the next query rebuilds the table, so labels are always
 * the ones the native API would return now. The compression is greedy but
 * exact by construction: a range is only extended over pages whose native
 * label the range's formatting reproduces, and anything it cannot reproduce
 * (prefix-only ranges, empty labels, non-canonical numbers) falls back to
 * literal per-range labels, so output is identical to querying every page.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("book.pdf"))) {
 *     List<String> labels = PdfPageLabels.list(doc);
 *     labels.forEach(l -> System.out.println("  " + l));
 * }
 * }</pre>
 */
public final class PdfPageLabels {

    private PdfPageLabels() {}

    /** Numbering style of a page-label range, mirroring the PDF {@code /S} values. */
    public enum Style {
        /** No numbering: the label is the range prefix alone. */
        NONE,
        /** Decimal digits ({@code /D}). */
        DECIMAL,
        /** Upper-case roman numerals ({@code /R}). */
        ROMAN_UPPER,
        /** Lower-case roman numerals ({@code /r}). */
        ROMAN_LOWER,
        /** Upper-case letters ({@code /A}): A..Z, then AA..ZZ repeated per letter. */
        LETTER_UPPER,
        /** Lower-case letters ({@code /a}): a..z, then aa..zz repeated per letter. */
        LETTER_LOWER
    }

    /**
     * One maximal run of pages sharing a label prefix and numbering style.
     *
     * @param startPage  0-based index of the first page in the range
     * @param prefix     literal label prefix (may be empty)
     * @param style      numbering style applied to the page's value
     * @param startValue numbering value at {@code startPage}; ignored for {@link Style#NONE}
     */
    public record Range(int startPage, String prefix, Style style, int startValue) {}

    /**
     * Parsed label ranges for one document snapshot. A page's label is derived
     * with a binary search over the range starts plus the range's formatting,
     * with no native call. Instances are created by {@link PdfPageLabels} and
     * retained by the owning {@link PdfDocument} (see
     * {@link PdfDocument#cachedPageLabelTable(long, int)}).
     *
     * <p><strong>Internal use only.</strong> External callers must not invoke
     * this; it exists so {@link PdfDocument} can hold the generation-stamped
     * cache created by this class.
     */
    public static final class PageLabelTable {

        private final int pageCount;
        private final int[] starts;
        private final Range[] ranges;
        private volatile List<String> materialised;

        private PageLabelTable(int pageCount, List<Range> ranges) {
            this.pageCount = pageCount;
            this.ranges = ranges.toArray(new Range[0]);
            this.starts = new int[this.ranges.length];
            for (int i = 0; i < this.ranges.length; i++) {
                this.starts[i] = this.ranges[i].startPage();
            }
        }

        /** Number of pages this table was built for. */
        public int pageCount() {
            return pageCount;
        }

        /** The parsed ranges, in page order. */
        public List<Range> ranges() {
            return List.of(ranges);
        }

        /**
         * Derive the label for a page by binary-searching the range starts.
         * Out-of-range indices and pages with no label yield empty, matching
         * the native API.
         */
        public Optional<String> labelAt(int pageIndex) {
            if (pageIndex < 0 || pageIndex >= pageCount) return Optional.empty();
            int r = Arrays.binarySearch(starts, pageIndex);
            if (r < 0) r = -r - 2;
            Range range = ranges[r];
            String label = format(range.prefix(), range.style(),
                    range.startValue() + (pageIndex - range.startPage()));
            return label.isEmpty() ? Optional.empty() : Optional.of(label);
        }

        /** All labels in page order; materialised once and retained. */
        List<String> toList() {
            List<String> cached = materialised;
            if (cached != null) return cached;
            List<String> built = new ArrayList<>(pageCount);
            for (int i = 0; i < pageCount; i++) {
                built.add(labelAt(i).orElse(""));
            }
            cached = Collections.unmodifiableList(built);
            materialised = cached;
            return cached;
        }

        /**
         * Compress verbatim per-page labels (empty string for "no label") into
         * ranges. Each range only extends over pages it reproduces exactly, so
         * deriving labels from the result reproduces the input verbatim.
         */
        static PageLabelTable fromLabels(String[] labels) {
            List<Range> ranges = new ArrayList<>();
            int n = labels.length;
            int i = 0;
            while (i < n) {
                String label = labels[i];
                if (label.isEmpty()) {
                    int j = i + 1;
                    while (j < n && labels[j].isEmpty()) j++;
                    ranges.add(new Range(i, "", Style.NONE, 0));
                    i = j;
                    continue;
                }
                Candidate best = null;
                int bestRun = -1;
                for (Candidate candidate : candidates(label)) {
                    int run = runLength(labels, i, candidate);
                    if (run > bestRun) {
                        best = candidate;
                        bestRun = run;
                    }
                }
                ranges.add(new Range(i, best.prefix(), best.style(), best.value()));
                i += bestRun;
            }
            return new PageLabelTable(n, ranges);
        }

        private record Candidate(String prefix, Style style, int value) {}
    }

    /**
     * Get the page label for a specific page.
     *
     * @param doc       open PDF document
     * @param pageIndex 0-based page index
     * @return the page label, or empty if no label is defined or the index is out of range
     */
    public static Optional<String> get(PdfDocument doc, int pageIndex) {
        int count = doc.pageCount();
        if (pageIndex < 0 || pageIndex >= count) return Optional.empty();
        return tableFor(doc, count).labelAt(pageIndex);
    }

    /**
     * Get all page labels for the entire document.
     *
     * @param doc open PDF document
     * @return list of labels indexed by page number; empty string if page has no label
     */
    public static List<String> list(PdfDocument doc) {
        int count = doc.pageCount();
        if (count == 0) return Collections.emptyList();
        return tableFor(doc, count).toList();
    }

    /**
     * Check if the document has any page labels defined.
     *
     * @param doc open PDF document
     * @return true if at least one page has a non-empty label
     */
    public static boolean hasLabels(PdfDocument doc) {
        // Check first few pages for labels
        int count = doc.pageCount();
        int check = Math.min(count, 5);
        PageLabelTable cached = doc.cachedPageLabelTable(doc.pageLabelCacheEpoch(), count);
        if (cached != null) {
            for (int i = 0; i < check; i++) {
                if (cached.labelAt(i).isPresent()) return true;
            }
            return false;
        }
        MemorySegment rawDoc = doc.rawHandleForRead();
        for (int i = 0; i < check; i++) {
            if (getUncached(rawDoc, i).isPresent()) return true;
        }
        return false;
    }

    /**
     * The cached table for this document snapshot, building it by scanning
     * every page through the native API on first use. The table is tagged
     * with the generation captured before the scan, so a mutation during the
     * scan leaves a stale-tagged entry the next lookup misses and rebuilds.
     */
    private static PageLabelTable tableFor(PdfDocument doc, int count) {
        long epoch = doc.pageLabelCacheEpoch();
        PageLabelTable cached = doc.cachedPageLabelTable(epoch, count);
        if (cached != null) return cached;

        MemorySegment rawDoc = doc.rawHandleForRead();
        String[] labels = new String[count];
        for (int i = 0; i < count; i++) {
            labels[i] = getUncached(rawDoc, i).orElse("");
        }
        PageLabelTable table = PageLabelTable.fromLabels(labels);
        doc.cachePageLabelTable(epoch, count, table);
        return table;
    }

    /** Baseline per-page native query: size call, then fill call, empty on any failure. */
    private static Optional<String> getUncached(MemorySegment rawDoc, int pageIndex) {
        try (Arena arena = Arena.ofConfined()) {
            // First call: get required buffer size
            long needed;
            try {
                needed = (long) DocBindings.FPDF_GetPageLabel.invokeExact(
                        rawDoc, pageIndex, MemorySegment.NULL, 0L);
            } catch (Throwable t) { return Optional.empty(); }

            if (needed <= 2) return Optional.empty(); // 2 = just the null terminator

            // Second call: get the label
            MemorySegment buf = arena.allocate(needed);
            try {
                long actual = (long) DocBindings.FPDF_GetPageLabel.invokeExact(
                        rawDoc, pageIndex, buf, needed);
                if (actual <= 2) return Optional.empty();
            } catch (Throwable t) { return Optional.empty(); }

            String label = FfmHelper.fromWideString(buf, needed);
            return label.isEmpty() ? Optional.empty() : Optional.of(label);
        }
    }

    // ---- Range compression helpers ----

    private static int runLength(String[] labels, int start, PageLabelTable.Candidate candidate) {
        int run = 0;
        while (start + run < labels.length
                && format(candidate.prefix(), candidate.style(), candidate.value() + run)
                        .equals(labels[start + run])) {
            run++;
        }
        return run;
    }

    private static List<PageLabelTable.Candidate> candidates(String label) {
        List<PageLabelTable.Candidate> out = new ArrayList<>();
        int len = label.length();

        // Decimal: every suffix of the trailing digit run, plus a negative
        // variant when the preceding character is '-'. A suffix is only a
        // candidate when it is the canonical rendering of its value, which
        // rejects leading zeros ("007") and "-0".
        int digitStart = len;
        while (digitStart > 0 && Character.isDigit(label.charAt(digitStart - 1))) digitStart--;
        for (int p = digitStart; p < len; p++) {
            String suffix = label.substring(p);
            int value;
            try {
                value = Integer.parseInt(suffix);
            } catch (NumberFormatException e) {
                continue;
            }
            if (Integer.toString(value).equals(suffix)) {
                out.add(new PageLabelTable.Candidate(label.substring(0, p), Style.DECIMAL, value));
            }
            if (p > 0 && label.charAt(p - 1) == '-' && value != 0
                    && Integer.toString(-value).equals(label.substring(p - 1))) {
                out.add(new PageLabelTable.Candidate(label.substring(0, p - 1), Style.DECIMAL, -value));
            }
        }

        // Roman: every suffix of the trailing roman-digit run that is the
        // canonical rendering of its value.
        String upperDigits = "IVXLCDM";
        String lowerDigits = "ivxlcdm";
        for (int s = 0; s < 2; s++) {
            String digits = s == 0 ? upperDigits : lowerDigits;
            boolean lower = s == 1;
            int romanStart = len;
            while (romanStart > 0 && digits.indexOf(label.charAt(romanStart - 1)) >= 0) romanStart--;
            for (int p = romanStart; p < len; p++) {
                String suffix = label.substring(p);
                int value = parseRoman(suffix, lower);
                if (value > 0 && formatRoman(value, lower).equals(suffix)) {
                    out.add(new PageLabelTable.Candidate(label.substring(0, p),
                            lower ? Style.ROMAN_LOWER : Style.ROMAN_UPPER, value));
                }
            }
        }

        // Letters: PDFium renders value v as the letter for (v-1)%26 repeated
        // (v-1)/26+1 times (27 -> "AA", 28 -> "BB", 53 -> "AAA"). Every
        // same-character suffix of the trailing run is a candidate.
        char last = label.charAt(len - 1);
        if ((last >= 'A' && last <= 'Z') || (last >= 'a' && last <= 'z')) {
            boolean lower = last >= 'a';
            char base = lower ? 'a' : 'A';
            int runStart = len;
            while (runStart > 0 && label.charAt(runStart - 1) == last) runStart--;
            for (int k = 1; k <= len - runStart; k++) {
                int value = (k - 1) * 26 + (last - base + 1);
                out.add(new PageLabelTable.Candidate(label.substring(0, len - k),
                        lower ? Style.LETTER_LOWER : Style.LETTER_UPPER, value));
            }
        }

        // Prefix-only is always a candidate: it reproduces at least this page.
        out.add(new PageLabelTable.Candidate(label, Style.NONE, 0));
        return out;
    }

    private static String format(String prefix, Style style, int value) {
        String numbered = switch (style) {
            case NONE -> "";
            case DECIMAL -> Integer.toString(value);
            case ROMAN_UPPER -> formatRoman(value, false);
            case ROMAN_LOWER -> formatRoman(value, true);
            case LETTER_UPPER, LETTER_LOWER -> formatLetters(value, style == Style.LETTER_LOWER);
        };
        return prefix + numbered;
    }

    private static String formatRoman(int value, boolean lower) {
        if (value <= 0) return "";
        int[] amounts = {1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1};
        String[] glyphs = {"M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I"};
        StringBuilder sb = new StringBuilder();
        int remaining = value;
        for (int i = 0; i < amounts.length; i++) {
            while (remaining >= amounts[i]) {
                sb.append(glyphs[i]);
                remaining -= amounts[i];
            }
        }
        String result = sb.toString();
        return lower ? result.toLowerCase() : result;
    }

    private static int parseRoman(String suffix, boolean lower) {
        int result = 0;
        int previous = 0;
        for (int i = suffix.length() - 1; i >= 0; i--) {
            int v = romanValue(suffix.charAt(i), lower);
            if (v < 0) return -1;
            if (v < previous) {
                result -= v;
            } else {
                result += v;
                previous = v;
            }
        }
        return result;
    }

    private static int romanValue(char c, boolean lower) {
        char u = lower ? Character.toUpperCase(c) : c;
        return switch (u) {
            case 'I' -> 1;
            case 'V' -> 5;
            case 'X' -> 10;
            case 'L' -> 50;
            case 'C' -> 100;
            case 'D' -> 500;
            case 'M' -> 1000;
            default -> -1;
        };
    }

    private static String formatLetters(int value, boolean lower) {
        if (value <= 0) return "";
        char c = (char) ((lower ? 'a' : 'A') + (value - 1) % 26);
        int reps = (value - 1) / 26 + 1;
        return String.valueOf(c).repeat(reps);
    }
}
