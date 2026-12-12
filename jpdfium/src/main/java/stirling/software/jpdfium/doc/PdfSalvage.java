package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.RepairLib;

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
 * Best-effort structural rebuild for documents the native parser rejects outright
 * (and for the repair cascade when its output does not actually open).
 *
 * <p>This class scans for {@code N G obj} headers outside stream data, takes the
 * last revision of each object, unpacks object-stream ({@code /ObjStm}) members
 * as plain objects, re-emits every surviving object with corrected offsets and
 * corrected direct stream {@code /Length} values, and appends a fresh classic
 * cross-reference table and trailer. {@code /Info}, {@code /Encrypt} and
 * {@code /ID} are carried over from the last trailer when they still resolve to
 * scanned objects (with the scanned generation, never a claimed one). When the
 * trailer is gone but an encryption dictionary ({@code /Filter /Standard})
 * survives, it is still referenced from the rebuilt trailer: authentication then
 * fails closed instead of silently presenting ciphertext as content.
 *
 * <p>Object-stream header recovery does not trust the declared {@code /First}
 * and {@code /N}: the declared values are used only when they parse consistently
 * against the decoded header region, otherwise the header pairs are scanned
 * directly. {@code /Extends} is never followed, so an extends cycle cannot loop.
 * Brotli-compressed object streams are decoded through the native Brotli codec
 * when available; when it is not, those members are dropped and the rebuild
 * simply fails (callers rethrow the original error), never fabricating content.
 *
 * <p>Returns {@code null} when no catalog object can be located.
 */
public final class PdfSalvage {

    /** Salvage materialises the whole document on the heap; refuse absurd inputs. */
    public static final long MAX_SALVAGE_BYTES = 256L << 20;
    private static final int MAX_DECODED_OBJSTM = 64 << 20;
    private static final int MAX_OBJECTS = 2_000_000;
    private static final int MAX_OBJECT_NUMBER = 8_000_000;

    private static final Pattern OBJECT_HEADER = Pattern.compile("(\\d+)\\s+(\\d+)\\s+obj\\b");
    private static final Pattern CATALOG_TYPE = Pattern.compile("/Type\\s*/Catalog(?![A-Za-z])");
    private static final Pattern TRAILER_REF =
            Pattern.compile("/(Encrypt|Info)\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern TRAILER_ID =
            Pattern.compile("/ID\\s*\\[\\s*<([0-9A-Fa-f\\s]+)>\\s*<([0-9A-Fa-f\\s]+)>\\s*\\]");
    private static final Pattern LENGTH_DIRECT = Pattern.compile("/Length\\s+(\\d+)(?!\\s+R\\b)");
    private static final Pattern FILTER_NAMES =
            Pattern.compile("/Filter\\s*(?:/([A-Za-z0-9]+)|\\[([^\\]]*)\\])");
    private static final Pattern STANDARD_FILTER = Pattern.compile("/Filter\\s*/Standard\\b");
    private static final byte[] HEADER =
            "%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n".getBytes(StandardCharsets.ISO_8859_1);

    private PdfSalvage() {}

    private record Scanned(int number, int generation, String body, String dictText) {}

    /**
     * Returns rebuilt bytes with a synthesised xref section and trailer, or
     * {@code null} when no catalog object can be located.
     */
    public static byte[] rebuild(byte[] data) {
        if (data == null || data.length < 8 || data.length > MAX_SALVAGE_BYTES) {
            return null;
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);

        Map<Integer, Scanned> plain = new LinkedHashMap<>();
        List<Scanned> objStms = new ArrayList<>();
        List<Scanned> xrefStreams = new ArrayList<>();
        Matcher matcher = OBJECT_HEADER.matcher(text);
        int skipUntil = -1;
        int pos = 0;
        while (matcher.find(pos)) {
            pos = matcher.end();
            if (matcher.start() < skipUntil || plain.size() + objStms.size() > MAX_OBJECTS) {
                continue;
            }
            Integer number = parseCapped(matcher.group(1), MAX_OBJECT_NUMBER);
            Integer generation = parseCapped(matcher.group(2), 65535);
            if (number == null || generation == null || number <= 0) {
                continue;
            }
            int bodyStart = matcher.end();
            int streamKw = streamKeyword(text, bodyStart, text.length());
            int bodyEnd;
            int dictEnd;
            if (streamKw != -1) {
                int endstream = text.indexOf("endstream", streamKw);
                int afterStream = endstream == -1 ? text.length() : endstream + "endstream".length();
                int endobj = text.indexOf("endobj", afterStream);
                bodyEnd = endobj == -1 ? text.length() : endobj;
                dictEnd = streamKw;
                skipUntil = afterStream;
            } else {
                int endobj = text.indexOf("endobj", bodyStart);
                bodyEnd = endobj == -1 ? text.length() : endobj;
                dictEnd = bodyEnd;
            }
            String body = text.substring(bodyStart, bodyEnd).trim();
            String dictText = text.substring(bodyStart, Math.min(dictEnd, bodyStart + 65536));
            Scanned scanned = new Scanned(number, generation, body, dictText);
            if (dictText.contains("/ObjStm")) {
                objStms.add(scanned);
            } else if (dictText.contains("/XRef")) {
                xrefStreams.add(scanned);
            } else {
                plain.put(number, scanned);
            }
        }
        if (plain.isEmpty() && objStms.isEmpty()) {
            return null;
        }

        // Unpacked members first, then plain objects win on number collision
        // (plain revisions are the ones a scan reader would see directly).
        Map<Integer, Scanned> emit = new LinkedHashMap<>();
        for (Scanned stm : objStms) {
            for (Scanned member : unpackObjStm(stm)) {
                emit.put(member.number(), member);
            }
        }
        emit.putAll(plain);

        Scanned catalog = null;
        for (Scanned s : emit.values()) {
            if (CATALOG_TYPE.matcher(s.dictText()).find() || CATALOG_TYPE.matcher(s.body()).find()) {
                catalog = s;
            }
        }
        if (catalog == null || emit.isEmpty()) {
            return null;
        }

        // Re-emit every surviving object with fresh offsets.
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Map<Integer, Integer> offsets = new LinkedHashMap<>();
        out.writeBytes(HEADER);
        int max = 0;
        List<Scanned> ordered = new ArrayList<>(emit.values());
        ordered.sort((a, b) -> Integer.compare(a.number(), b.number()));
        for (Scanned s : ordered) {
            offsets.put(s.number(), out.size());
            max = Math.max(max, s.number());
            String body = fixStreamLength(s.body());
            out.writeBytes(("%d %d obj\n".formatted(s.number(), s.generation()))
                    .getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes(body.getBytes(StandardCharsets.ISO_8859_1));
            out.writeBytes("\nendobj\n".getBytes(StandardCharsets.ISO_8859_1));
        }

        StringBuilder trailer = new StringBuilder();
        trailer.append("<< /Size ").append(max + 1)
                .append(" /Root ").append(catalog.number()).append(' ').append(catalog.generation()).append(" R");
        if (!appendTrailerRef(text, emit, "Encrypt", trailer)) {
            // Trailer lost: still honour a surviving encryption dictionary so the
            // result fails closed instead of exposing ciphertext as content.
            for (Scanned s : ordered) {
                if (STANDARD_FILTER.matcher(s.dictText()).find()) {
                    trailer.append(" /Encrypt ").append(s.number()).append(' ')
                            .append(s.generation()).append(" R");
                    break;
                }
            }
        }
        appendTrailerRef(text, emit, "Info", trailer);
        String[] idParts = lastId(text);
        if (idParts != null) {
            trailer.append(" /ID [<").append(idParts[0]).append("><").append(idParts[1]).append(">]");
        }
        trailer.append(" >>");

        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 ").append(max + 1).append('\n');
        xref.append("0000000000 65535 f \n");
        for (int n = 1; n <= max; n++) {
            Scanned s = emit.get(n);
            if (s == null) {
                xref.append("0000000000 65535 f \n");
            } else {
                xref.append("%010d %05d n \n".formatted(offsets.get(n), s.generation()));
            }
        }
        xref.append("trailer\n").append(trailer).append('\n');
        int xrefOffset = out.size();
        out.writeBytes(xref.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.writeBytes(("startxref\n" + xrefOffset + "\n%%EOF\n").getBytes(StandardCharsets.ISO_8859_1));
        return out.toByteArray();
    }

    /** Recomputes a direct integer {@code /Length} from the actual stream bytes. */
    private static String fixStreamLength(String body) {
        int streamKw = streamKeyword(body, 0, body.length());
        if (streamKw == -1) {
            return body;
        }
        int dataStart = streamDataStart(body, streamKw);
        int endstream = body.indexOf("endstream", dataStart);
        if (dataStart < 0 || endstream < 0) {
            return body;
        }
        int dataEnd = endstream;
        if (dataEnd > dataStart && body.charAt(dataEnd - 1) == '\n') dataEnd--;
        if (dataEnd > dataStart && body.charAt(dataEnd - 1) == '\r') dataEnd--;
        int actual = dataEnd - dataStart;
        Matcher m = LENGTH_DIRECT.matcher(body);
        if (!m.find() || m.start() >= streamKw) {
            return body;
        }
        return body.substring(0, m.start()) + "/Length " + actual + body.substring(m.end());
    }

    private static int streamDataStart(String text, int streamKw) {
        int p = streamKw + "stream".length();
        if (p < text.length() && text.charAt(p) == '\r') {
            p++;
            if (p < text.length() && text.charAt(p) == '\n') p++;
            return p;
        }
        if (p < text.length() && text.charAt(p) == '\n') {
            return p + 1;
        }
        return -1;
    }

    private static List<Scanned> unpackObjStm(Scanned stm) {
        String body = stm.body();
        int streamKw = streamKeyword(body, 0, body.length());
        if (streamKw == -1) {
            return List.of();
        }
        int dataStart = streamDataStart(body, streamKw);
        int endstream = body.indexOf("endstream", dataStart);
        if (dataStart < 0 || endstream < 0) {
            return List.of();
        }
        int dataEnd = endstream;
        if (dataEnd > dataStart && body.charAt(dataEnd - 1) == '\n') dataEnd--;
        if (dataEnd > dataStart && body.charAt(dataEnd - 1) == '\r') dataEnd--;
        byte[] raw = body.substring(dataStart, dataEnd).getBytes(StandardCharsets.ISO_8859_1);
        List<String> filters = filterNames(stm.dictText());
        byte[] decoded = null;
        if (filters.isEmpty() || filters.equals(List.of("FlateDecode"))) {
            decoded = inflate(raw);
        } else if (filters.equals(List.of("BrotliDecode")) || filters.equals(List.of("Brotli"))) {
            try {
                decoded = RepairLib.brotliDecode(raw);
            } catch (Throwable ignored) {
                decoded = null; // natives or Brotli unavailable: drop members, fail closed
            }
        }
        if (decoded == null || decoded.length == 0 || decoded.length > MAX_DECODED_OBJSTM) {
            return List.of();
        }
        String content = new String(decoded, StandardCharsets.ISO_8859_1);
        HeaderParse parsed = parseObjStmHeader(content, stm.dictText());
        if (parsed == null) {
            return List.of();
        }
        long[][] pairs = parsed.pairs();
        int first = parsed.first();
        List<Scanned> members = new ArrayList<>();
        for (int i = 0; i < pairs.length; i++) {
            int num = (int) pairs[i][0];
            int off = (int) pairs[i][1];
            int from = first + off;
            int to = i + 1 < pairs.length ? first + (int) pairs[i + 1][1] : content.length();
            if (num <= 0 || from < 0 || to < from || to > content.length()) {
                continue;
            }
            String memberBody = content.substring(from, to).trim();
            if (!memberBody.isEmpty()) {
                members.add(new Scanned(num, 0, memberBody, memberBody));
            }
        }
        return members;
    }

    private record HeaderParse(long[][] pairs, int first) {}

    /**
     * Parses the object-stream header, returning the (number, offset) pairs and
     * the effective {@code /First}, or {@code null} when neither the declared
     * nor a scanned header yields any pair.
     */
    private static HeaderParse parseObjStmHeader(String content, String dictText) {
        Integer declaredFirst = dictInt(dictText, "/First");
        Integer declaredN = dictInt(dictText, "/N");
        // Declared path: exactly N pairs inside [0, First), offsets monotonic.
        if (declaredFirst != null && declaredN != null
                && declaredFirst >= 0 && declaredFirst <= content.length()
                && declaredN >= 1 && declaredN <= 100_000) {
            // Declared values are consistent only when the header region holds
            // exactly N pairs: N parseable pairs and no (N+1)-th pair. This
            // rejects /N lies in both directions and /First lies that cut the
            // header region short.
            long[][] pairs = parsePairs(content, 0, declaredFirst, declaredN);
            long[][] oneMore = parsePairs(content, 0, declaredFirst, declaredN + 1);
            if (pairs != null && oneMore == null) {
                return new HeaderParse(pairs, declaredFirst);
            }
        }
        // Scanned path: pairs until a non-integer token (any PDF whitespace,
        // including LF-only separators, separates header tokens).
        long[][] pairs = parsePairs(content, 0, content.length(), -1);
        if (pairs == null || pairs.length == 0) {
            return null;
        }
        int headerEnd = scannedHeaderEnd(content, pairs.length);
        if (headerEnd < 0 || headerEnd > content.length()) {
            return null;
        }
        return new HeaderParse(pairs, headerEnd);
    }

    /** Parses up to {@code maxPairs} (num,off) pairs; -1 means until a non-int token. */
    private static long[][] parsePairs(String s, int from, int limit, int maxPairs) {
        List<long[]> pairs = new ArrayList<>();
        int p = from;
        while (maxPairs < 0 || pairs.size() < maxPairs) {
            int[] a = nextInt(s, p, limit);
            if (a == null) break;
            int[] b = nextInt(s, a[1], limit);
            if (b == null) break;
            long num = a[0], off = b[0];
            if (num <= 0 || off < 0) break;
            if (!pairs.isEmpty() && off < pairs.get(pairs.size() - 1)[1]) break;
            pairs.add(new long[] {num, off});
            p = b[1];
            if (pairs.size() > 100_000) break;
        }
        if (maxPairs > 0 && pairs.size() != maxPairs) {
            return null;
        }
        return pairs.toArray(new long[0][]);
    }

    /** Index just past the last header pair and its trailing whitespace. */
    private static int scannedHeaderEnd(String s, int pairCount) {
        int p = 0;
        for (int i = 0; i < pairCount; i++) {
            int[] a = nextInt(s, p, s.length());
            if (a == null) return -1;
            int[] b = nextInt(s, a[1], s.length());
            if (b == null) return -1;
            p = b[1];
        }
        while (p < s.length() && isPdfWhitespace(s.charAt(p))) p++;
        return p;
    }

    /** Returns {value, endIndex} for an integer token at/after {@code from}, or null. */
    private static int[] nextInt(String s, int from, int limit) {
        int p = from;
        while (p < limit && isPdfWhitespace(s.charAt(p))) p++;
        if (p >= limit || !Character.isDigit(s.charAt(p))) return null;
        int start = p;
        while (p < limit && Character.isDigit(s.charAt(p))) p++;
        if (p - start > 10) return null;
        try {
            return new int[] {Integer.parseInt(s.substring(start, p)), p};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean isPdfWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f' || c == 0;
    }

    private static Integer dictInt(String dict, String key) {
        Matcher m = Pattern.compile(Pattern.quote(key) + "\\s+(\\d+)").matcher(dict);
        if (!m.find()) return null;
        return parseCapped(m.group(1), Integer.MAX_VALUE);
    }

    private static List<String> filterNames(String dict) {
        Matcher m = FILTER_NAMES.matcher(dict);
        List<String> names = new ArrayList<>();
        if (!m.find()) return names;
        if (m.group(1) != null) {
            names.add(m.group(1));
        } else {
            Matcher inner = Pattern.compile("/([A-Za-z0-9]+)").matcher(m.group(2));
            while (inner.find()) names.add(inner.group(1));
        }
        return names;
    }

    private static byte[] inflate(byte[] raw) {
        for (boolean nowrap : new boolean[] {false, true}) {
            try (var in = new InflaterInputStream(new ByteArrayInputStream(raw),
                    new java.util.zip.Inflater(nowrap))) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                    if (bos.size() > MAX_DECODED_OBJSTM) return null;
                }
                if (bos.size() > 0) return bos.toByteArray();
            } catch (IOException | RuntimeException ignored) {
                // try the other zlib framing
            }
        }
        return null;
    }

    private static Integer parseCapped(String digits, int cap) {
        if (digits == null || digits.length() > 10) return null;
        try {
            long v = Long.parseLong(digits);
            return v <= cap ? (int) v : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int streamKeyword(String text, int from, int bodyEnd) {
        int at = text.indexOf("\nstream", from);
        if (at == -1 || at >= bodyEnd) at = text.indexOf("\rstream", from);
        if (at == -1 || at >= bodyEnd) {
            at = text.indexOf("stream", from);
            while (at != -1 && at < bodyEnd && streamDataStart(text, at) < 0) {
                at = text.indexOf("stream", at + 1);
            }
            if (at >= bodyEnd) at = -1;
            return at;
        }
        return at + 1 <= bodyEnd ? at + 1 : -1;
    }

    private static String[] lastId(String text) {
        Matcher matcher = TRAILER_ID.matcher(text);
        String[] last = null;
        while (matcher.find()) {
            String first = matcher.group(1).replaceAll("\\s", "");
            String second = matcher.group(2).replaceAll("\\s", "");
            if (validHexId(first) && validHexId(second)) {
                last = new String[] {first, second};
            }
        }
        return last;
    }

    private static boolean validHexId(String hex) {
        return !hex.isEmpty() && hex.length() % 2 == 0 && hex.length() <= 128;
    }

    private static boolean appendTrailerRef(String text, Map<Integer, Scanned> objects,
            String name, StringBuilder trailer) {
        Matcher matcher = TRAILER_REF.matcher(text);
        String found = null;
        while (matcher.find()) {
            if (matcher.group(1).equals(name)) {
                Integer number = parseCapped(matcher.group(2), MAX_OBJECT_NUMBER);
                if (number != null && objects.containsKey(number)) {
                    // Emit the scanned generation, never the claimed one.
                    found = " /" + name + " " + number + " " + objects.get(number).generation() + " R";
                }
            }
        }
        if (found != null) {
            trailer.append(found);
        }
        return found != null;
    }
}
