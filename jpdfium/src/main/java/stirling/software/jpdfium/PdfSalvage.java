package stirling.software.jpdfium;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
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
        // Refuse before any whole-document String/copy work, on every route:
        // the Path/stream callers already gate on MAX_SALVAGE_BYTES, but the
        // byte[]/ByteBuffer open routes reach this method with the caller's
        // array unbounded (the reader may legitimately hold a large array
        // the native parser rejects; salvage would multiply it ~3x).
        if (data == null || data.length < 8 || data.length > MAX_SALVAGE_BYTES) {
            return null;
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);
        byte[] prefix = text.contains("%PDF-") ? new byte[0] : HEADER;
        int shift = prefix.length;

        Map<Integer, ObjRef> objects = new LinkedHashMap<>();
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
            }
            if (STANDARD_FILTER.matcher(head).find()) {
                encryptCandidate = ref;
            }
            if (streamKw != -1) {
                skipUntil = endOfStreamData(text, streamKw, bodyEnd);
            }
        }
        if (catalog == null || objects.isEmpty()) {
            return null;
        }

        int max = 0;
        for (Integer number : objects.keySet()) {
            max = Math.max(max, number);
        }

        StringBuilder trailer = new StringBuilder();
        trailer.append("<< /Size ").append(max + 1)
                .append(" /Root ").append(catalog.number()).append(' ').append(catalog.generation()).append(" R");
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

        // Subsection runs over contiguous present objects only. A single
        // 0..max subsection would emit ~20 bytes per missing number, so one
        // fake header with a large (but under-cap) number turns a small
        // damaged file into a tens-of-megabytes xref rebuild (measured:
        // 640-byte input with a fake "1000000 0 obj" -> 20 MB output).
        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 1\n0000000000 65535 f \n");
        List<Integer> numbers = new ArrayList<>(objects.keySet());
        numbers.sort(null);
        int runStart = numbers.get(0);
        int prev = runStart;
        int runCount = 1;
        for (int idx = 1; idx <= numbers.size(); idx++) {
            Integer num = idx < numbers.size() ? numbers.get(idx) : null;
            if (num != null && num == prev + 1) {
                runCount++;
                prev = num;
                continue;
            }
            xref.append(runStart).append(' ').append(runCount).append('\n');
            for (int n = runStart; n < runStart + runCount; n++) {
                ObjRef ref = objects.get(n);
                xref.append(String.format("%010d %05d n \n", ref.offset(), ref.generation()));
            }
            if (num != null) {
                runStart = num;
                prev = num;
                runCount = 1;
            }
        }
        xref.append("trailer\n").append(trailer).append('\n');

        byte[] base = new byte[prefix.length + data.length
                + (data.length > 0 && data[data.length - 1] == '\n' ? 0 : 1)
                + xref.length() + 64];
        System.arraycopy(prefix, 0, base, 0, prefix.length);
        System.arraycopy(data, 0, base, prefix.length, data.length);
        int at = prefix.length + data.length;
        if (at > 0 && base[at - 1] != '\n') {
            base[at++] = '\n';
        }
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
     * Offset just past the stream data. An {@code endstream} candidate only
     * ends the stream when a standalone {@code endobj} follows it (after
     * whitespace/comments): payload bytes that merely look like
     * {@code endstream} must not expose the rest of the payload - which may
     * contain fake {@code N G obj} headers - to the scan. This mirrors
     * {@code SalvageScan.skipStreamData} on the repair route; the two
     * salvage scans must agree on what is stream data. Falls back to
     * {@code bodyEnd} when no corroborated terminator exists (truncated
     * stream), which skips to the object's end.
     */
    private static int endOfStreamData(String text, int streamKw, int bodyEnd) {
        int from = streamKw;
        while (true) {
            int endstream = text.indexOf("endstream", from);
            if (endstream == -1) {
                return bodyEnd;
            }
            int j = skipWsAndComments(text, endstream + "endstream".length());
            if (text.startsWith("endobj", j)) {
                int after = j + "endobj".length();
                if (after >= text.length() || !Character.isLetterOrDigit(text.charAt(after))) {
                    return endstream + "endstream".length();
                }
            }
            from = endstream + 1;
        }
    }

    private static int skipWsAndComments(String text, int i) {
        while (i < text.length()) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '%') {
                int eol = text.indexOf('\n', i);
                i = eol == -1 ? text.length() : eol + 1;
            } else {
                break;
            }
        }
        return i;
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
