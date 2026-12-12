package stirling.software.jpdfium;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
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
 * <p>The full rebuild is only ever tried after a normal open has already failed,
 * and callers rethrow the original failure when the rebuilt bytes do not open
 * either, so salvage can never turn a readable document into a different one.
 * The narrower {@link #correctedIfStale(byte[])} correction is also tried after
 * a successful open when an incremental file's newest xref chain resolves an
 * object to an earlier revision than the last one present (stale entries from
 * a metadata editor): the native parser follows such entries literally and
 * silently yields the old revision, so callers reopen the corrected bytes and
 * keep them only when they open with at least as many pages.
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
    private static final Pattern PREV_REF = Pattern.compile("/Prev\\s+(\\d+)");
    private static final int WINDOW_BYTES = 65536;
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

        Scan scan = scanObjects(text);
        Map<Integer, ObjRef> objects = scan.last();
        Map<Integer, String> retainedHeads = scan.retainedHeads();
        List<ObjRef> pageLeaves = scan.pageLeaves();
        ObjRef catalog = scan.catalog();
        ObjRef encryptCandidate = scan.encryptCandidate();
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
                xref.append(String.format("%010d %05d n \n", ref.offset() + shift, ref.generation()));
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

    /**
     * Last revision per object number, every occurrence, the last catalog, and the
     * rebuild extras (page leaves, retained catalog/Pages heads, encryption candidate).
     * Offsets are relative to the text.
     */
    private record Scan(Map<Integer, ObjRef> last, Map<Integer, List<ObjRef>> all, ObjRef catalog,
            List<ObjRef> pageLeaves, Map<Integer, String> retainedHeads, ObjRef encryptCandidate) {}

    private static Scan scanObjects(String text) {
        Map<Integer, ObjRef> last = new LinkedHashMap<>();
        Map<Integer, List<ObjRef>> all = new LinkedHashMap<>();
        Map<Integer, String> retainedHeads = new LinkedHashMap<>();
        List<ObjRef> pageLeaves = new ArrayList<>();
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
            ObjRef ref = new ObjRef(number, generation, matcher.start());
            last.put(number, ref);
            all.computeIfAbsent(number, n -> new ArrayList<>()).add(ref);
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
        return new Scan(last, all, catalog, pageLeaves, retainedHeads, encryptCandidate);
    }

    /**
     * Cheap gate: the newest classic xref section is followed by a trailer with
     * {@code /Prev}, i.e. the file carries incremental updates. Only such files
     * can resolve an object to an earlier revision through stale xref entries.
     * Reads at most two small windows; never scans the whole input.
     */
    static boolean hasIncrementalChain(byte[] data) {
        if (data == null || data.length < 16) {
            return false;
        }
        int at = lastIndexOfAscii(data, "startxref");
        if (at < 0) {
            return false;
        }
        long offset = parseLongAfter(data, at + "startxref".length(), data.length);
        if (offset < 0 || offset >= data.length) {
            return false;
        }
        int len = (int) Math.min(WINDOW_BYTES, data.length - offset);
        String window = new String(data, (int) offset, len, StandardCharsets.ISO_8859_1);
        return trailerHasPrev(window);
    }

    static boolean hasIncrementalChain(Path path) {
        try (RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r")) {
            long size = raf.length();
            if (size < 16) {
                return false;
            }
            int tailLen = (int) Math.min(size, WINDOW_BYTES);
            byte[] tail = new byte[tailLen];
            raf.seek(size - tailLen);
            raf.readFully(tail);
            String tailText = new String(tail, StandardCharsets.ISO_8859_1);
            int at = tailText.lastIndexOf("startxref");
            if (at < 0) {
                return false;
            }
            long offset = parseLongAt(tailText, at + "startxref".length());
            if (offset < 0 || offset >= size) {
                return false;
            }
            int len = (int) Math.min(WINDOW_BYTES, size - offset);
            byte[] window = new byte[len];
            raf.seek(offset);
            raf.readFully(window);
            return trailerHasPrev(new String(window, StandardCharsets.ISO_8859_1));
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }

    static boolean hasIncrementalChain(MemorySegment segment) {
        try {
            long size = segment.byteSize();
            if (size < 16) {
                return false;
            }
            ByteBuffer view = segment.asByteBuffer().duplicate();
            int tailLen = (int) Math.min(size, WINDOW_BYTES);
            byte[] tail = new byte[tailLen];
            view.position((int) (size - tailLen));
            view.get(tail);
            String tailText = new String(tail, StandardCharsets.ISO_8859_1);
            int at = tailText.lastIndexOf("startxref");
            if (at < 0) {
                return false;
            }
            long offset = parseLongAt(tailText, at + "startxref".length());
            if (offset < 0 || offset >= size) {
                return false;
            }
            int len = (int) Math.min(WINDOW_BYTES, size - offset);
            byte[] window = new byte[len];
            view.position((int) offset);
            view.get(window);
            return trailerHasPrev(new String(window, StandardCharsets.ISO_8859_1));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean trailerHasPrev(String xrefWindow) {
        if (!xrefWindow.startsWith("xref")) {
            return false;
        }
        int at = xrefWindow.indexOf("trailer");
        if (at < 0) {
            return false;
        }
        String snippet = xrefWindow.substring(at, Math.min(xrefWindow.length(), at + 8192));
        return PREV_REF.matcher(snippet).find();
    }

    /** Resolved offsets from following the classic xref chain newest-first, plus the newest trailer dict. */
    private record Chain(Map<Integer, long[]> resolved, String newestDictPrefix, long newestXrefOffset, int length) {}

    private static Chain parseChain(String text) {
        long startxref = parseLongAt(text, lastStartxrefAt(text));
        if (startxref < 0) {
            return null;
        }
        Map<Integer, long[]> resolved = new LinkedHashMap<>();
        Set<Long> visited = new HashSet<>();
        String newestDictPrefix = null;
        long newestXrefOffset = startxref;
        long offset = startxref;
        int length = 0;
        while (offset >= 0) {
            if (offset >= text.length() || !visited.add(offset)) {
                return null;
            }
            if (!text.startsWith("xref", (int) offset)) {
                return null;
            }
            length++;
            if (length > 10000) {
                return null;
            }
            int trailerAt = text.indexOf("trailer", (int) offset);
            if (trailerAt < 0) {
                return null;
            }
            String section = text.substring((int) offset + 4, trailerAt);
            String[] tokens = section.strip().isEmpty() ? new String[0] : section.strip().split("\\s+");
            int t = 0;
            try {
                while (t < tokens.length) {
                    long start = Long.parseLong(tokens[t++]);
                    long count = Long.parseLong(tokens[t++]);
                    if (start < 0 || start > Integer.MAX_VALUE || count < 0 || count > 10_000_000) {
                        return null;
                    }
                    for (long i = 0; i < count; i++) {
                        long entryOffset = Long.parseLong(tokens[t++]);
                        long generation = Long.parseLong(tokens[t++]);
                        String type = tokens[t++];
                        if (type.charAt(0) == 'n') {
                            resolved.putIfAbsent((int) (start + i), new long[] {entryOffset, generation});
                        } else if (type.charAt(0) != 'f') {
                            return null;
                        }
                    }
                }
            } catch (RuntimeException malformed) {
                return null;
            }
            int dictStart = text.indexOf("<<", trailerAt);
            int dictClose = dictStart < 0 ? -1 : text.indexOf(">>", dictStart);
            if (dictStart < 0 || dictClose < 0) {
                return null;
            }
            String dictPrefix = text.substring(dictStart, dictClose);
            if (newestDictPrefix == null) {
                newestDictPrefix = dictPrefix;
            }
            Matcher prev = PREV_REF.matcher(dictPrefix);
            offset = prev.find() ? parseLongOrMinusOne(prev.group(1)) : -1;
            if (offset == -2) {
                return null;
            }
        }
        return new Chain(resolved, newestDictPrefix, newestXrefOffset, length);
    }

    /**
     * Returns the input plus an appended corrective xref section when the newest
     * xref chain resolves some object to an earlier revision than the last one
     * physically present (stale entries written by a metadata editor), or
     * {@code null} when no such entry exists. Files whose newest startxref does
     * not land on a classic xref table return {@code null}: the native parser's
     * own scan-repair already recovers those, as it does wrong startxref values.
     */
    static byte[] correctedIfStale(byte[] data) {
        if (data == null || data.length < 8 || data.length > MAX_SALVAGE_BYTES || !hasIncrementalChain(data)) {
            return null;
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);
        Chain chain = parseChain(text);
        if (chain == null || chain.length() < 2) {
            return null;
        }
        Scan scan = scanObjects(text);
        Map<Integer, ObjRef> stale = new TreeMap<>();
        for (Map.Entry<Integer, long[]> entry : chain.resolved().entrySet()) {
            List<ObjRef> occurrences = scan.all().get(entry.getKey());
            if (occurrences == null || occurrences.isEmpty()) {
                continue;
            }
            ObjRef last = occurrences.get(occurrences.size() - 1);
            if (last.offset() != entry.getValue()[0]) {
                stale.put(entry.getKey(), last);
            }
        }
        if (stale.isEmpty()) {
            return null;
        }
        StringBuilder correction = new StringBuilder("xref\n");
        List<Integer> numbers = new ArrayList<>(stale.keySet());
        int i = 0;
        while (i < numbers.size()) {
            int start = numbers.get(i);
            int end = i;
            while (end + 1 < numbers.size() && numbers.get(end + 1) == numbers.get(end) + 1) {
                end++;
            }
            correction.append(start).append(' ').append(end - i + 1).append('\n');
            for (int k = i; k <= end; k++) {
                ObjRef ref = stale.get(numbers.get(k));
                correction.append(String.format("%010d %05d n \n", ref.offset(), ref.generation()));
            }
            i = end + 1;
        }
        String dict = chain.newestDictPrefix();
        Matcher prev = PREV_REF.matcher(dict);
        String trailerDict = prev.find()
                ? dict.substring(0, prev.start()) + "/Prev " + chain.newestXrefOffset() + " " + dict.substring(prev.end())
                : dict + " /Prev " + chain.newestXrefOffset() + " ";
        correction.append("trailer\n").append(trailerDict).append(">>\n");
        byte[] correctionBytes = correction.toString().getBytes(StandardCharsets.ISO_8859_1);
        int gap = data.length > 0 && data[data.length - 1] == '\n' ? 0 : 1;
        long newXrefOffset = (long) data.length + gap;
        byte[] tail = ("startxref\n" + newXrefOffset + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1);
        byte[] result = new byte[data.length + gap + correctionBytes.length + tail.length];
        System.arraycopy(data, 0, result, 0, data.length);
        int at = data.length;
        if (gap == 1) {
            result[at++] = '\n';
        }
        System.arraycopy(correctionBytes, 0, result, at, correctionBytes.length);
        at += correctionBytes.length;
        System.arraycopy(tail, 0, result, at, tail.length);
        return result;
    }

    private static int lastStartxrefAt(String text) {
        int at = text.lastIndexOf("startxref");
        return at < 0 ? 0 : at + "startxref".length();
    }

    private static long parseLongOrMinusOne(String digits) {
        try {
            return Long.parseLong(digits);
        } catch (RuntimeException ignored) {
            return -2;
        }
    }

    private static long parseLongAt(String text, int from) {
        if (from < 0 || from >= text.length()) {
            return -1;
        }
        return parseLongAfter(text, from, text.length());
    }

    private static long parseLongAfter(String text, int from, int limit) {
        int i = from;
        while (i < limit && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        int start = i;
        while (i < limit && Character.isDigit(text.charAt(i))) {
            i++;
        }
        if (start == i) {
            return -1;
        }
        try {
            return Long.parseLong(text.substring(start, i));
        } catch (RuntimeException ignored) {
            return -1;
        }
    }

    private static long parseLongAfter(byte[] data, int from, int limit) {
        int i = from;
        while (i < limit && (data[i] == ' ' || data[i] == '\n' || data[i] == '\r' || data[i] == '\t')) {
            i++;
        }
        int start = i;
        while (i < limit && data[i] >= '0' && data[i] <= '9') {
            i++;
        }
        if (start == i) {
            return -1;
        }
        long value = 0;
        for (int k = start; k < i; k++) {
            int digit = data[k] - '0';
            if (value > (Long.MAX_VALUE - digit) / 10) {
                return -1;
            }
            value = value * 10 + digit;
        }
        return value;
    }

    private static int lastIndexOfAscii(byte[] data, String ascii) {
        byte[] pattern = ascii.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = data.length - pattern.length; i >= 0; i--) {
            boolean match = true;
            for (int k = 0; k < pattern.length; k++) {
                if (data[i + k] != pattern[k]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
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
