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

public final class RunningHeadDetector {

    private static final float ZONE = 0.13f;
    private static final float MIN_SHARE = 0.4f;
    private static final Pattern DIGITS = Pattern.compile("[0-9]+");
    private static final Pattern ROMAN_ONLY = Pattern.compile("(?i)^[-\u2013 ]*[ivxlc]{1,6}[-\u2013 ]*$");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private RunningHeadDetector() {}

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
