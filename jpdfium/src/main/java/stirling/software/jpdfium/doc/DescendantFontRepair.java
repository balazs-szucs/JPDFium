package stirling.software.jpdfium.doc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stand-in repair for Type0 (composite) fonts whose CIDFont descendant is missing.
 *
 * <p>A Type0 font dictionary carries a one-element {@code /DescendantFonts} array
 * referencing its CIDFont (ISO 32000-1:2008, §9.7.6.1, Table 121). If that
 * descendant object was deleted, replaced by {@code null}/garbage, or never
 * written, readers cannot load the font at all: PDFium's
 * {@code CPDF_CIDFont::Load()} returns {@code false} when the descendant
 * dictionary is absent, so every glyph shown with the font loses its Unicode
 * mapping and text extraction comes back empty - even though the parent
 * Type0 dictionary, its {@code /Encoding} CMap and its {@code /ToUnicode} CMap
 * (the entries that actually map character codes to Unicode, §9.10) survive.
 *
 * <p>This repair appends an <em>incremental update</em> that redefines the
 * missing descendant reference as a minimal CIDFontType2 stand-in (ISO 32000
 * Table 117: {@code /Subtype /CIDFontType2}, {@code /BaseFont} copied from the
 * parent, {@code /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity)
 * /Supplement 0 >>}, a fresh minimal {@code /FontDescriptor}, {@code /DW 1000},
 * which is also the Table 117 default) plus its new FontDescriptor object.
 * The original bytes are never rewritten in place, so the change is a pure
 * append that any xref-following reader picks up, and a file whose
 * descendants are all intact is returned byte-for-byte unchanged.
 *
 * <p>Limits, by design: the stand-in carries no embedded font program, so
 * glyph <em>shapes</em> fall back to the reader's substitute font. What is
 * recovered is the text layer - CIDs decode through the surviving
 * {@code /ToUnicode} CMap and glyphs get the default width {@code DW 1000}
 * (no {@code /W} array is synthesised, since the original widths died with
 * the descendant). Ordering is inferred only for the common UCS2 predefined
 * CMaps (UniGB/UniJIS/UniKS); {@code Identity-H}/{@code Identity-V} and any
 * unknown encoding get {@code (Adobe) /Identity /0}, which ISO 32000 §9.7.3
 * deems compatible with those identity CMaps. Detection is a byte scan for
 * indirect objects, so a descendant that is present but internally damaged
 * beyond recognition is treated as missing, and streams containing the
 * literal bytes {@code endobj} can confuse the scan - acceptable for a
 * salvage pass that only ever appends and never mutates the input.
 */
public final class DescendantFontRepair {

    private DescendantFontRepair() {}

    /**
     * Outcome of a descendant-font repair pass.
     *
     * @param pdf            repaired bytes, or the input unchanged when nothing was missing
     * @param repairedFonts  number of missing CIDFont descendants replaced by a stand-in
     * @param details        human-readable notes, one per repaired font/refusal
     */
    public record Outcome(byte[] pdf, int repairedFonts, List<String> details) {
        /** True when at least one stand-in descendant was synthesised. */
        public boolean changed() {
            return repairedFonts > 0;
        }
    }

    private static final Pattern OBJECT_HEADER =
            Pattern.compile("(\\d+)\\s+(\\d+)\\s+obj\\b");
    private static final Pattern TYPE0_SUBTYPE =
            Pattern.compile("/Subtype\\s*/Type0\\b");
    private static final Pattern CIDFONT_SUBTYPE =
            Pattern.compile("/Subtype\\s*/CIDFontType[02]\\b");
    private static final Pattern DESCENDANT_REF = Pattern.compile(
            "/DescendantFonts\\s*\\[\\s*(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern BASE_FONT =
            Pattern.compile("/BaseFont\\s*/([^\\s/<>{}\\[\\]()]+)");
    private static final Pattern ENCODING_NAME =
            Pattern.compile("/Encoding\\s*/([A-Za-z0-9+\\-\\.]+)");
    private static final Pattern ROOT_REF =
            Pattern.compile("/Root\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern STARTXREF =
            Pattern.compile("startxref\\s+(\\d+)");

    /** One indirect object found in the byte scan; the last occurrence wins. */
    private record IndirectObject(int num, int gen, String body) {}

    /**
     * Repair missing Type0 descendant fonts in {@code pdfBytes}.
     *
     * @param pdfBytes raw PDF bytes (may be damaged; never modified)
     * @return repaired bytes - identical to the input when no descendant is
     *         missing or when the file has no usable trailer to extend
     */
    public static Outcome repair(byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            return new Outcome(pdfBytes, 0, List.of("empty input"));
        }
        String text = new String(pdfBytes, StandardCharsets.ISO_8859_1);

        Map<String, IndirectObject> objects = scanObjects(text);
        int maxObj = objects.values().stream().mapToInt(IndirectObject::num).max().orElse(0);

        // ref key -> stand-in descendant body, and ref key -> new FontDescriptor body
        Map<String, String> descendants = new LinkedHashMap<>();
        Map<String, String> descriptors = new LinkedHashMap<>();
        Map<String, Integer> descriptorNums = new LinkedHashMap<>();
        // object key -> replacement body (only for Type0 parents missing the entry)
        Map<String, String> parentRewrites = new LinkedHashMap<>();
        List<String> details = new ArrayList<>();
        int nextObj = maxObj + 1;

        for (IndirectObject obj : objects.values()) {
            if (!TYPE0_SUBTYPE.matcher(obj.body()).find()) {
                continue;
            }
            String baseFont = firstGroup(BASE_FONT, obj.body(), "RP09StandIn");
            String ordering = orderingFor(firstGroup(ENCODING_NAME, obj.body(), ""));
            Matcher ref = DESCENDANT_REF.matcher(obj.body());

            if (ref.find()) {
                int dNum = Integer.parseInt(ref.group(1));
                int dGen = Integer.parseInt(ref.group(2));
                String key = dNum + " " + dGen;
                IndirectObject descendant = objects.get(key);
                if (descendant != null && CIDFONT_SUBTYPE.matcher(descendant.body()).find()) {
                    continue; // intact descendant - leave untouched
                }
                if (descendants.containsKey(key)) {
                    continue; // two Type0 parents sharing one deleted descendant
                }
                int fdNum = nextObj++;
                descendants.put(key, descendantBody(baseFont, ordering, fdNum));
                descriptors.put(fdNum + " 0", descriptorBody(baseFont));
                descriptorNums.put(key, fdNum);
                details.add("Type0 font " + obj.num() + " " + obj.gen()
                        + ": descendant " + key + " missing/invalid, "
                        + "synthesised CIDFontType2 stand-in with FontDescriptor " + fdNum + " 0");
            } else {
                // No /DescendantFonts entry at all: allocate the descendant and
                // rewrite the parent in the same incremental update.
                int dNum = nextObj++;
                int fdNum = nextObj++;
                String key = dNum + " 0";
                descendants.put(key, descendantBody(baseFont, ordering, fdNum));
                descriptors.put(fdNum + " 0", descriptorBody(baseFont));
                descriptorNums.put(key, fdNum);
                String rewritten = withDescendantEntry(obj.body(), dNum);
                if (rewritten == null) {
                    details.add("Type0 font " + obj.num() + " " + obj.gen()
                            + ": no /DescendantFonts entry and parent dictionary "
                            + "could not be extended; left unchanged");
                    continue;
                }
                parentRewrites.put(obj.num() + " " + obj.gen(), rewritten);
                details.add("Type0 font " + obj.num() + " " + obj.gen()
                        + ": no /DescendantFonts entry, synthesised CIDFontType2 "
                        + "stand-in " + key + " with FontDescriptor " + fdNum + " 0");
            }
        }

        if (descendants.isEmpty()) {
            return new Outcome(pdfBytes, 0, details);
        }

        String root = lastRootRef(text);
        String prevStartxref = lastGroup(text, STARTXREF);
        if (root == null || prevStartxref == null) {
            return new Outcome(pdfBytes, 0,
                    List.of("no usable trailer (/Root or startxref missing); left unchanged"));
        }

        // Incremental update: stand-in descendants, their descriptors, any
        // rewritten parents. Original bytes stay untouched as a prefix.
        StringBuilder out = new StringBuilder(text);
        if (!text.endsWith("\n")) {
            out.append('\n');
        }
        Map<String, Long> offsets = new LinkedHashMap<>();
        Map<String, Integer> gens = new LinkedHashMap<>();
        appendObject(out, offsets, gens, descendants);
        appendObject(out, offsets, gens, descriptors);
        appendObject(out, offsets, gens, parentRewrites);

        int xrefOffset = out.length();
        out.append(String.format("xref%n"));
        for (Map.Entry<String, Long> e : offsets.entrySet()) {
            int num = Integer.parseInt(e.getKey().split(" ")[0]);
            out.append(num).append(" 1\n");
            out.append(String.format("%010d %05d n %n", e.getValue(), gens.get(e.getKey())));
        }
        int size = Math.max(maxObj, nextObj - 1) + 1;
        out.append("trailer\n<< /Size ").append(size)
                .append(" /Root ").append(root)
                .append(" /Prev ").append(prevStartxref).append(" >>\n");
        out.append("startxref\n").append(xrefOffset).append("\n%%EOF\n");

        byte[] repaired = out.toString().getBytes(StandardCharsets.ISO_8859_1);
        return new Outcome(repaired, descendants.size(), List.copyOf(details));
    }

    /** Count Type0 fonts whose descendant is missing/invalid, without modifying anything. */
    public static int countMissingDescendants(byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            return 0;
        }
        String text = new String(pdfBytes, StandardCharsets.ISO_8859_1);
        Map<String, IndirectObject> objects = scanObjects(text);
        int missing = 0;
        for (IndirectObject obj : objects.values()) {
            if (!TYPE0_SUBTYPE.matcher(obj.body()).find()) {
                continue;
            }
            Matcher ref = DESCENDANT_REF.matcher(obj.body());
            if (!ref.find()) {
                missing++;
                continue;
            }
            IndirectObject descendant = objects.get(ref.group(1) + " " + ref.group(2));
            if (descendant == null || !CIDFONT_SUBTYPE.matcher(descendant.body()).find()) {
                missing++;
            }
        }
        return missing;
    }

    private static Map<String, IndirectObject> scanObjects(String text) {
        Map<String, IndirectObject> objects = new LinkedHashMap<>();
        Matcher m = OBJECT_HEADER.matcher(text);
        while (m.find()) {
            int bodyStart = m.end();
            int end = text.indexOf("endobj", bodyStart);
            if (end < 0) {
                continue;
            }
            int num = Integer.parseInt(m.group(1));
            int gen = Integer.parseInt(m.group(2));
            // Last occurrence wins: incremental updates supersede earlier bodies.
            objects.put(num + " " + gen,
                    new IndirectObject(num, gen, text.substring(bodyStart, end)));
        }
        return objects;
    }

    private static void appendObject(StringBuilder out, Map<String, Long> offsets,
                                     Map<String, Integer> gens, Map<String, String> bodies) {
        for (Map.Entry<String, String> e : bodies.entrySet()) {
            offsets.put(e.getKey(), (long) out.length());
            gens.put(e.getKey(), Integer.parseInt(e.getKey().split(" ")[1]));
            out.append(e.getKey()).append(" obj\n")
                    .append(e.getValue()).append("\nendobj\n");
        }
    }

    private static String descendantBody(String baseFont, String ordering, int fdNum) {
        return "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /" + sanitizeName(baseFont)
                + " /CIDSystemInfo << /Registry (Adobe) /Ordering (" + ordering
                + ") /Supplement 0 >> /FontDescriptor " + fdNum + " 0 R /DW 1000 >>";
    }

    private static String descriptorBody(String baseFont) {
        return "<< /Type /FontDescriptor /FontName /" + sanitizeName(baseFont)
                + " /Flags 4 /FontBBox [-100 -300 900 1100] /ItalicAngle 0"
                + " /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 >>";
    }

    /** Parent body with a /DescendantFonts entry inserted before its dict close. */
    private static String withDescendantEntry(String body, int descendantNum) {
        int streamIdx = body.indexOf("stream");
        int dictEnd = body.lastIndexOf(">>", streamIdx >= 0 ? streamIdx : body.length());
        if (dictEnd < 0) {
            return null;
        }
        return body.substring(0, dictEnd)
                + " /DescendantFonts [" + descendantNum + " 0 R] "
                + body.substring(dictEnd);
    }

    /** Character collection for the stand-in, from the parent's predefined CMap name. */
    private static String orderingFor(String encodingName) {
        if (encodingName.startsWith("UniGB")) {
            return "GB1";
        }
        if (encodingName.startsWith("UniJIS")) {
            return "Japan1";
        }
        if (encodingName.startsWith("UniKS")) {
            return "Korea1";
        }
        return "Identity";
    }

    private static String sanitizeName(String name) {
        String cleaned = name.replaceAll("[^A-Za-z0-9_+\\-.]", "");
        return cleaned.isBlank() ? "RP09StandIn" : cleaned;
    }

    private static String firstGroup(Pattern pattern, String text, String fallback) {
        Matcher m = pattern.matcher(text);
        return m.find() ? m.group(1) : fallback;
    }

    /** Last {@code /Root n g R} in the file, as {@code "n g R"} (groups only). */
    private static String lastRootRef(String text) {
        Matcher m = ROOT_REF.matcher(text);
        String last = null;
        while (m.find()) {
            last = m.group(1) + " " + m.group(2) + " R";
        }
        return last;
    }

    private static String lastGroup(String text, Pattern pattern) {
        Matcher m = pattern.matcher(text);
        String last = null;
        while (m.find()) {
            last = m.group(1);
        }
        return last;
    }
}
