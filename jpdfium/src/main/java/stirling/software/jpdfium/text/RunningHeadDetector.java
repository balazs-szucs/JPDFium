package stirling.software.jpdfium.text;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Detects and strips running heads/feet (repeated header/footer furniture)
 * from extracted pages. Port of Stirling-Office-Convert's
 * {@code layout/HeaderFooter} subsystem, simplified for JPDFium's faithful
 * extractor: stripping is strictly opt-in - {@link PdfTextExtractor} never
 * removes lines on its own.
 *
 * <p>Algorithm (adapted): lines in the top/bottom 13% zones are signed by
 * zone + baseline bucket + normalized text (digits and roman numerals fold
 * to {@code #}, so page numbers sign alike). A signature becomes furniture
 * when it occurs on at least 40% of sampled pages (minimum 2 pages).
 * Two guards from SOC are kept: a signature that is the <em>only</em> line
 * on every page it appears on is content, not furniture (the qpdf
 * shared-font-xobject shape: each page's sole "page N" line over a
 * full-page image), and a page with a single line is never emptied.
 *
 * <p>Simplifications versus SOC: no even/odd parity splitting, no
 * slide-title exemption, no buried-line or lone-page-number logic, and a
 * single page size is assumed for the whole document.
 */
public final class RunningHeadDetector {

    private static final float ZONE = 0.13f;
    private static final float MIN_SHARE = 0.4f;
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern ROMAN_ONLY = Pattern.compile("(?i)^[-\u2013 ]*[ivxlc]{1,6}[-\u2013 ]*$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private RunningHeadDetector() {}

    /**
     * Returns copies of {@code pages} with running-head/footer lines removed.
     * Pages are otherwise unchanged; a document with fewer than two sampled
     * pages (pages carrying any line) is returned as-is.
     *
     * @param pages      extracted pages in document order
     * @param pageWidth  uniform page width in points (for signature slots)
     * @param pageHeight uniform page height in points (zone definition)
     */
    public static List<PageText> strip(List<PageText> pages, float pageWidth, float pageHeight) {
        if (pages == null || pages.isEmpty() || !(pageHeight > 0)) return pages;
        Set<String> furniture = detect(pages, pageWidth, pageHeight);
        if (furniture.isEmpty()) return pages;

        List<PageText> out = new ArrayList<>(pages.size());
        for (PageText page : pages) {
            if (page.lines().size() <= 1) {
                out.add(page);
                continue;
            }
            List<TextLine> kept = new ArrayList<>();
            for (TextLine line : page.lines()) {
                if (!isFurniture(line, pageWidth, pageHeight, furniture)) kept.add(line);
            }
            if (kept.size() == page.lines().size()) {
                out.add(page);
            } else if (kept.isEmpty()) {
                out.add(page);
            } else {
                out.add(withoutLines(page, kept));
            }
        }
        return out;
    }

    private static PageText withoutLines(PageText page, List<TextLine> keptLines) {
        Set<TextChar> keptChars = Collections.newSetFromMap(new IdentityHashMap<>());
        for (TextLine line : keptLines) {
            for (TextWord word : line.words()) keptChars.addAll(word.chars());
        }
        List<TextChar> chars = new ArrayList<>();
        for (TextChar c : page.chars()) {
            if (keptChars.contains(c)) chars.add(c);
        }
        // Char identity can miss when a caller rebuilt PageText; fall back to
        // the chars reachable from the kept lines in line order.
        if (chars.isEmpty() && !keptChars.isEmpty()) {
            for (TextLine line : keptLines) {
                for (TextWord word : line.words()) chars.addAll(word.chars());
            }
        }
        return new PageText(page.pageIndex(), keptLines, chars);
    }

    private static Set<String> detect(List<PageText> pages, float pageWidth, float pageHeight) {
        Map<String, Set<Integer>> sightings = new HashMap<>();
        Map<String, Boolean> soleLineEverywhere = new HashMap<>();
        int sampled = 0;
        for (PageText page : pages) {
            if (page.lines().isEmpty()) continue;
            sampled++;
            Set<String> onPage = new java.util.HashSet<>();
            boolean sole = page.lines().size() == 1;
            for (TextLine line : page.lines()) {
                String sig = signature(line, pageWidth, pageHeight);
                if (sig == null) continue;
                onPage.add(sig);
                soleLineEverywhere.merge(sig, sole, (a, b) -> a && b);
            }
            for (String sig : onPage) {
                sightings.computeIfAbsent(sig, k -> new java.util.HashSet<>()).add(page.pageIndex());
            }
        }
        if (sampled < 2) return Set.of();
        int needed = Math.max(2, (int) Math.ceil(sampled * MIN_SHARE));
        Set<String> furniture = new java.util.HashSet<>();
        for (Map.Entry<String, Set<Integer>> e : sightings.entrySet()) {
            if (e.getValue().size() >= needed && !soleLineEverywhere.getOrDefault(e.getKey(), false)) {
                furniture.add(e.getKey());
            }
        }
        return furniture;
    }

    private static boolean isFurniture(TextLine line, float pageWidth, float pageHeight, Set<String> furniture) {
        String sig = signature(line, pageWidth, pageHeight);
        return sig != null && furniture.contains(sig);
    }

    /** Zone + baseline bucket signature, or {@code null} outside the header/footer zones. */
    static String signature(TextLine line, float pageWidth, float pageHeight) {
        boolean top = line.y() >= pageHeight * (1f - ZONE);
        boolean bottom = !top && line.y() + line.height() <= pageHeight * ZONE;
        if (!top && !bottom) return null;
        String text = normalize(line.text());
        if (text.isEmpty()) return null;
        float baseline = line.y() + 0.2f * line.height();
        int yBucket = Math.round(baseline / 4f);
        float slotWidth = pageWidth > 0 ? pageWidth / 12f : 1f;
        float centre = line.x() + line.width() / 2f;
        int slot = Math.round(centre / slotWidth);
        return (top ? "H|" : "F|") + yBucket + "|" + slot + "|" + text;
    }

    static String normalize(String text) {
        if (text == null) return "";
        String normalized = text.strip().toLowerCase(Locale.ROOT);
        if (ROMAN_ONLY.matcher(normalized).matches()) {
            normalized = normalized.replaceAll("(?i)[ivxlc]+", "#");
        }
        normalized = DIGITS.matcher(normalized).replaceAll("#");
        return WHITESPACE.matcher(normalized).replaceAll(" ").strip();
    }
}
