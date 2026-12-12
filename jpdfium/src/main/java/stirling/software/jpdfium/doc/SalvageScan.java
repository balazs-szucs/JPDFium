package stirling.software.jpdfium.doc;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort salvage pre-pass for {@link PdfRepair}: makes a damaged file's tail and
 * cross-reference table trustworthy before the native (qpdf) core ever sees it.
 *
 * <p>qpdf reconstructs a missing/broken xref by scanning the file for {@code N G obj}
 * headers. That scan cannot tell a genuine header from bytes that merely look like one
 * inside stream data, a literal string, a comment, or garbage appended after
 * {@code %%EOF} - and a fake later occurrence shadows the real object, so a page can come
 * back with a stranger's MediaBox and no content. This pass removes that poisoning class:
 *
 * <ol>
 *   <li>truncate everything after the last <em>valid</em> tail ({@code startxref <off>
 *       %%EOF} where {@code off} really points at an {@code xref} section or an
 *       {@code N G obj} header) - trailing garbage, including a fake tail, is dropped;</li>
 *   <li>strip leading garbage before {@code %PDF-} when it sits beyond the 1024-byte
 *       header window readers search, or when the file's offsets demonstrably ignore it;</li>
 *   <li>when the surviving tail is missing/bogus or its classic xref entries disagree
 *       with the objects actually present, append a freshly rebuilt classic xref +
 *       trailer. The object scan tokenizes the file and skips opaque regions (stream
 *       data, literal/hex strings, comments), so fake headers inside them never register.
 *       A stream is only left when its {@code endstream} is corroborated by a following
 *       {@code endobj} (ISO 32000-1 §7.3.8 shape), not at the first look-alike inside
 *       compressed data. Xref-stream tails are trusted as-is.</li>
 * </ol>
 *
 * <p>Scanned candidates are capped ({@code 0 < num < 8_000_000}, {@code 0 <= gen < 65535}):
 * generation 65535 is the classic free-entry sentinel (§7.5.4) and larger numbers in
 * scanned bytes are overwhelmingly payload fiction. The pass never throws and returns
 * the input reference unchanged when nothing needs fixing, so the existing native
 * cascade remains the fallback for everything it cannot salvage.
 */
final class SalvageScan {

    private SalvageScan() {
    }

    private static final int MAX_OBJECT_NUMBER_EXCLUSIVE = 8_000_000;
    private static final int MAX_GENERATION_EXCLUSIVE = 65_535;
    private static final int HEADER_WINDOW = 1024;
    private static final int TRAILER_DICT_CAP = 1 << 20;

    private static final Pattern ROOT_REF =
            Pattern.compile("/Root\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern INFO_REF =
            Pattern.compile("/Info\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern ENCRYPT_REF =
            Pattern.compile("/Encrypt\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern CATALOG_TYPE =
            Pattern.compile("/Type\\s*/Catalog(?![A-Za-z0-9])");
    private static final Pattern STANDARD_FILTER =
            Pattern.compile("/Filter\\s*/Standard(?![A-Za-z0-9])");

    /**
     * Heap bound for the scan, mirroring {@code PdfSalvage.MAX_SALVAGE_BYTES}
     * on the open route: above it the input is returned unchanged and the
     * native cascade handles it. The scan itself is O(n) over the caller's
     * array (no second whole-document copy beyond a rebuilt tail), but a
     * hostile multi-hundred-MB buffer should not get a second full token
     * pass on the repair route either. {@code PdfRepair.repairFile} uses
     * this bound to decide whether the file route may be heap-probed.
     */
    static final long MAX_NORMALIZE_BYTES = 256L << 20;

    private record Tail(int eofEnd, long xrefOffset) {
    }

    private record ObjRef(int num, int gen, long offset) {
    }

    private record Scan(Map<Long, ObjRef> byNumGen, String lastTrailerDict) {
    }

    /**
     * Return a salvaged copy of {@code in}, or {@code in} itself when no salvage applies.
     */
    static byte[] normalize(byte[] in) {
        if (in == null || in.length < 8 || in.length > MAX_NORMALIZE_BYTES) return in;
        try {
            return normalizeOrNull(in);
        } catch (RuntimeException _) {
            return in; // best-effort layer: never break the existing repair cascade
        }
    }

    private static byte[] normalizeOrNull(byte[] in) {
        byte[] cur = truncateAfterValidTail(in);

        int headerAt = indexOf(cur, "%PDF-", 0);
        if (headerAt > 0 && shouldTrimPrefix(cur, headerAt)) {
            cur = Arrays.copyOfRange(cur, headerAt, cur.length);
        }

        Tail tail = findLastValidTail(cur);
        if (tail == null) {
            byte[] rebuilt = appendRebuiltXref(cur, scan(cur));
            return rebuilt != null ? rebuilt : cur;
        }
        // Xref-stream tail: trusted (entries may name compressed objects a scan cannot see).
        long p = tail.xrefOffset();
        if (p < 0 || p >= cur.length || !startsWith(cur, (int) p, "xref")) {
            return cur;
        }
        // Classic xref tail: rebuild only when its entries disagree with the objects found.
        Scan scan = scan(cur);
        Map<Integer, ObjRef> xref = parseClassicXref(cur, (int) p);
        if (xref != null && xrefMatches(xref, scan)) {
            return cur;
        }
        byte[] rebuilt = appendRebuiltXref(cur, scan);
        return rebuilt != null ? rebuilt : cur;
    }

    // ------------------------------------------------------------------ tail handling

    private static byte[] truncateAfterValidTail(byte[] in) {
        Tail tail = findLastValidTail(in);
        if (tail == null || tail.eofEnd() >= in.length) return in;
        return Arrays.copyOf(in, tail.eofEnd());
    }

    /** Last {@code startxref <off> %%EOF} whose offset really lands on xref / an object. */
    private static Tail findLastValidTail(byte[] b) {
        int eof = lastIndexOf(b, "%%EOF", b.length);
        while (eof >= 0) {
            int sx = lastIndexOf(b, "startxref", eof);
            if (sx < 0) return null;
            int i = skipWsAndComments(b, sx + 9);
            long value = 0;
            int digits = 0;
            boolean overflow = false;
            while (i < b.length && b[i] >= '0' && b[i] <= '9') {
                int d = b[i] - '0';
                if (value > (Long.MAX_VALUE - d) / 10) overflow = true;
                else value = value * 10 + d;
                i++;
                digits++;
            }
            // Only whitespace/comments may sit between the number and %%EOF. The %%EOF
            // marker itself starts with '%', so comment-skipping must stop at it.
            int j = skipToEofMarker(b, i);
            if (digits > 0 && !overflow && j == eof && value < b.length
                    && atXrefOrObj(b, (int) value)) {
                return new Tail(eofEnd(b, eof), value);
            }
            if (eof == 0) return null;
            eof = lastIndexOf(b, "%%EOF", eof);
        }
        return null;
    }

    /** Skip whitespace and non-%%EOF comments; stop at the %%EOF marker or other content. */
    private static int skipToEofMarker(byte[] b, int i) {
        while (i < b.length) {
            int c = b[i] & 0xFF;
            if (isWs(c)) {
                i++;
            } else if (c == '%' && !startsWith(b, i, "%%EOF")) {
                i = skipComment(b, i);
            } else {
                break;
            }
        }
        return i;
    }

    private static int eofEnd(byte[] b, int eofPos) {
        int end = eofPos + 5;
        if (end < b.length && b[end] == '\r') {
            end++;
            if (end < b.length && b[end] == '\n') end++;
        } else if (end < b.length && b[end] == '\n') {
            end++;
        }
        return end;
    }

    /**
     * Trim leading garbage only when it is beyond the header search window, or when the
     * {@code startxref} offset demonstrably ignores the prefix (points correctly once the
     * prefix is removed, and not before). Ambiguous files keep their bytes untouched.
     */
    private static boolean shouldTrimPrefix(byte[] b, int headerAt) {
        if (headerAt > HEADER_WINDOW) return true;
        long value = lastStartxrefValue(b);
        if (value < headerAt || value >= b.length) return false;
        return atXrefOrObj(b, (int) (value - headerAt)) && !atXrefOrObj(b, (int) value);
    }

    private static long lastStartxrefValue(byte[] b) {
        int sx = lastIndexOf(b, "startxref", b.length);
        if (sx < 0) return -1;
        int i = skipWsAndComments(b, sx + 9);
        long value = 0;
        int digits = 0;
        while (i < b.length && b[i] >= '0' && b[i] <= '9') {
            value = value * 10 + (b[i] - '0');
            if (value < 0) return -1;
            i++;
            digits++;
        }
        return digits > 0 ? value : -1;
    }

    private static boolean atXrefOrObj(byte[] b, int p) {
        if (p < 0 || p >= b.length) return false;
        if (startsWith(b, p, "xref")) {
            int after = p + 4;
            return after >= b.length || isWs(b[after]) || isDelim(b[after]);
        }
        return objectHeaderAt(b, p) != null;
    }

    /** {@code N G obj} at {@code p} (caps applied), or {@code null}. Offset is {@code p}. */
    private static ObjRef objectHeaderAt(byte[] b, int p) {
        int i = p;
        int numEnd = i;
        while (numEnd < b.length && isDigit(b[numEnd])) numEnd++;
        int num = parseCapped(b, i, numEnd, MAX_OBJECT_NUMBER_EXCLUSIVE);
        if (num <= 0) return null;
        i = skipWsAndComments(b, numEnd);
        int genEnd = i;
        while (genEnd < b.length && isDigit(b[genEnd])) genEnd++;
        int gen = parseCapped(b, i, genEnd, MAX_GENERATION_EXCLUSIVE);
        if (gen < 0) return null;
        i = skipWsAndComments(b, genEnd);
        if (!tokenAt(b, i, "obj")) return null;
        return new ObjRef(num, gen, p);
    }

    private static int parseCapped(byte[] b, int start, int end, int maxExclusive) {
        if (end <= start) return -1;
        long value = 0;
        for (int i = start; i < end; i++) {
            if (!isDigit(b[i])) return -1;
            value = value * 10 + (b[i] - '0');
            if (value >= maxExclusive) return -1;
        }
        return (int) value;
    }

    // ------------------------------------------------------------------ classic xref

    /** Parse a classic xref at {@code p} into num -> ref for in-use entries; null if malformed. */
    private static Map<Integer, ObjRef> parseClassicXref(byte[] b, int p) {
        Map<Integer, ObjRef> entries = new LinkedHashMap<>();
        int i = skipWsAndComments(b, p + 4);
        try {
            while (i < b.length && !tokenAt(b, i, "trailer")) {
                int[] first = readUint(b, i);
                if (first == null) return null;
                i = skipWsAndComments(b, first[1]);
                int[] count = readUint(b, i);
                if (count == null) return null;
                i = skipWsAndComments(b, count[1]);
                if (count[0] < 0 || count[0] > MAX_OBJECT_NUMBER_EXCLUSIVE) return null;
                for (int k = 0; k < count[0]; k++) {
                    int[] off = readUint(b, i);
                    if (off == null) return null;
                    i = skipWsAndComments(b, off[1]);
                    int[] gen = readUint(b, i);
                    if (gen == null) return null;
                    i = skipWsAndComments(b, gen[1]);
                    if (i >= b.length) return null;
                    char type = (char) (b[i] & 0xFF);
                    if (type != 'n' && type != 'f') return null;
                    i++;
                    // Entry lines are fixed-width; tolerate a trailing space before EOL.
                    if (type == 'n') {
                        entries.put(first[0] + k, new ObjRef(first[0] + k, gen[0], off[0]));
                    }
                    i = skipWsOnly(b, i);
                }
            }
        } catch (RuntimeException _) {
            return null;
        }
        return entries;
    }

    private static boolean xrefMatches(Map<Integer, ObjRef> xref, Scan scan) {
        if (xref.isEmpty() != scan.byNumGen().isEmpty()) return false;
        for (ObjRef ref : xref.values()) {
            ObjRef found = scan.byNumGen().get(key(ref.num(), ref.gen()));
            if (found == null || found.offset() != ref.offset()) return false;
        }
        // Every scanned latest-per-number object must be listed (compressed objects in
        // object streams are not scanned, so only uncompressed headers are compared).
        for (ObjRef ref : latestPerNumber(scan).values()) {
            ObjRef listed = xref.get(ref.num());
            if (listed == null || listed.offset() != ref.offset() || listed.gen() != ref.gen()) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------ rebuild

    private static byte[] appendRebuiltXref(byte[] b, Scan scan) {
        Map<Integer, ObjRef> latest = latestPerNumber(scan);
        if (latest.isEmpty()) return null;
        ObjRef root = findRoot(b, scan, latest);
        if (root == null) return null;

        int maxNum = 0;
        for (int num : latest.keySet()) maxNum = Math.max(maxNum, num);

        // Subsections over contiguous runs; object 0 is always the free head.
        List<Integer> nums = new ArrayList<>(latest.keySet());
        nums.sort(null);
        List<int[]> runs = new ArrayList<>(); // [start, count]
        int runStart = nums.get(0);
        int runCount = 1;
        int prev = nums.get(0);
        for (int idx = 1; idx < nums.size(); idx++) {
            int num = nums.get(idx);
            if (num == prev + 1) {
                runCount++;
            } else {
                runs.add(new int[] {runStart, runCount});
                runStart = num;
                runCount = 1;
            }
            prev = num;
        }
        runs.add(new int[] {runStart, runCount});

        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 1\n0000000000 65535 f \n");
        for (int[] run : runs) {
            xref.append(run[0]).append(' ').append(run[1]).append('\n');
            for (int num = run[0]; num < run[0] + run[1]; num++) {
                ObjRef ref = latest.get(num);
                appendEntry(xref, ref.offset(), ref.gen(), true);
            }
        }

        StringBuilder trailer = new StringBuilder();
        trailer.append("trailer\n<< /Size ").append(maxNum + 1L)
                .append(" /Root ").append(root.num()).append(' ').append(root.gen()).append(" R");
        String dict = scan.lastTrailerDict();
        boolean encryptKept = false;
        if (dict != null) {
            Matcher info = INFO_REF.matcher(dict);
            if (info.find()) {
                trailer.append(" /Info ").append(info.group(1)).append(' ')
                        .append(info.group(2)).append(" R");
            }
            Matcher enc = ENCRYPT_REF.matcher(dict);
            if (enc.find()) {
                int encNum = parseCapped(enc.group(1), MAX_OBJECT_NUMBER_EXCLUSIVE);
                ObjRef encRef = encNum > 0 ? latest.get(encNum) : null;
                if (encRef != null) {
                    trailer.append(" /Encrypt ").append(encRef.num()).append(' ')
                            .append(encRef.gen()).append(" R");
                    encryptKept = true;
                }
            }
            String id = extractIdArray(dict);
            if (id != null) trailer.append(" /ID ").append(id);
        }
        if (!encryptKept) {
            // No surviving trailer names the encryption dictionary (truncated
            // tail): fall back to the last scanned Standard-filter object,
            // mirroring PdfSalvage on the open route. Without it the rebuilt
            // file presents still-encrypted strings as plain text and qpdf
            // "repairs" it into usable garble instead of failing the
            // password check it cannot pass (PdfRepair has no password input).
            ObjRef encRef = findEncryptCandidate(b, latest);
            if (encRef != null) {
                trailer.append(" /Encrypt ").append(encRef.num()).append(' ')
                        .append(encRef.gen()).append(" R");
            }
        }
        trailer.append(" >>\n");

        String prefix = (b.length > 0 && b[b.length - 1] == '\n') ? "" : "\n";
        long xrefPos = (long) b.length + prefix.length();
        String tail = prefix + xref + trailer + "startxref\n" + xrefPos + "\n%%EOF\n";
        byte[] tailBytes = tail.getBytes(StandardCharsets.ISO_8859_1);
        byte[] out = Arrays.copyOf(b, b.length + tailBytes.length);
        System.arraycopy(tailBytes, 0, out, b.length, tailBytes.length);
        return out;
    }

    private static void appendEntry(StringBuilder sb, long offset, int gen, boolean inUse) {
        sb.append(String.format(Locale.ROOT, "%010d %05d %s \n", offset, gen, inUse ? "n" : "f"));
    }

    private static String extractIdArray(String dict) {
        int slash = dict.indexOf("/ID");
        if (slash < 0) return null;
        int open = dict.indexOf('[', slash + 3);
        if (open < 0) return null;
        int depth = 0;
        for (int i = open; i < dict.length(); i++) {
            char c = dict.charAt(i);
            if (c == '[') depth++;
            else if (c == ']' && --depth == 0) return dict.substring(open, i + 1);
        }
        return null;
    }

    /**
     * Last scanned {@code /Filter /Standard} dictionary object (by file
     * offset), or {@code null}. Writers emit the encryption dictionary among
     * the last objects, matching {@code PdfSalvage}'s fallback. Only used
     * when no surviving trailer names an encryption dictionary, so the
     * (rare) extra head scans run on the damaged path only.
     */
    private static ObjRef findEncryptCandidate(byte[] b, Map<Integer, ObjRef> latest) {
        List<ObjRef> byOffset = new ArrayList<>(latest.values());
        byOffset.sort((x, y) -> Long.compare(y.offset(), x.offset()));
        for (ObjRef ref : byOffset) {
            int from = (int) ref.offset();
            int to = Math.min(b.length, from + 65536);
            if (to <= from) continue;
            String head = new String(b, from, to - from, StandardCharsets.ISO_8859_1);
            if (STANDARD_FILTER.matcher(head).find()) return ref;
        }
        return null;
    }

    /**
     * True when the last classic trailer dictionary in {@code b} names an
     * encryption dictionary. {@code PdfRepair} uses the pair
     * (normalized names Encrypt, original does not) to suppress its
     * original-bytes fallback: that fallback would hand qpdf a file whose
     * still-encrypted strings look plain and come back "repaired" as garble.
     */
    static boolean trailerNamesEncrypt(byte[] b) {
        if (b == null) return false;
        int t = lastIndexOf(b, "trailer", b.length);
        if (t < 0) return false;
        String dict = extractDict(b, t + "trailer".length());
        return dict != null && ENCRYPT_REF.matcher(dict).find();
    }

    private static ObjRef findRoot(byte[] b, Scan scan, Map<Integer, ObjRef> latest) {
        String dict = scan.lastTrailerDict();
        if (dict != null) {
            Matcher m = ROOT_REF.matcher(dict);
            if (m.find()) {
                int num = parseCapped(m.group(1), MAX_OBJECT_NUMBER_EXCLUSIVE);
                int gen = parseCapped(m.group(2), MAX_GENERATION_EXCLUSIVE);
                if (num > 0 && gen >= 0) {
                    ObjRef listed = latest.get(num);
                    if (listed != null && listed.gen() == gen) return listed;
                    if (listed != null) return listed;
                }
            }
        }
        // Fall back to the first scanned /Type /Catalog object in file order.
        List<ObjRef> byOffset = new ArrayList<>(latest.values());
        byOffset.sort((x, y) -> Long.compare(x.offset(), y.offset()));
        for (ObjRef ref : byOffset) {
            int from = (int) ref.offset();
            int to = Math.min(b.length, from + 8192);
            String head = new String(b, from, to - from, StandardCharsets.ISO_8859_1);
            if (CATALOG_TYPE.matcher(head).find()) return ref;
        }
        return null;
    }

    private static int parseCapped(String s, int maxExclusive) {
        long value = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return -1;
            value = value * 10 + (c - '0');
            if (value >= maxExclusive) return -1;
        }
        return (int) value;
    }

    private static Map<Integer, ObjRef> latestPerNumber(Scan scan) {
        Map<Integer, ObjRef> latest = new TreeMap<>();
        for (ObjRef ref : scan.byNumGen().values()) {
            ObjRef cur = latest.get(ref.num());
            if (cur == null || ref.offset() > cur.offset()) latest.put(ref.num(), ref);
        }
        return latest;
    }

    private static long key(int num, int gen) {
        return ((long) num << 32) | (gen & 0xFFFF_FFFFL);
    }

    // ------------------------------------------------------------------ token scan

    /**
     * Single-pass token scan recording genuine {@code N G obj} headers. Stream data,
     * literal/hex strings and comments are opaque and skipped, so look-alike headers
     * inside them never register.
     */
    private static Scan scan(byte[] b) {
        Map<Long, ObjRef> byNumGen = new LinkedHashMap<>();
        String lastTrailer = null;
        int n = b.length;
        int i = 0;
        while (i < n) {
            int c = b[i] & 0xFF;
            if (isWs(c)) {
                i++;
            } else if (c == '%') {
                i = skipComment(b, i);
            } else if (c == '(') {
                i = skipLiteralString(b, i);
            } else if (c == '<') {
                if (i + 1 < n && b[i + 1] == '<') {
                    i += 2;
                } else {
                    i = skipHexString(b, i);
                }
            } else if (c == '/') {
                i = readTokenEnd(b, i + 1);
            } else if (isDelim(c)) {
                i++;
            } else {
                int start = i;
                int end = readTokenEnd(b, i);
                if (end == start) {
                    i++;
                    continue;
                }
                if (tokenEquals(b, start, end, "stream")) {
                    int dataStart = afterStreamKeyword(b, end);
                    int after = dataStart < 0 ? n : skipStreamData(b, dataStart);
                    i = Math.max(after, end);
                } else if (tokenEquals(b, start, end, "trailer")) {
                    String dict = extractDict(b, end);
                    if (dict != null && dict.contains("/Root")) lastTrailer = dict;
                    i = end;
                } else if (isDigit(b[start])) {
                    ObjRef ref = objectHeaderAt(b, start);
                    if (ref != null) byNumGen.put(key(ref.num(), ref.gen()), ref);
                    i = end;
                } else {
                    i = end;
                }
            }
        }
        return new Scan(byNumGen, lastTrailer);
    }

    /** Offset just after {@code stream} plus its single EOL, or -1 when at EOF. */
    private static int afterStreamKeyword(byte[] b, int tokenEnd) {
        int i = tokenEnd;
        if (i >= b.length) return -1;
        if (b[i] == '\r') {
            i++;
            if (i < b.length && b[i] == '\n') i++;
        } else if (b[i] == '\n') {
            i++;
        }
        return i;
    }

    /**
     * Skip stream payload: accept an {@code endstream} candidate only when a standalone
     * {@code endobj} follows it, so a look-alike inside compressed data cannot end the
     * stream early and expose the rest of the payload to the header scan.
     */
    private static int skipStreamData(byte[] b, int dataStart) {
        int from = dataStart;
        while (true) {
            int hit = indexOf(b, "endstream", from);
            if (hit < 0) return b.length;
            int before = hit - 1;
            boolean boundedBefore = hit == dataStart || (before >= 0 && (isWs(b[before]) || isDelim(b[before])));
            int after = hit + 9;
            int j = boundedBefore ? skipWsAndComments(b, after) : -1;
            if (j >= 0 && tokenAt(b, j, "endobj")) {
                return after;
            }
            from = hit + 9;
        }
    }

    private static String extractDict(byte[] b, int fromTokenEnd) {
        int i = skipWsAndComments(b, fromTokenEnd);
        if (i + 1 >= b.length || b[i] != '<' || b[i + 1] != '<') return null;
        int limit = Math.min(b.length, i + TRAILER_DICT_CAP);
        int depth = 0;
        int j = i;
        while (j < limit) {
            int c = b[j] & 0xFF;
            if (c == '%') {
                j = skipComment(b, j);
            } else if (c == '(') {
                j = skipLiteralString(b, j);
            } else if (c == '<' && j + 1 < limit && b[j + 1] == '<') {
                depth++;
                j += 2;
            } else if (c == '>' && j + 1 < limit && b[j + 1] == '>') {
                depth--;
                j += 2;
                if (depth == 0) {
                    return new String(b, i, j - i, StandardCharsets.ISO_8859_1);
                }
            } else if (c == '<') {
                j = skipHexString(b, j);
            } else {
                j++;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ lexical helpers

    private static boolean isDigit(int c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isWs(int c) {
        return c == 0 || c == 9 || c == 10 || c == 12 || c == 13 || c == 32;
    }

    private static boolean isDelim(int c) {
        return c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']'
                || c == '{' || c == '}' || c == '/' || c == '%';
    }

    private static int skipComment(byte[] b, int i) {
        while (i < b.length && b[i] != '\n' && b[i] != '\r') i++;
        return i;
    }

    private static int skipWsOnly(byte[] b, int i) {
        while (i < b.length && isWs(b[i])) i++;
        return i;
    }

    private static int skipWsAndComments(byte[] b, int i) {
        while (i < b.length) {
            int c = b[i] & 0xFF;
            if (isWs(c)) {
                i++;
            } else if (c == '%') {
                i = skipComment(b, i);
            } else {
                break;
            }
        }
        return i;
    }

    private static int skipLiteralString(byte[] b, int i) {
        int depth = 0;
        while (i < b.length) {
            int c = b[i] & 0xFF;
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i + 1;
            i++;
        }
        return b.length;
    }

    private static int skipHexString(byte[] b, int i) {
        i++;
        while (i < b.length && b[i] != '>') i++;
        return Math.min(i + 1, b.length);
    }

    private static int readTokenEnd(byte[] b, int i) {
        while (i < b.length) {
            int c = b[i] & 0xFF;
            if (isWs(c) || isDelim(c)) break;
            i++;
        }
        return i;
    }

    private static boolean tokenEquals(byte[] b, int start, int end, String word) {
        if (end - start != word.length()) return false;
        for (int k = 0; k < word.length(); k++) {
            if (b[start + k] != (byte) word.charAt(k)) return false;
        }
        return true;
    }

    /** Bare keyword {@code word} at {@code i} (token-bounded on the right). */
    private static boolean tokenAt(byte[] b, int i, String word) {
        if (i < 0 || i + word.length() > b.length) return false;
        int end = i + word.length();
        if (end < b.length) {
            int c = b[end] & 0xFF;
            if (!isWs(c) && !isDelim(c)) return false;
        }
        return tokenEquals(b, i, end, word);
    }

    /** {value, endIndex} for an unsigned integer token at {@code i}, or null. */
    private static int[] readUint(byte[] b, int i) {
        if (i < 0 || i >= b.length || !isDigit(b[i])) return null;
        int j = i;
        long value = 0;
        while (j < b.length && isDigit(b[j])) {
            value = value * 10 + (b[j] - '0');
            if (value > Integer.MAX_VALUE) return null;
            j++;
        }
        return new int[] {(int) value, j};
    }

    private static boolean startsWith(byte[] b, int offset, String word) {
        if (offset < 0 || offset + word.length() > b.length) return false;
        for (int k = 0; k < word.length(); k++) {
            if (b[offset + k] != (byte) word.charAt(k)) return false;
        }
        return true;
    }

    private static int indexOf(byte[] b, String needle, int from) {
        int max = b.length - needle.length();
        outer:
        for (int i = Math.max(0, from); i <= max; i++) {
            for (int k = 0; k < needle.length(); k++) {
                if (b[i + k] != (byte) needle.charAt(k)) continue outer;
            }
            return i;
        }
        return -1;
    }

    private static int lastIndexOf(byte[] b, String needle, int fromExclusiveBound) {
        int max = Math.min(b.length - needle.length(), fromExclusiveBound - 1);
        // fromExclusiveBound is the exclusive upper bound for the match end region start:
        // callers pass a position the needle must start before (the %%EOF position).
        for (int i = max; i >= 0; i--) {
            boolean ok = true;
            for (int k = 0; k < needle.length(); k++) {
                if (b[i + k] != (byte) needle.charAt(k)) {
                    ok = false;
                    break;
                }
            }
            if (ok) return i;
        }
        return -1;
    }
}
