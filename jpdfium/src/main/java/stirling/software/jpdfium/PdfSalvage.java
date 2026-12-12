package stirling.software.jpdfium;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort structural rebuild for documents the native parser rejects outright.
 *
 * <p>PDFium refuses to open a file whose header is missing, whose trailer keyword
 * or xref section is gone (for example a file truncated before its cross-reference
 * section), or whose trailer points at the wrong catalog object. Other readers
 * recover by scanning for indirect objects and synthesising a fresh
 * cross-reference section and trailer. This class does the same in Java: it scans
 * for {@code N G obj} headers outside stream data, takes the last revision of
 * each object, locates the catalog by its {@code /Type /Catalog} entry, and
 * appends a new xref table and trailer (preserving any {@code /Info},
 * {@code /Encrypt} and {@code /ID} entries that still resolve). A header is
 * prepended when the file has none.
 *
 * <p>This is only ever tried after a normal open has already failed, and callers
 * rethrow the original failure when the rebuilt bytes do not open either, so
 * salvage can never turn a readable document into a different one.
 */
final class PdfSalvage {

    /** Salvage materialises the whole document on the heap; refuse absurd inputs. */
    static final long MAX_SALVAGE_BYTES = 256L << 20;

    private static final Pattern OBJECT_HEADER = Pattern.compile("(\\d+)\\s+(\\d+)\\s+obj\\b");
    private static final Pattern CATALOG_TYPE = Pattern.compile("/Type\\s*/Catalog(?![A-Za-z])");
    private static final Pattern STANDARD_FILTER = Pattern.compile("/Filter\\s*/Standard(?![A-Za-z0-9])");
    private static final Pattern PAGE_TYPE = Pattern.compile("/Type\\s*/Page(?![A-Za-z0-9])");
    private static final Pattern PAGES_NODE = Pattern.compile("/Type\\s*/Pages(?![A-Za-z0-9])");
    private static final Pattern PAGES_REF_IN_CATALOG =
            Pattern.compile("/Pages\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern KIDS_ARRAY = Pattern.compile("/Kids\\s*\\[([^\\]]*)\\]");
    private static final Pattern KID_REF = Pattern.compile("(\\d+)\\s+(\\d+)\\s+R");

    /** Object numbers at or above this bound are treated as scan accidents, not objects. */
    private static final int MAX_OBJECT_NUMBER = 8_000_000;
    private static final Pattern TRAILER_REF =
            Pattern.compile("/(Encrypt|Info)\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern TRAILER_ID =
            Pattern.compile("/ID\\s*\\[\\s*<([0-9A-Fa-f\\s]+)>\\s*<([0-9A-Fa-f\\s]+)>\\s*\\]");
    private static final byte[] HEADER =
            "%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1);

    private PdfSalvage() {}

    private record ObjRef(int number, int generation, int offset) {}

    /**
     * Returns rebuilt bytes with a synthesised xref section and trailer, or
     * {@code null} when no catalog object can be located.
     */
    static byte[] rebuild(byte[] data) {
        if (data == null || data.length < 8) {
            return null;
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);
        byte[] prefix = text.contains("%PDF-") ? new byte[0] : HEADER;
        int shift = prefix.length;

        Map<Integer, ObjRef> objects = new LinkedHashMap<>();
        Map<Integer, String> retainedHeads = new LinkedHashMap<>();
        java.util.List<ObjRef> pageLeaves = new java.util.ArrayList<>();
        ObjRef catalog = null;
        ObjRef encryptCandidate = null;
        Matcher matcher = OBJECT_HEADER.matcher(text);
        int skipUntil = -1;
        int pos = 0;
        while (matcher.find(pos)) {
            pos = matcher.end();
            if (matcher.start() < skipUntil) {
                continue;
            }
            int number;
            int generation;
            try {
                number = Integer.parseInt(matcher.group(1));
                generation = Integer.parseInt(matcher.group(2));
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (number <= 0 || number >= MAX_OBJECT_NUMBER || generation < 0 || generation >= 65535) {
                continue;
            }
            int bodyStart = matcher.end();
            int endobj = text.indexOf("endobj", bodyStart);
            int bodyEnd = endobj == -1 ? text.length() : endobj;
            int streamKw = streamKeyword(text, bodyStart, bodyEnd);
            int dictEnd = streamKw == -1 ? bodyEnd : streamKw;
            ObjRef ref = new ObjRef(number, generation, shift + matcher.start());
            objects.put(number, ref);
            String head = text.substring(bodyStart, Math.min(dictEnd, bodyStart + 65536));
            if (CATALOG_TYPE.matcher(head).find()) {
                catalog = ref;
                retainedHeads.put(number, head);
            }
            if (PAGE_TYPE.matcher(head).find() && !head.contains("/Kids")) {
                pageLeaves.add(ref);
            }
            if (PAGES_NODE.matcher(head).find()) {
                retainedHeads.put(number, head);
            }
            if (STANDARD_FILTER.matcher(head).find()) {
                encryptCandidate = ref;
            }
            if (streamKw != -1) {
                int endstream = text.indexOf("endstream", streamKw);
                skipUntil = endstream == -1 ? bodyEnd : endstream + "endstream".length();
            }
        }
        if (objects.isEmpty()) {
            return null;
        }

        int max = 0;
        for (Integer number : objects.keySet()) {
            max = Math.max(max, number);
        }

        // LX05: a preserved tree whose /Pages node (or a /Kids entry) does not
        // resolve rebuilds to a zero-page or dangling-kid document that opens
        // silently. When no object stream is present (so the scan can be
        // trusted to see every structural object), synthesise the missing
        // /Pages node from the scanned page leaves, prune dangling kids, or
        // synthesise catalog+pages when the catalog itself is gone. Anything
        // that does not apply cleanly falls back to the preserved tree.
        // An object stream's own dictionary is never compressed, so a file
        // that packs objects always contains the plain text "/ObjStm"; when
        // it is absent no scanned page leaf can be hiding in a stream.
        boolean hasObjStm = text.contains("/ObjStm");
        Map<Integer, byte[]> extraBodies = new LinkedHashMap<>();
        Map<Integer, Integer> extraGens = new LinkedHashMap<>();
        int rootNumber = catalog == null ? -1 : catalog.number();
        int rootGen = catalog == null ? 0 : catalog.generation();
        if (!hasObjStm && !pageLeaves.isEmpty()) {
            if (catalog == null) {
                int pagesNum = max + 1;
                int catalogNum = max + 2;
                extraBodies.put(pagesNum, pagesObject(pagesNum, 0, pageLeaves));
                extraGens.put(pagesNum, 0);
                extraBodies.put(catalogNum,
                        dictObject(catalogNum, 0, "<< /Type /Catalog /Pages " + pagesNum + " 0 R >>"));
                extraGens.put(catalogNum, 0);
                rootNumber = catalogNum;
                rootGen = 0;
                max = catalogNum;
            } else {
                String catHead = retainedHeads.get(catalog.number());
                Matcher pm = catHead == null ? null : PAGES_REF_IN_CATALOG.matcher(catHead);
                if (pm != null && pm.find()) {
                    Integer pagesNum = parseBounded(pm.group(1));
                    Integer pagesGen = parseBounded(pm.group(2));
                    if (pagesNum == null || pagesGen == null || pagesNum >= MAX_OBJECT_NUMBER) {
                        int freshPages = max + 1;
                        extraBodies.put(freshPages, pagesObject(freshPages, 0, pageLeaves));
                        extraGens.put(freshPages, 0);
                        String newCat = PAGES_REF_IN_CATALOG.matcher(catHead)
                                .replaceFirst("/Pages " + freshPages + " 0 R");
                        extraBodies.put(catalog.number(),
                                dictObject(catalog.number(), catalog.generation(), newCat));
                        extraGens.put(catalog.number(), catalog.generation());
                        max = Math.max(max, freshPages);
                    } else if (!objects.containsKey(pagesNum)) {
                        extraBodies.put(pagesNum, pagesObject(pagesNum, pagesGen, pageLeaves));
                        extraGens.put(pagesNum, pagesGen);
                        max = Math.max(max, pagesNum);
                    } else {
                        String newPages = prunedPagesBody(retainedHeads.get(pagesNum), objects);
                        if (newPages != null) {
                            ObjRef pagesRef = objects.get(pagesNum);
                            extraBodies.put(pagesNum, dictObject(pagesNum, pagesRef.generation(), newPages));
                            extraGens.put(pagesNum, pagesRef.generation());
                        }
                    }
                }
            }
        }
        if (catalog == null && extraBodies.isEmpty()) {
            return null;
        }

        int extraStart = prefix.length + data.length
                + (data.length > 0 && data[data.length - 1] == '\n' ? 0 : 1);
        Map<Integer, Integer> extraOffsets = new LinkedHashMap<>();
        java.io.ByteArrayOutputStream extraOut = new java.io.ByteArrayOutputStream();
        for (Map.Entry<Integer, byte[]> e : extraBodies.entrySet()) {
            extraOffsets.put(e.getKey(), extraStart + extraOut.size());
            extraOut.write(e.getValue(), 0, e.getValue().length);
        }
        byte[] extraBytes = extraOut.toByteArray();

        StringBuilder trailer = new StringBuilder();
        trailer.append("<< /Size ").append(max + 1)
                .append(" /Root ").append(rootNumber).append(' ').append(rootGen).append(" R");
        if (!appendTrailerRef(text, objects, "Encrypt", trailer) && encryptCandidate != null
                && objects.get(encryptCandidate.number()) == encryptCandidate) {
            // No surviving trailer names the encryption dictionary (for example the
            // file was truncated before its xref section): writers emit that
            // dictionary among the last objects, so the last Standard-filter
            // dictionary the scan saw is the one to name. Without it the rebuilt
            // file would open as plain text over still-encrypted strings.
            trailer.append(" /Encrypt ").append(encryptCandidate.number())
                    .append(' ').append(encryptCandidate.generation()).append(" R");
        }
        appendTrailerRef(text, objects, "Info", trailer);
        String[] idParts = lastId(text);
        if (idParts != null) {
            trailer.append(" /ID [<").append(idParts[0]).append("><").append(idParts[1]).append(">]");
        }
        trailer.append(" >>");

        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 ").append(max + 1).append('\n');
        xref.append("0000000000 65535 f \n");
        for (int n = 1; n <= max; n++) {
            Integer extraOffset = extraOffsets.get(n);
            ObjRef ref = objects.get(n);
            if (extraOffset != null) {
                xref.append(String.format("%010d %05d n \n", extraOffset, extraGens.get(n)));
            } else if (ref == null) {
                xref.append("0000000000 65535 f \n");
            } else {
                xref.append(String.format("%010d %05d n \n", ref.offset(), ref.generation()));
            }
        }
        xref.append("trailer\n").append(trailer).append('\n');

        byte[] base = new byte[prefix.length + data.length
                + (data.length > 0 && data[data.length - 1] == '\n' ? 0 : 1)
                + extraBytes.length + xref.length() + 64];
        System.arraycopy(prefix, 0, base, 0, prefix.length);
        System.arraycopy(data, 0, base, prefix.length, data.length);
        int at = prefix.length + data.length;
        if (at > 0 && base[at - 1] != '\n') {
            base[at++] = '\n';
        }
        System.arraycopy(extraBytes, 0, base, at, extraBytes.length);
        at += extraBytes.length;
        byte[] xrefBytes = xref.toString().getBytes(StandardCharsets.ISO_8859_1);
        int xrefOffset = at;
        System.arraycopy(xrefBytes, 0, base, at, xrefBytes.length);
        at += xrefBytes.length;
        byte[] tail = ("startxref\n" + xrefOffset + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(tail, 0, base, at, tail.length);
        at += tail.length;
        byte[] result = new byte[at];
        System.arraycopy(base, 0, result, 0, at);
        return result;
    }

    private static Integer parseBounded(String digits) {
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static byte[] dictObject(int number, int generation, String body) {
        return (number + " " + generation + " obj\n" + body + "\nendobj\n")
                .getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] pagesObject(int number, int generation, java.util.List<ObjRef> leaves) {
        StringBuilder kids = new StringBuilder();
        for (ObjRef leaf : leaves) {
            kids.append(leaf.number()).append(' ').append(leaf.generation()).append(" R ");
        }
        return dictObject(number, generation,
                "<< /Type /Pages /Kids[" + kids + "]/Count " + leaves.size() + " >>");
    }

    /**
     * Returns the /Pages body with dangling /Kids entries pruned and /Count
     * corrected, or {@code null} when no kid is missing or none survive (in
     * which case the preserved tree is left untouched).
     */
    private static String prunedPagesBody(String pagesHead, Map<Integer, ObjRef> objects) {
        if (pagesHead == null) {
            return null;
        }
        Matcher km = KIDS_ARRAY.matcher(pagesHead);
        if (!km.find()) {
            return null;
        }
        java.util.List<ObjRef> survivors = new java.util.ArrayList<>();
        boolean missing = false;
        Matcher rm = KID_REF.matcher(km.group(1));
        while (rm.find()) {
            Integer kn = parseBounded(rm.group(1));
            ObjRef kid = kn == null ? null : objects.get(kn);
            if (kid == null) {
                missing = true;
            } else {
                survivors.add(kid);
            }
        }
        if (!missing || survivors.isEmpty()) {
            return null;
        }
        StringBuilder kids = new StringBuilder();
        for (ObjRef kid : survivors) {
            kids.append(kid.number()).append(' ').append(kid.generation()).append(" R ");
        }
        String body = pagesHead.substring(0, km.start(1)) + kids + pagesHead.substring(km.end(1));
        Matcher cm = Pattern.compile("/Count\\s+\\d+").matcher(body);
        if (cm.find()) {
            body = cm.replaceFirst("/Count " + survivors.size());
        } else {
            int close = body.lastIndexOf(">>");
            if (close < 0) {
                return null;
            }
            body = body.substring(0, close) + " /Count " + survivors.size() + " " + body.substring(close);
        }
        return body;
    }

    private static int streamKeyword(String text, int from, int bodyEnd) {
        int at = text.indexOf("\nstream", from);
        if (at == -1 || at >= bodyEnd) {
            at = text.indexOf("\rstream", from);
        }
        if (at == -1 || at >= bodyEnd) {
            at = indexOfWord(text, "stream", from, bodyEnd);
        }
        return at == -1 || at >= bodyEnd ? -1 : at;
    }

    private static int indexOfWord(String text, String word, int from, int limit) {
        int at = text.indexOf(word, from);
        while (at != -1 && at < limit) {
            int after = at + word.length();
            char next = after < text.length() ? text.charAt(after) : '\0';
            if (next == '\n' || next == '\r') {
                return at;
            }
            at = text.indexOf(word, at + 1);
        }
        return -1;
    }

    private static String[] lastId(String text) {
        Matcher matcher = TRAILER_ID.matcher(text);
        String[] last = null;
        while (matcher.find()) {
            last = new String[] {
                matcher.group(1).replaceAll("\\s", ""), matcher.group(2).replaceAll("\\s", "")};
        }
        if (last != null && (last[0].isEmpty() || last[1].isEmpty()
                || last[0].length() % 2 != 0 || last[1].length() % 2 != 0)) {
            return null;
        }
        return last;
    }

    private static boolean appendTrailerRef(String text, Map<Integer, ObjRef> objects, String name,
            StringBuilder trailer) {
        Matcher matcher = TRAILER_REF.matcher(text);
        String found = null;
        while (matcher.find()) {
            if (matcher.group(1).equals(name)) {
                int number;
                try {
                    number = Integer.parseInt(matcher.group(2));
                    // The bare generation is validated for range only; the scanned
                    // object's generation is what gets emitted, so a trailer that
                    // lies about the generation cannot poison the rebuilt trailer.
                    Integer.parseInt(matcher.group(3));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                ObjRef ref = objects.get(number);
                if (ref != null) {
                    found = " /" + name + " " + number + " " + ref.generation() + " R";
                }
            }
        }
        if (found != null) {
            trailer.append(found);
            return true;
        }
        return false;
    }
}
