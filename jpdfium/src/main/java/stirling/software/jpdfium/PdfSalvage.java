package stirling.software.jpdfium;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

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
 * <p>rp01 extension: when the catalog is lost or corrupt, or exists only inside
 * an object stream, recovery proceeds further. Object streams
 * ({@code /Type /ObjStm}, FlateDecode) are unpacked and their members re-emitted
 * as plain objects, because a synthesised classic xref table cannot reference
 * compressed objects. If no usable catalog survives, a catalog is synthesised
 * pointing at a surviving {@code /Type /Pages} root; if no page-tree root
 * survives either, a flat {@code /Pages} node is synthesised from the orphan
 * {@code /Type /Page} objects (carrying over inherited {@code /MediaBox},
 * {@code /CropBox}, {@code /Resources} and {@code /Rotate} entries from any dead
 * pages node, and re-pointing page {@code /Parent} entries at the new root when
 * the root number had to be freshly allocated).
 *
 * <p>This is only ever tried after a normal open has already failed (or opened
 * with zero pages), and callers rethrow the original failure when the rebuilt
 * bytes do not open either, so salvage can never turn a readable document into a
 * different one.
 */
final class PdfSalvage {

    /** Salvage materialises the whole document on the heap; refuse absurd inputs. */
    static final long MAX_SALVAGE_BYTES = 256L << 20;

    private static final long MAX_DECODED_OBJSTM_BYTES = 64L << 20;
    private static final long MAX_APPENDED_BYTES = 256L << 20;
    private static final int MAX_OBJSTM_MEMBERS = 100_000;
    private static final int MAX_OBJECT_NUMBER = 8_000_000;

    private static final Pattern OBJECT_HEADER = Pattern.compile("(\\d+)\\s+(\\d+)\\s+obj\\b");
    private static final Pattern CATALOG_TYPE = Pattern.compile("/Type\\s*/Catalog(?![A-Za-z])");
    private static final Pattern PAGES_TYPE = Pattern.compile("/Type\\s*/Pages(?![A-Za-z])");
    private static final Pattern PAGE_TYPE = Pattern.compile("/Type\\s*/Page(?![A-Za-z])");
    private static final Pattern OBJSTM_TYPE = Pattern.compile("/Type\\s*/ObjStm(?![A-Za-z])");
    private static final Pattern STANDARD_FILTER = Pattern.compile("/Filter\\s*/Standard(?![A-Za-z0-9])");
    private static final Pattern TRAILER_REF =
            Pattern.compile("/(Encrypt|Info)\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern TRAILER_ID =
            Pattern.compile("/ID\\s*\\[\\s*<([0-9A-Fa-f\\s]+)>\\s*<([0-9A-Fa-f\\s]+)>\\s*\\]");
    private static final Pattern REF_PATTERN = Pattern.compile("(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern PARENT_REF = Pattern.compile("/Parent\\s+\\d+\\s+\\d+\\s+R");
    private static final Pattern INT_TOKEN = Pattern.compile("\\d+");
    private static final byte[] HEADER =
            "%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1);

    private PdfSalvage() {}

    private record ObjRef(int number, int generation, int offset) {}

    /** One revision of an indirect object: either a plain object in the file or an ObjStm member. */
    private static final class Candidate {
        final int number;
        final int generation;
        /** Byte offset in the original file (plain) or of the containing ObjStm (member); later wins. */
        final int position;
        /** Discovery order, tie-break for members sharing an ObjStm position. */
        final int seq;
        /** Dictionary/body text (for stream objects: the dictionary before {@code stream}). */
        final String text;
        final boolean fromObjStm;
        /** Rebuilt-file offset for plain objects; -1 for members (appended later). */
        final int plainOffset;

        Candidate(int number, int generation, int position, int seq, String text,
                boolean fromObjStm, int plainOffset) {
            this.number = number;
            this.generation = generation;
            this.position = position;
            this.seq = seq;
            this.text = text;
            this.fromObjStm = fromObjStm;
            this.plainOffset = plainOffset;
        }
    }

    /** A plain {@code /Type /ObjStm} object scheduled for unpacking. */
    private record ObjStmOccurrence(int number, int generation, int start, String dict,
            int streamDataStart, int streamDataEnd) {}

    /**
     * Returns rebuilt bytes with a synthesised xref section and trailer, or
     * {@code null} when no catalog (or page) can be located or synthesised.
     * Never throws: any parse failure is a {@code null} (caller rethrows the
     * original open failure).
     */
    static byte[] rebuild(byte[] data) {
        try {
            return rebuildInner(data);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static byte[] rebuildInner(byte[] data) {
        if (data == null || data.length < 8) {
            return null;
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);
        byte[] prefix = text.contains("%PDF-") ? new byte[0] : HEADER;
        int shift = prefix.length;
        int seq = 0;

        Map<Integer, Candidate> winners = new LinkedHashMap<>();
        List<ObjStmOccurrence> objStms = new ArrayList<>();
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
            int headEnd = Math.min(dictEnd, bodyStart + 65536);
            String head = text.substring(bodyStart, headEnd);
            Candidate candidate = new Candidate(number, generation, matcher.start(), seq++,
                    head, false, shift + matcher.start());
            winners.put(number, candidate);
            if (STANDARD_FILTER.matcher(head).find()) {
                encryptCandidate = new ObjRef(number, generation, shift + matcher.start());
            }
            if (streamKw != -1) {
                int endstream = text.indexOf("endstream", streamKw);
                int streamEnd = endstream == -1 ? bodyEnd : endstream;
                if (OBJSTM_TYPE.matcher(head).find()) {
                    int[] range = streamDataRange(text, data, head, streamKw, streamEnd);
                    if (range != null) {
                        objStms.add(new ObjStmOccurrence(number, generation, matcher.start(),
                                head, range[0], range[1]));
                    }
                }
                skipUntil = endstream == -1 ? bodyEnd : endstream + "endstream".length();
            }
        }
        if (winners.isEmpty()) {
            return null;
        }

        // Unpack object streams; a member competes with plain revisions by position.
        for (ObjStmOccurrence occurrence : objStms) {
            seq = unpackObjStm(data, occurrence, winners, seq);
            if (seq < 0) {
                return null;
            }
        }

        Candidate catalog = lastMatching(winners, CATALOG_TYPE);
        List<Candidate> pagesRoots = allMatching(winners, PAGES_TYPE);
        List<Candidate> pageObjects = orderedPages(winners, pagesRoots);

        // Decide the page-tree root and catalog for the rebuilt trailer.
        int rootNumber;
        int rootGeneration;
        Candidate usableRoot = null;
        if (catalog != null) {
            Integer pagesRef = refValue(catalog.text, "/Pages");
            if (pagesRef != null) {
                Candidate target = winners.get(pagesRef);
                if (target != null && PAGES_TYPE.matcher(target.text).find()
                        && kidsResolve(target, winners)) {
                    usableRoot = target;
                }
            }
        }
        if (usableRoot == null) {
            for (Candidate root : pagesRoots) {
                if (kidsResolve(root, winners)) {
                    usableRoot = root;
                    break;
                }
            }
        }

        int max = 0;
        for (Integer number : winners.keySet()) {
            max = Math.max(max, number);
        }

        StringBuilder appended = new StringBuilder();
        Map<Integer, Integer> appendedOffsets = new LinkedHashMap<>();
        int baseLen = shift + data.length + (data.length > 0 && data[data.length - 1] == '\n' ? 0 : 1);
        boolean patchParents = false;
        int synthPagesNumber = -1;

        if (usableRoot != null) {
            rootNumber = usableRoot.number;
            rootGeneration = usableRoot.generation;
            if (catalog == null) {
                int catalogNumber = ++max;
                appendObject(appended, appendedOffsets, baseLen, catalogNumber, 0,
                        "<< /Type /Catalog /Pages " + rootNumber + ' ' + rootGeneration + " R >>");
                rootNumber = catalogNumber;
                rootGeneration = 0;
            } else {
                Integer catalogPagesRef = refValue(catalog.text, "/Pages");
                if (catalogPagesRef == null || catalogPagesRef != usableRoot.number) {
                    // The surviving catalog points at a lost/wrong page tree;
                    // append a revised catalog naming the usable root instead.
                    appendObject(appended, appendedOffsets, baseLen, catalog.number,
                            catalog.generation,
                            "<< /Type /Catalog /Pages " + usableRoot.number + ' '
                                    + usableRoot.generation + " R >>");
                }
            }
        } else {
            if (pageObjects.isEmpty()) {
                return null;
            }
            // Synthesise a flat /Pages node from the orphan page objects.
            Candidate deadRoot = catalog != null
                    ? winners.get(expectedPagesRef(catalog))
                    : null;
            if (deadRoot != null && PAGES_TYPE.matcher(deadRoot.text).find()) {
                synthPagesNumber = deadRoot.number;
            } else {
                for (Candidate root : pagesRoots) {
                    synthPagesNumber = root.number;
                    break;
                }
            }
            patchParents = synthPagesNumber < 0;
            if (patchParents) {
                synthPagesNumber = ++max;
            }
            StringBuilder kids = new StringBuilder();
            for (Candidate page : pageObjects) {
                kids.append(page.number).append(' ').append(page.generation).append(" R ");
            }
            StringBuilder pagesDict = new StringBuilder("<< /Type /Pages /Kids [")
                    .append(kids).append("] /Count ").append(pageObjects.size());
            appendInherited(pagesDict, pagesRoots, deadRoot);
            pagesDict.append(" >>");
            int synthGen = patchParents ? 0 : winners.get(synthPagesNumber).generation;
            appendObject(appended, appendedOffsets, baseLen, synthPagesNumber, synthGen,
                    pagesDict.toString());

            if (catalog != null) {
                rootNumber = catalog.number;
                rootGeneration = catalog.generation;
                appendObject(appended, appendedOffsets, baseLen, rootNumber, rootGeneration,
                        "<< /Type /Catalog /Pages " + synthPagesNumber + ' ' + synthGen + " R >>");
            } else {
                rootNumber = ++max;
                rootGeneration = 0;
                appendObject(appended, appendedOffsets, baseLen, rootNumber, 0,
                        "<< /Type /Catalog /Pages " + synthPagesNumber + ' ' + synthGen + " R >>");
            }
        }
        if (catalog != null && usableRoot != null) {
            rootNumber = catalog.number;
            rootGeneration = catalog.generation;
        }

        // Re-emit ObjStm winners (and parent-patched plain pages) as plain objects.
        // They must land after any synthesised objects above? No: xref offsets are
        // recorded per object, order in the file does not matter to the reader.
        List<Candidate> toAppend = new ArrayList<>();
        for (Candidate winner : winners.values()) {
            if (winner.fromObjStm) {
                toAppend.add(winner);
            } else if (patchParents && isPage(winner)) {
                toAppend.add(winner);
            }
        }
        toAppend.sort(Comparator.comparingInt(c -> c.seq));
        for (Candidate winner : toAppend) {
            if (appendedOffsets.containsKey(winner.number)) {
                // A synthesised revision (catalog / flat Pages) already appended
                // for this number wins over the recovered original body.
                continue;
            }
            String body = winner.text;
            if (patchParents && isPage(winner)) {
                body = withParent(body, synthPagesNumber);
            }
            if (body == null || body.isBlank()) {
                continue;
            }
            appendObject(appended, appendedOffsets, baseLen, winner.number,
                    winner.generation, body.trim());
            if (appended.length() > MAX_APPENDED_BYTES) {
                return null;
            }
        }

        StringBuilder trailer = new StringBuilder();
        trailer.append("<< /Size ").append(max + 1)
                .append(" /Root ").append(rootNumber).append(' ').append(rootGeneration).append(" R");
        if (!appendTrailerRef(text, winners, "Encrypt", trailer) && encryptCandidate != null
                && winners.containsKey(encryptCandidate.number())
                && winners.get(encryptCandidate.number()).plainOffset == encryptCandidate.offset()) {
            // No surviving trailer names the encryption dictionary (for example the
            // file was truncated before its xref section): writers emit that
            // dictionary among the last objects, so the last Standard-filter
            // dictionary the scan saw is the one to name. Without it the rebuilt
            // file would open as plain text over still-encrypted strings.
            trailer.append(" /Encrypt ").append(encryptCandidate.number())
                    .append(' ').append(encryptCandidate.generation()).append(" R");
        }
        appendTrailerRef(text, winners, "Info", trailer);
        String[] idParts = lastId(text);
        if (idParts != null) {
            trailer.append(" /ID [<").append(idParts[0]).append("><").append(idParts[1]).append(">]");
        }
        trailer.append(" >>");

        Map<Integer, ObjRef> finalOffsets = new LinkedHashMap<>();
        for (Candidate winner : winners.values()) {
            if (!winner.fromObjStm) {
                finalOffsets.put(winner.number,
                        new ObjRef(winner.number, winner.generation, winner.plainOffset));
            }
        }
        for (Map.Entry<Integer, Integer> entry : appendedOffsets.entrySet()) {
            Candidate winner = winners.get(entry.getKey());
            int gen = appendedOffsetsGen(entry.getKey(), winners, max, rootNumber, rootGeneration,
                    synthPagesNumber);
            finalOffsets.put(entry.getKey(), new ObjRef(entry.getKey(), gen, entry.getValue()));
        }

        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 ").append(max + 1).append('\n');
        xref.append("0000000000 65535 f \n");
        for (int n = 1; n <= max; n++) {
            ObjRef ref = finalOffsets.get(n);
            if (ref == null) {
                xref.append("0000000000 65535 f \n");
            } else {
                xref.append(String.format("%010d %05d n \n", ref.offset(), ref.generation()));
            }
        }
        xref.append("trailer\n").append(trailer).append('\n');

        byte[] appendedBytes = appended.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] xrefBytes = xref.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] result = new byte[prefix.length + data.length
                + (data.length > 0 && data[data.length - 1] == '\n' ? 0 : 1)
                + appendedBytes.length + xrefBytes.length + 64];
        System.arraycopy(prefix, 0, result, 0, prefix.length);
        System.arraycopy(data, 0, result, prefix.length, data.length);
        int at = prefix.length + data.length;
        if (at > 0 && result[at - 1] != '\n') {
            result[at++] = '\n';
        }
        System.arraycopy(appendedBytes, 0, result, at, appendedBytes.length);
        at += appendedBytes.length;
        int xrefOffset = at;
        System.arraycopy(xrefBytes, 0, result, at, xrefBytes.length);
        at += xrefBytes.length;
        byte[] tail = ("startxref\n" + xrefOffset + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(tail, 0, result, at, tail.length);
        at += tail.length;
        byte[] trimmed = new byte[at];
        System.arraycopy(result, 0, trimmed, 0, at);
        return trimmed;
    }

    private static int appendedOffsetsGen(int number, Map<Integer, Candidate> winners, int max,
            int rootNumber, int rootGeneration, int synthPagesNumber) {
        if (number == rootNumber && !winners.containsKey(number)) {
            return rootGeneration;
        }
        Candidate winner = winners.get(number);
        if (winner != null) {
            return winner.generation;
        }
        if (number == synthPagesNumber) {
            return 0;
        }
        return 0;
    }

    private static int expectedPagesRef(Candidate catalog) {
        Integer ref = catalog == null ? null : refValue(catalog.text, "/Pages");
        return ref == null ? -1 : ref;
    }

    private static boolean isPage(Candidate candidate) {
        return PAGE_TYPE.matcher(candidate.text).find();
    }

    private static void appendObject(StringBuilder appended, Map<Integer, Integer> offsets,
            int baseLen, int number, int generation, String body) {
        offsets.put(number, baseLen + appended.length());
        appended.append(number).append(' ').append(generation).append(" obj\n")
                .append(body).append("\nendobj\n");
    }

    private static Candidate lastMatching(Map<Integer, Candidate> winners, Pattern type) {
        Candidate found = null;
        for (Candidate candidate : winners.values()) {
            if (type.matcher(candidate.text).find()
                    && (found == null || candidate.position > found.position
                        || (candidate.position == found.position && candidate.seq > found.seq))) {
                found = candidate;
            }
        }
        return found;
    }

    private static List<Candidate> allMatching(Map<Integer, Candidate> winners, Pattern type) {
        List<Candidate> found = new ArrayList<>();
        for (Candidate candidate : winners.values()) {
            if (type.matcher(candidate.text).find()) {
                found.add(candidate);
            }
        }
        found.sort(Comparator.comparingInt((Candidate c) -> c.position).thenComparingInt(c -> c.seq));
        return found;
    }

    /** Page winners ordered by a surviving /Kids array first, then by discovery order. */
    private static List<Candidate> orderedPages(Map<Integer, Candidate> winners,
            List<Candidate> pagesRoots) {
        List<Candidate> pages = allMatching(winners, PAGE_TYPE);
        List<Candidate> ordered = new ArrayList<>();
        for (Candidate root : pagesRoots) {
            for (Integer kid : kidNumbers(root, winners)) {
                Candidate kidCandidate = winners.get(kid);
                if (kidCandidate != null && isPage(kidCandidate) && !ordered.contains(kidCandidate)) {
                    ordered.add(kidCandidate);
                }
            }
        }
        for (Candidate page : pages) {
            if (!ordered.contains(page)) {
                ordered.add(page);
            }
        }
        return ordered;
    }

    private static boolean kidsResolve(Candidate root, Map<Integer, Candidate> winners) {
        for (Integer kid : kidNumbers(root, winners)) {
            Candidate kidCandidate = winners.get(kid);
            if (kidCandidate != null && (isPage(kidCandidate)
                    || PAGES_TYPE.matcher(kidCandidate.text).find())) {
                return true;
            }
        }
        return false;
    }

    /** Object numbers from a {@code /Kids [...]} array (inline or via an indirect array object). */
    private static List<Integer> kidNumbers(Candidate root, Map<Integer, Candidate> winners) {
        String array = valueAfter(root.text, "/Kids");
        if (array == null) {
            return List.of();
        }
        if (array.strip().startsWith("[")) {
            return refsIn(array);
        }
        Integer ref = null;
        Matcher refMatcher = REF_PATTERN.matcher(array.strip());
        if (refMatcher.find()) {
            try {
                ref = Integer.parseInt(refMatcher.group(1));
            } catch (NumberFormatException ignored) {
                return List.of();
            }
        }
        if (ref == null) {
            return List.of();
        }
        Candidate kidsObject = winners.get(ref);
        return kidsObject == null ? List.of() : refsIn(kidsObject.text);
    }

    private static List<Integer> refsIn(String text) {
        List<Integer> refs = new ArrayList<>();
        Matcher matcher = REF_PATTERN.matcher(text);
        while (matcher.find()) {
            try {
                int number = Integer.parseInt(matcher.group(1));
                if (number > 0 && number < MAX_OBJECT_NUMBER) {
                    refs.add(number);
                }
            } catch (NumberFormatException ignored) {
                // Skip bogus references in a damaged Kids array.
            }
        }
        return refs;
    }

    /** First indirect-reference target after {@code key}, or {@code null}. */
    private static Integer refValue(String text, String key) {
        String value = valueAfter(text, key);
        if (value == null) {
            return null;
        }
        Matcher matcher = REF_PATTERN.matcher(value.strip());
        if (!matcher.find()) {
            return null;
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /** Raw value text following {@code key} (balanced array/dict, reference, or bare token). */
    private static String valueAfter(String text, String key) {
        int at = text.indexOf(key);
        if (at == -1) {
            return null;
        }
        int i = at + key.length();
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        if (i >= text.length()) {
            return null;
        }
        char c = text.charAt(i);
        if (c == '[') {
            int end = balancedEnd(text, i, '[', ']');
            return end == -1 ? null : text.substring(i, end + 1);
        }
        if (c == '<' && i + 1 < text.length() && text.charAt(i + 1) == '<') {
            int end = balancedEnd(text, i, '<', '>');
            return end == -1 ? null : text.substring(i, end + 1);
        }
        int end = i;
        if (c == '/') {
            end++;
        }
        while (end < text.length() && !Character.isWhitespace(text.charAt(end))
                && text.charAt(end) != '/' && text.charAt(end) != '<' && text.charAt(end) != '>') {
            end++;
        }
        // An indirect reference is three tokens ("N G R"); capture all of it,
        // but only when the third token really is the R keyword.
        if (c >= '0' && c <= '9') {
            int j = end;
            while (j < text.length() && Character.isWhitespace(text.charAt(j))) {
                j++;
            }
            int genEnd = j;
            while (genEnd < text.length() && Character.isDigit(text.charAt(genEnd))) {
                genEnd++;
            }
            if (genEnd > j) {
                int k = genEnd;
                while (k < text.length() && Character.isWhitespace(text.charAt(k))) {
                    k++;
                }
                if (k < text.length() && text.charAt(k) == 'R'
                        && (k + 1 >= text.length() || !Character.isLetterOrDigit(text.charAt(k + 1)))) {
                    end = k + 1;
                }
            }
        }
        return text.substring(i, end);
    }

    private static int balancedEnd(String text, int start, char open, char close) {
        int depth = 0;
        boolean inString = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == ')') {
                    inString = false;
                }
                continue;
            }
            if (c == '(') {
                inString = true;
            } else if (c == open) {
                depth++;
            } else if (c == close) {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Copy inheritable entries from a dead pages node onto the synthesised one. */
    private static void appendInherited(StringBuilder pagesDict, List<Candidate> pagesRoots,
            Candidate deadRoot) {
        Candidate donor = deadRoot != null && PAGES_TYPE.matcher(deadRoot.text).find()
                ? deadRoot : null;
        if (donor == null) {
            for (Candidate root : pagesRoots) {
                donor = root;
                break;
            }
        }
        if (donor == null) {
            return;
        }
        for (String key : List.of("/MediaBox", "/CropBox", "/Resources", "/Rotate")) {
            String value = valueAfter(donor.text, key);
            if (value != null && !value.isBlank()) {
                pagesDict.append(' ').append(key).append(' ').append(value.strip());
            }
        }
    }

    private static String withParent(String body, int pagesNumber) {
        String patched = PARENT_REF.matcher(body)
                .replaceFirst(Matcher.quoteReplacement("/Parent " + pagesNumber + " 0 R"));
        if (!patched.equals(body)) {
            return patched;
        }
        int dictEnd = body.lastIndexOf(">>");
        if (dictEnd == -1) {
            return body;
        }
        return body.substring(0, dictEnd) + "/Parent " + pagesNumber + " 0 R "
                + body.substring(dictEnd);
    }

    /**
     * Unpacks one object stream into {@code winners}; returns the next sequence
     * number, or -1 on a fatal overflow. Undecodable streams are skipped.
     */
    private static int unpackObjStm(byte[] data, ObjStmOccurrence occurrence,
            Map<Integer, Candidate> winners, int seq) {
        String dict = occurrence.dict();
        Integer count = intValue(dict, "/N");
        Integer first = intValue(dict, "/First");
        if (count == null || first == null || count <= 0 || count > MAX_OBJSTM_MEMBERS || first < 0) {
            return seq;
        }
        if (dict.contains("/Predictor")) {
            return seq;
        }
        byte[] compressed = new byte[Math.max(0, occurrence.streamDataEnd() - occurrence.streamDataStart())];
        if (compressed.length == 0) {
            return seq;
        }
        System.arraycopy(data, occurrence.streamDataStart(), compressed, 0, compressed.length);
        byte[] decoded = decodeObjStm(dict, compressed);
        if (decoded == null || first > decoded.length) {
            return seq;
        }
        String body = new String(decoded, StandardCharsets.ISO_8859_1);
        List<Integer> headerInts = new ArrayList<>();
        Matcher tokenMatcher = INT_TOKEN.matcher(body.substring(0, first));
        while (tokenMatcher.find() && headerInts.size() < 2 * count) {
            try {
                headerInts.add(Integer.parseInt(tokenMatcher.group()));
            } catch (NumberFormatException ignored) {
                return seq;
            }
        }
        if (headerInts.size() < 2 * count) {
            return seq;
        }
        for (int i = 0; i < count; i++) {
            int number = headerInts.get(2 * i);
            int offset = headerInts.get(2 * i + 1);
            if (number <= 0 || number >= MAX_OBJECT_NUMBER || offset < 0
                    || first + offset > body.length()) {
                continue;
            }
            int start = first + offset;
            int end = i + 1 < count
                    ? first + headerInts.get(2 * i + 3)
                    : body.length();
            if (end < start || end > body.length()) {
                continue;
            }
            String member = body.substring(start, end).strip();
            if (member.isEmpty()) {
                continue;
            }
            Candidate memberCandidate = new Candidate(number, 0, occurrence.start(), seq++,
                    member, true, -1);
            Candidate existing = winners.get(number);
            if (existing == null || memberCandidate.position > existing.position
                    || (memberCandidate.position == existing.position && existing.fromObjStm)) {
                winners.put(number, memberCandidate);
            }
        }
        return seq;
    }

    private static byte[] decodeObjStm(String dict, byte[] compressed) {
        String filter = valueAfter(dict, "/Filter");
        boolean flate = false;
        boolean other = false;
        if (filter != null) {
            Matcher names = Pattern.compile("/([A-Za-z0-9]+)").matcher(filter);
            while (names.find()) {
                String name = names.group(1);
                if (name.equals("FlateDecode") || name.equals("Fl")) {
                    flate = true;
                } else {
                    other = true;
                }
            }
        }
        if (other) {
            return null;
        }
        if (!flate) {
            return compressed;
        }
        byte[] inflated = inflate(compressed, false);
        return inflated != null ? inflated : inflate(compressed, true);
    }

    private static byte[] inflate(byte[] data, boolean nowrap) {
        Inflater inflater = nowrap ? new Inflater(true) : new Inflater();
        try (InflaterInputStream in = new InflaterInputStream(
                new ByteArrayInputStream(data), inflater)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_DECODED_OBJSTM_BYTES) {
                    return null;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (IOException | RuntimeException ignored) {
            return null;
        }
    }

    private static Integer intValue(String text, String key) {
        String value = valueAfter(text, key);
        if (value == null) {
            return null;
        }
        try {
            return Integer.parseInt(value.strip());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static int[] streamDataRange(String text, byte[] data, String dict, int streamKw,
            int streamEndLimit) {
        int kw = text.indexOf("stream", streamKw);
        if (kw == -1) {
            return null;
        }
        int start = kw + "stream".length();
        // streamKeyword found the word at a line start; skip one EOL after it.
        if (start < text.length() && text.charAt(start) == '\r') {
            start++;
        }
        if (start < text.length() && text.charAt(start) == '\n') {
            start++;
        }
        int end = streamEndLimit;
        Integer length = intValue(dict, "/Length");
        if (length != null && length >= 0 && start + (long) length <= data.length) {
            end = start + length;
        } else {
            while (end > start && (text.charAt(end - 1) == '\n' || text.charAt(end - 1) == '\r')) {
                end--;
            }
        }
        return start <= end ? new int[] {start, end} : null;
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
            if (after < text.length()) {
                char next = text.charAt(after);
                if (next == '\n' || next == '\r') {
                    return at;
                }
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

    private static boolean appendTrailerRef(String text, Map<Integer, Candidate> winners,
            String name, StringBuilder trailer) {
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
                Candidate candidate = winners.get(number);
                if (candidate != null) {
                    found = " /" + name + " " + number + " " + candidate.generation + " R";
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
