package stirling.software.jpdfium;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * prepended when the file has none. Object streams are unpacked and their
 * members appended as ordinary objects, resynchronising on the header pairs
 * when the declared {@code /First} (or {@code /N}, or the {@code /ObjStm}
 * type itself) is damaged, so a catalog packed inside one is still found.
 *
 * <p>This is only ever tried after a normal open has already failed, and callers
 * rethrow the original failure when the rebuilt bytes do not open either, so
 * salvage can never turn a readable document into a different one.
 */
final class PdfSalvage {

    /** Salvage materialises the whole document on the heap; refuse absurd inputs. */
    static final long MAX_SALVAGE_BYTES = 256L << 20;

    private static final Pattern OBJECT_HEADER = Pattern.compile("(\\d+) (\\d+) obj\\b");
    private static final Pattern CATALOG_TYPE = Pattern.compile("/Type\\s*/Catalog(?![A-Za-z])");
    private static final Pattern TRAILER_REF =
            Pattern.compile("/(Encrypt|Info)\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern TRAILER_ID =
            Pattern.compile("/ID\\s*\\[\\s*<([0-9A-Fa-f\\s]+)>\\s*<([0-9A-Fa-f\\s]+)>\\s*\\]");
    private static final byte[] HEADER =
            "%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1);
    private static final Pattern FIRST_KEY = Pattern.compile("/First\\s+(\\d+)");
    private static final Pattern COUNT_KEY = Pattern.compile("/N\\s+(\\d+)");
    private static final Pattern W_KEY = Pattern.compile("/W\\s*\\[");
    private static final int MAX_UNPACKED = 64 << 20;
    private static final int MAX_OBJECTS = 2_000_000;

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
        Map<Integer, String> packed = new LinkedHashMap<>();
        long[] left = {MAX_UNPACKED};
        ObjRef catalog = null;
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
            if (number <= 0) {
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
                unpackObjectStream(text, bodyStart, dictEnd, streamKw, bodyEnd, packed, left);
            }
        }
        int packedAt = shift + data.length + (data.length > 0 && data[data.length - 1] != '\n' ? 1 : 0);
        byte[] packedBytes = appendPacked(packed, objects, packedAt);
        if (catalog == null) {
            catalog = packedCatalog(packed, objects);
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

        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 ").append(max + 1).append('\n');
        xref.append("0000000000 65535 f \n");
        for (int n = 1; n <= max; n++) {
            ObjRef ref = objects.get(n);
            if (ref == null) {
                xref.append("0000000000 65535 f \n");
            } else {
                xref.append(String.format("%010d %05d n \n", ref.offset(), ref.generation()));
            }
        }
        xref.append("trailer\n").append(trailer).append('\n');

        byte[] base = new byte[prefix.length + data.length
                + (data.length > 0 && data[data.length - 1] == '\n' ? 0 : 1)
                + packedBytes.length + xref.length() + 64];
        System.arraycopy(prefix, 0, base, 0, prefix.length);
        System.arraycopy(data, 0, base, prefix.length, data.length);
        int at = prefix.length + data.length;
        if (at > 0 && base[at - 1] != '\n') {
            base[at++] = '\n';
        }
        System.arraycopy(packedBytes, 0, base, at, packedBytes.length);
        at += packedBytes.length;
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
     * Expands one object stream into {@code packed} member bodies. The native parser is never
     * shown the unpacked members directly: they are appended to the rebuilt file as ordinary
     * objects, so a stream whose dictionary the native parser rejects (a mistyped
     * {@code /ObjStm} type, a lying {@code /First} or {@code /N}) can still yield the catalog
     * when it is packed inside. Streams are recognised by their {@code /First} + {@code /N}
     * dictionary pair (an xref stream has {@code /W} instead), whatever its {@code /Type} says.
     */
    private static void unpackObjectStream(String text, int bodyStart, int dictEnd, int streamKw,
            int bodyEnd, Map<Integer, String> packed, long[] left) {
        String head = text.substring(bodyStart, Math.min(dictEnd, bodyStart + 65536));
        Matcher firstMatcher = FIRST_KEY.matcher(head);
        if (!firstMatcher.find() || W_KEY.matcher(head).find()) {
            return;
        }
        int kw = streamKw;
        if (kw < text.length() && (text.charAt(kw) == '\n' || text.charAt(kw) == '\r')) {
            kw++;
        }
        if (!text.startsWith("stream", kw)) {
            return;
        }
        int from = kw + 6;
        if (from + 1 < text.length() && text.charAt(from) == '\r' && text.charAt(from + 1) == '\n') {
            from += 2;
        } else if (from < text.length() && (text.charAt(from) == '\n' || text.charAt(from) == '\r')) {
            from++;
        }
        int stop = text.indexOf("endstream", from);
        int dataEnd = stop == -1 ? bodyEnd : stop;
        if (dataEnd < from || from > text.length()) {
            return;
        }
        byte[] raw = text.substring(from, dataEnd).getBytes(StandardCharsets.ISO_8859_1);
        boolean flate = head.contains("FlateDecode");
        if (head.contains("/Filter") && !flate) {
            return;
        }
        byte[] decoded;
        if (flate) {
            if (left[0] <= 0) {
                return;
            }
            decoded = inflate(raw, (int) Math.min(MAX_UNPACKED, left[0]));
            if (decoded == null) {
                return;
            }
        } else {
            decoded = raw;
        }
        left[0] = Math.max(0, left[0] - decoded.length);
        int declaredFirst = parseIntOr(firstMatcher.group(1), -1);
        int declaredCount = -1;
        Matcher countMatcher = COUNT_KEY.matcher(head);
        if (countMatcher.find()) {
            declaredCount = parseIntOr(countMatcher.group(1), -1);
        }
        String content = new String(decoded, StandardCharsets.ISO_8859_1);
        List<int[]> members = declaredMembers(content, declaredFirst, declaredCount);
        if (members == null) {
            members = scannedMembers(content);
        }
        if (members == null) {
            return;
        }
        for (int i = 0; i < members.size(); i++) {
            int at = members.get(i)[1];
            int to = i + 1 == members.size() ? content.length() : members.get(i + 1)[1];
            if (to <= at || at < 0 || to > content.length()) {
                continue;
            }
            String body = content.substring(at, to).strip();
            if (!body.isEmpty()) {
                packed.putIfAbsent(members.get(i)[0], body);
            }
        }
    }

    private static int parseIntOr(String value, int fallback) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static byte[] inflate(byte[] raw, int cap) {
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(raw))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int got;
            while ((got = in.read(buffer)) > 0) {
                out.write(buffer, 0, got);
                if (out.size() > cap) {
                    return null;
                }
            }
            return out.toByteArray();
        } catch (IOException ignored) {
            return null;
        }
    }

    /** Appends packed members the scan did not already find at the top level; returns their bytes. */
    private static byte[] appendPacked(Map<Integer, String> packed, Map<Integer, ObjRef> objects, int at) {
        StringBuilder appended = new StringBuilder();
        int cursor = at;
        for (Map.Entry<Integer, String> member : packed.entrySet()) {
            if (objects.containsKey(member.getKey())) {
                continue;
            }
            String chunk = member.getKey() + " 0 obj\n" + member.getValue() + "\nendobj\n";
            objects.put(member.getKey(), new ObjRef(member.getKey(), 0, cursor));
            appended.append(chunk);
            cursor += chunk.length();
        }
        return appended.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static ObjRef packedCatalog(Map<Integer, String> packed, Map<Integer, ObjRef> objects) {
        ObjRef found = null;
        for (Map.Entry<Integer, String> member : packed.entrySet()) {
            ObjRef ref = objects.get(member.getKey());
            if (ref != null && CATALOG_TYPE.matcher(member.getValue()).find()) {
                found = ref;
            }
        }
        return found;
    }

    /**
     * Members when the declared /First and /N are exact: whole number pairs below /First, offsets
     * never going backwards, and the header ending (after trailing whitespace) exactly at /First.
     * A lying /First fails the last check.
     */
    private static List<int[]> declaredMembers(String content, int offset, int count) {
        if (offset <= 0 || offset > content.length()) {
            return null;
        }
        List<int[]> pairs = new ArrayList<>();
        int at = 0;
        int lastEnd = -1;
        int previous = -1;
        while (true) {
            at = skipWhitespace(content, at);
            if (at >= offset) {
                break;
            }
            int[] number = scanUnsigned(content, at);
            if (number == null || number[1] > offset) {
                return null;
            }
            at = skipWhitespace(content, number[1]);
            if (at >= offset) {
                return null;
            }
            int[] where = scanUnsigned(content, at);
            if (where == null || where[1] > offset) {
                return null;
            }
            at = where[1];
            lastEnd = at;
            if (number[0] <= 0 || number[0] >= 8_000_000 || where[0] < previous
                    || offset + (long) where[0] > content.length()) {
                return null;
            }
            previous = where[0];
            pairs.add(new int[] {number[0], where[0]});
        }
        if (pairs.isEmpty() || lastEnd < 0 || skipWhitespace(content, lastEnd) != offset) {
            return null;
        }
        if (count > 0 && count <= MAX_OBJECTS && pairs.size() != count) {
            return null;
        }
        List<int[]> members = new ArrayList<>(pairs.size());
        for (int[] pair : pairs) {
            members.add(new int[] {pair[0], offset + pair[1]});
        }
        return members;
    }

    /**
     * Members resynchronised from the header bytes when /First lies: leading number pairs whose
     * first offset is 0 and never go backwards; take the last complete run before the bodies.
     */
    private static List<int[]> scannedMembers(String content) {
        List<int[]> pairs = new ArrayList<>();
        int base = -1;
        int at = 0;
        int previous = -1;
        while (pairs.size() < MAX_OBJECTS) {
            int[] number = scanUnsigned(content, skipWhitespace(content, at));
            if (number == null) {
                break;
            }
            int[] where = scanUnsigned(content, skipWhitespace(content, number[1]));
            if (where == null) {
                break;
            }
            int end = skipWhitespace(content, where[1]);
            if (number[0] <= 0 || number[0] >= 8_000_000 || where[0] < previous
                    || (pairs.isEmpty() && where[0] != 0) || end + (long) where[0] >= content.length()) {
                break;
            }
            previous = where[0];
            pairs.add(new int[] {number[0], where[0]});
            base = end;
            at = where[1];
        }
        if (base < 0 || pairs.isEmpty()) {
            return null;
        }
        List<int[]> members = new ArrayList<>(pairs.size());
        for (int[] pair : pairs) {
            members.add(new int[] {pair[0], base + pair[1]});
        }
        return members;
    }

    private static int[] scanUnsigned(String content, int from) {
        if (from < 0 || from >= content.length()) {
            return null;
        }
        long value = 0;
        int at = from;
        while (at < content.length()) {
            char c = content.charAt(at);
            if (c < '0' || c > '9') {
                break;
            }
            value = value * 10 + (c - '0');
            if (value > Integer.MAX_VALUE) {
                return null;
            }
            at++;
        }
        return at == from ? null : new int[] {(int) value, at};
    }

    private static int skipWhitespace(String content, int from) {
        int at = from;
        while (at < content.length()) {
            char c = content.charAt(at);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n' && c != '\f' && c != 0) {
                break;
            }
            at++;
        }
        return at;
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
                int number = Integer.parseInt(matcher.group(2));
                int generation = Integer.parseInt(matcher.group(3));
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
