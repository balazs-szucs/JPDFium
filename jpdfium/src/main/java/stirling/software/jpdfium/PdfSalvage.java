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
 * prepended when the file has none, and bytes before a displaced header are
 * dropped when the file has one (PDFium only searches a bounded window at
 * the start of the file for {@code %PDF-}, so a large junk prefix that other
 * readers skip leaves the rebuilt copy unreadable unless it is removed).
 *
 * <p>This is only ever tried after a normal open has already failed, and callers
 * rethrow the original failure when the rebuilt bytes do not open either, so
 * salvage can never turn a readable document into a different one.
 */
final class PdfSalvage {

    /** Salvage materialises the whole document on the heap; refuse absurd inputs. */
    static final long MAX_SALVAGE_BYTES = 256L << 20;

    // Object numbers and generations outside the PDF ranges cannot be
    // referenced by the rebuilt xref or trailer anyway; accepting one from a
    // corrupt header would also poison /Size and downstream parsers.
    static final int MAX_OBJECT_NUMBER = 8_000_000;
    static final int MAX_GENERATION = 65535;

    private static final Pattern OBJECT_HEADER = Pattern.compile("(\\d+) (\\d+) obj\\b");
    private static final Pattern PDF_HEADER = Pattern.compile("%PDF-\\d\\.\\d");
    private static final Pattern CATALOG_TYPE = Pattern.compile("/Type\\s*/Catalog(?![A-Za-z])");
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
        // The header that belongs to the document is the last %PDF- before the
        // first indirect object: junk prefixes can contain earlier %PDF-
        // strings (a downloaded error page quoting one, a fake object header
        // written ahead of the real header), and stripping only to the first
        // match would leave that junk between the header and the objects.
        Matcher firstObject = OBJECT_HEADER.matcher(text);
        int firstObjectAt = firstObject.find() ? firstObject.start() : text.length();
        int headerAt = -1;
        Matcher header = PDF_HEADER.matcher(text);
        while (header.find() && header.start() < firstObjectAt) {
            headerAt = header.start();
        }
        byte[] prefix = headerAt < 0 ? HEADER : new byte[0];
        int drop = Math.max(0, headerAt);
        int shift = prefix.length - drop;

        Map<Integer, ObjRef> objects = new LinkedHashMap<>();
        ObjRef catalog = null;
        Matcher matcher = OBJECT_HEADER.matcher(text);
        int skipUntil = -1;
        int pos = 0;
        while (matcher.find(pos)) {
            pos = matcher.end();
            if (matcher.start() < skipUntil || matcher.start() < drop) {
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
            if (number <= 0 || number >= MAX_OBJECT_NUMBER || generation > MAX_GENERATION) {
                continue;
            }
            int bodyStart = matcher.end();
            int endobj = text.indexOf("endobj", bodyStart);
            int bodyEnd = endobj == -1 ? text.length() : endobj;
            int streamKw = streamKeyword(text, bodyStart, bodyEnd);
            int dictEnd = streamKw == -1 ? bodyEnd : streamKw;
            ObjRef ref = new ObjRef(number, generation, shift + matcher.start());
            objects.put(number, ref);
            if (CATALOG_TYPE.matcher(text.substring(bodyStart, Math.min(dictEnd, bodyStart + 65536))).find()) {
                catalog = ref;
            }
            if (streamKw != -1) {
                int endstream = text.indexOf("endstream", streamKw);
                skipUntil = endstream == -1 ? bodyEnd : endstream + "endstream".length();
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
        appendTrailerRef(text, objects, "Encrypt", trailer);
        appendTrailerRef(text, objects, "Info", trailer);
        String[] idParts = lastId(text);
        if (idParts != null) {
            trailer.append(" /ID [<").append(idParts[0]).append("><").append(idParts[1]).append(">]");
        }
        trailer.append(" >>");

        // One subsection per run of present objects (plus object 0): a single
        // 0..max table turns a sparse or hostile largest object number into
        // megabytes of free entries for a handful of real objects.
        StringBuilder xref = new StringBuilder("xref\n0 1\n0000000000 65535 f \n");
        java.util.List<Integer> numbers = new java.util.ArrayList<>(objects.keySet());
        java.util.Collections.sort(numbers);
        int runStart = -1;
        int previous = -1;
        for (int n : numbers) {
            if (runStart < 0) {
                runStart = n;
            } else if (n != previous + 1) {
                xref.append(runStart).append(' ').append(previous - runStart + 1).append('\n');
                for (int k = runStart; k <= previous; k++) {
                    ObjRef ref = objects.get(k);
                    xref.append(String.format("%010d %05d n \n", ref.offset(), ref.generation()));
                }
                runStart = n;
            }
            previous = n;
        }
        if (runStart >= 0) {
            xref.append(runStart).append(' ').append(previous - runStart + 1).append('\n');
            for (int k = runStart; k <= previous; k++) {
                ObjRef ref = objects.get(k);
                xref.append(String.format("%010d %05d n \n", ref.offset(), ref.generation()));
            }
        }
        xref.append("trailer\n").append(trailer).append('\n');

        int bodyLength = data.length - drop;
        byte[] base = new byte[prefix.length + bodyLength
                + (bodyLength > 0 && data[data.length - 1] == '\n' ? 0 : 1)
                + xref.length() + 64];
        System.arraycopy(prefix, 0, base, 0, prefix.length);
        System.arraycopy(data, drop, base, prefix.length, bodyLength);
        int at = prefix.length + bodyLength;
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
        return last;
    }

    private static void appendTrailerRef(String text, Map<Integer, ObjRef> objects, String name,
            StringBuilder trailer) {
        Matcher matcher = TRAILER_REF.matcher(text);
        String found = null;
        while (matcher.find()) {
            if (matcher.group(1).equals(name)) {
                int number;
                int generation;
                try {
                    number = Integer.parseInt(matcher.group(2));
                    generation = Integer.parseInt(matcher.group(3));
                } catch (NumberFormatException ignored) {
                    continue;
                }
                if (objects.containsKey(number)) {
                    found = " /" + name + " " + number + " " + generation + " R";
                }
            }
        }
        if (found != null) {
            trailer.append(found);
        }
    }
}
