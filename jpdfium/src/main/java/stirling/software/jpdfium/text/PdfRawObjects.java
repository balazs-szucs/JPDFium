package stirling.software.jpdfium.text;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.InflaterInputStream;

/** Minimal tolerant PDF object scanner over raw file bytes */
final class PdfRawObjects {

    /** PDF name (without the leading slash), e.g */
    record Name(String value) {}

    record Ref(int num, int gen) {}

    record PdfStr(String value) {}

    /** A stream object: its dictionary plus raw (still filtered) bytes */
    record StreamObj(Map<String, Object> dict, byte[] raw) {
        byte[] decodedFlate() {
            return PdfRawObjects.inflate(raw);
        }

        byte[] decoded() {
            Object filter = dict.get("Filter");
            if (filter == null) return raw;
            List<String> filters = new ArrayList<>();
            if (filter instanceof Name n) filters.add(n.value());
            else if (filter instanceof List<?> l) {
                for (Object f : l) if (f instanceof Name n) filters.add(n.value());
            }
            byte[] data = raw;
            for (String f : filters) {
                if (f.equals("FlateDecode") || f.equals("Fl")) {
                    data = inflate(data);
                    if (data == null) return null;
                } else {
                    return null;
                }
            }
            return data;
        }
    }

    private final Map<Integer, Object> objects = new LinkedHashMap<>();
    private final Map<Integer, StreamObj> streams = new HashMap<>();

    private PdfRawObjects() {}

    static PdfRawObjects parse(byte[] pdf) {
        PdfRawObjects model = new PdfRawObjects();
        if (pdf == null || pdf.length == 0) return model;
        try {
            model.scan(pdf);
        } catch (RuntimeException _) {
        }
        return model;
    }

    Object get(int num) {
        Object v = objects.get(num);
        if (v != null) return v;
        StreamObj s = streams.get(num);
        return s == null ? null : s.dict();
    }

    StreamObj stream(int num) {
        return streams.get(num);
    }

    /** All known object numbers (plain and ObjStm-embedded) */
    java.util.Set<Integer> objectNumbers() {
        java.util.Set<Integer> all = new java.util.LinkedHashSet<>(objects.keySet());
        all.addAll(streams.keySet());
        return all;
    }

    /** Follow references (loop-guarded) until a direct value remains */
    Object resolve(Object value) {
        for (int hops = 0; value instanceof Ref r && hops < 32; hops++) {
            value = get(r.num());
        }
        return value;
    }

    @SuppressWarnings("unchecked")
    Map<String, Object> asDict(Object value) {
        if (value instanceof Integer num) value = get(num);
        Object resolved = resolve(value);
        return resolved instanceof Map ? (Map<String, Object>) resolved : null;
    }

    String asString(Object value) {
        Object resolved = resolve(value);
        return resolved instanceof PdfStr s ? s.value() : null;
    }

    Integer asInt(Object value) {
        Object resolved = resolve(value);
        if (resolved instanceof Integer i) return i;
        if (resolved instanceof Double d) return d.intValue();
        return null;
    }

    int refNum(Object value) {
        return value instanceof Ref r ? r.num() : -1;
    }


    private void scan(byte[] pdf) {
        String latin = new String(pdf, StandardCharsets.ISO_8859_1);
        int from = 0;
        while (from < latin.length()) {
            int[] header = objectHeaderAt(latin, from);
            if (header == null) break;
            int num = header[0];
            int bodyStart = header[2];
            int endObj = latin.indexOf("endobj", bodyStart);
            if (endObj < 0) break;
            register(num, pdf, latin, bodyStart, endObj);
            from = endObj + 6;
        }
        expandObjectStreams();
    }

    private static int[] objectHeaderAt(String latin, int from) {
        int i = from;
        while (i < latin.length()) {
            int sp = latin.indexOf(" obj", i);
            if (sp < 0) return null;
            int genEnd = sp;
            int genStart = digitRunStart(latin, genEnd);
            if (genStart == genEnd || genStart == 0 || latin.charAt(genStart - 1) != ' ') {
                i = sp + 4;
                continue;
            }
            int numEnd = genStart - 1;
            int numStart = digitRunStart(latin, numEnd);
            if (numStart == numEnd || (numStart > 0 && !Character.isWhitespace(latin.charAt(numStart - 1))
                    && latin.charAt(numStart - 1) != '\n' && latin.charAt(numStart - 1) != '\r')) {
                i = sp + 4;
                continue;
            }
            try {
                int num = Integer.parseInt(latin.substring(numStart, numEnd));
                int gen = Integer.parseInt(latin.substring(genStart, genEnd));
                int body = sp + 4;
                while (body < latin.length() && Character.isWhitespace(latin.charAt(body))) body++;
                return new int[]{num, gen, body};
            } catch (NumberFormatException _) {
                i = sp + 4;
            }
        }
        return null;
    }

    private static int digitRunStart(String s, int endExclusive) {
        int i = endExclusive;
        while (i > 0 && Character.isDigit(s.charAt(i - 1))) i--;
        return i;
    }

    private void register(int num, byte[] pdf, String latin, int bodyStart, int bodyEnd) {
        Cursor cursor = new Cursor(pdf, bodyStart, bodyEnd);
        Object value = cursor.parseValue();
        int streamAt = indexOfKeyword(latin, "stream", bodyStart, bodyEnd);
        if (streamAt >= 0 && value instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> dict = (Map<String, Object>) value;
            int dataStart = streamAt + 6;
            if (dataStart < bodyEnd && latin.charAt(dataStart) == '\r') dataStart++;
            if (dataStart < bodyEnd && latin.charAt(dataStart) == '\n') dataStart++;
            int dataEnd = streamDataEnd(dict, latin, dataStart, bodyEnd);
            if (dataEnd > dataStart) {
                streams.put(num, new StreamObj(dict, Arrays.copyOfRange(pdf, dataStart, dataEnd)));
                objects.putIfAbsent(num, dict);
                return;
            }
        }
        if (value != null) objects.putIfAbsent(num, value);
    }

    private static int indexOfKeyword(String latin, String keyword, int from, int limit) {
        int at = latin.indexOf(keyword, from);
        if (at < 0 || at >= limit) return -1;
        if (at > from && Character.isLetter(latin.charAt(at - 1))) return -1;
        return at;
    }

    private static int streamDataEnd(Map<String, Object> dict, String latin, int dataStart, int bodyEnd) {
        Object length = dict.get("Length");
        if (length instanceof Integer len && len >= 0 && dataStart + len <= bodyEnd) {
            return dataStart + len;
        }
        int endstream = latin.indexOf("endstream", dataStart);
        if (endstream < 0 || endstream > bodyEnd) return -1;
        int end = endstream;
        if (end > dataStart && latin.charAt(end - 1) == '\n') end--;
        if (end > dataStart && latin.charAt(end - 1) == '\r') end--;
        return end;
    }

    private void expandObjectStreams() {
        for (Map.Entry<Integer, StreamObj> e : new HashMap<>(streams).entrySet()) {
            StreamObj stream = e.getValue();
            if (!"ObjStm".equals(nameValue(stream.dict().get("Type")))) continue;
            Integer count = asInt(stream.dict().get("N"));
            Integer first = asInt(stream.dict().get("First"));
            byte[] decoded = stream.decodedFlate();
            if (count == null || first == null || decoded == null || first < 0 || first > decoded.length) continue;
            String header = new String(decoded, 0, first, StandardCharsets.ISO_8859_1);
            String[] parts = header.trim().split("\\s+");
            int pairs = Math.min(count, parts.length / 2);
            for (int k = 0; k < pairs; k++) {
                int num;
                int offset;
                try {
                    num = Integer.parseInt(parts[2 * k]);
                    offset = Integer.parseInt(parts[2 * k + 1]);
                } catch (NumberFormatException _) {
                    continue;
                }
                int start = first + offset;
                int end = decoded.length;
                if (k + 1 < pairs) {
                    try {
                        end = first + Integer.parseInt(parts[2 * (k + 1) + 1]);
                    } catch (NumberFormatException _) {
                    }
                }
                if (start < 0 || start > decoded.length || end < start || end > decoded.length) continue;
                Object value = new Cursor(decoded, start, end).parseValue();
                if (value != null) objects.putIfAbsent(num, value);
            }
        }
    }

    static String nameValue(Object value) {
        return value instanceof Name n ? n.value() : null;
    }

    static byte[] inflate(byte[] data) {
        if (data == null) return null;
        try (InflaterInputStream in = new InflaterInputStream(new ByteArrayInputStream(data))) {
            return in.readAllBytes();
        } catch (Exception _) {
            return null;
        }
    }

    static String decodePdfString(byte[] bytes) {
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0xFE && (bytes[1] & 0xFF) == 0xFF) {
            return new String(bytes, 2, bytes.length - 2, StandardCharsets.UTF_16BE);
        }
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) sb.append((char) (b & 0xFF));
        return sb.toString();
    }


    /** Token cursor over PDF bytes (Latin-1 semantics: byte b ↔ char b) */
    static final class Cursor {
        private final byte[] data;
        private int pos;
        private final int limit;

        Cursor(byte[] data, int start, int limit) {
            this.data = data;
            this.pos = start;
            this.limit = Math.min(limit, data.length);
        }

        void skipWsAndComments() {
            while (pos < limit) {
                int b = data[pos] & 0xFF;
                if (b == '%') {
                    while (pos < limit && data[pos] != '\n' && data[pos] != '\r') pos++;
                } else if (b <= 32 || b == 0) {
                    pos++;
                } else {
                    break;
                }
            }
        }

        boolean atEnd() {
            skipWsAndComments();
            return pos >= limit;
        }

        Object parseValue() {
            skipWsAndComments();
            if (pos >= limit) return null;
            int b = data[pos] & 0xFF;
            if (b == '<') {
                if (pos + 1 < limit && data[pos + 1] == '<') return parseDict();
                return parseHexString();
            }
            if (b == '(') return parseLiteralString();
            if (b == '[') return parseArray();
            if (b == '/') return parseName();
            if (b == ']' || b == '>') {
                pos++;
                return null;
            }
            return parseWordOrNumber();
        }

        private Map<String, Object> parseDict() {
            pos += 2;
            Map<String, Object> dict = new LinkedHashMap<>();
            while (true) {
                skipWsAndComments();
                if (pos + 1 < limit && data[pos] == '>' && data[pos + 1] == '>') {
                    pos += 2;
                    return dict;
                }
                if (pos >= limit) return dict;
                if (data[pos] != '/') {
                    parseValue();
                    continue;
                }
                Name key = parseName();
                Object value = parseValue();
                if (value != null) dict.put(key.value(), value);
            }
        }

        private List<Object> parseArray() {
            pos++;
            List<Object> list = new ArrayList<>();
            while (true) {
                skipWsAndComments();
                if (pos >= limit) return list;
                if (data[pos] == ']') {
                    pos++;
                    return list;
                }
                Object v = parseValue();
                if (v != null) list.add(v);
            }
        }

        private Name parseName() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < limit) {
                int b = data[pos] & 0xFF;
                if (b <= 32 || b == '(' || b == ')' || b == '<' || b == '>' || b == '[' || b == ']'
                        || b == '{' || b == '}' || b == '/' || b == '%') break;
                if (b == '#' && pos + 2 < limit) {
                    int hi = Character.digit((char) data[pos + 1], 16);
                    int lo = Character.digit((char) data[pos + 2], 16);
                    if (hi >= 0 && lo >= 0) {
                        sb.append((char) ((hi << 4) | lo));
                        pos += 3;
                        continue;
                    }
                }
                sb.append((char) b);
                pos++;
            }
            return new Name(sb.toString());
        }

        private PdfStr parseHexString() {
            pos++;
            StringBuilder hex = new StringBuilder();
            while (pos < limit && data[pos] != '>') {
                int b = data[pos] & 0xFF;
                if (!Character.isWhitespace((char) b)) hex.append((char) b);
                pos++;
            }
            if (pos < limit) pos++;
            if ((hex.length() & 1) == 1) hex.append('0');
            byte[] bytes = new byte[hex.length() / 2];
            for (int i = 0; i < bytes.length; i++) {
                int hi = Character.digit(hex.charAt(2 * i), 16);
                int lo = Character.digit(hex.charAt(2 * i + 1), 16);
                bytes[i] = (byte) (((hi < 0 ? 0 : hi) << 4) | (lo < 0 ? 0 : lo));
            }
            return new PdfStr(decodePdfString(bytes));
        }

        private PdfStr parseLiteralString() {
            pos++;
            StringBuilder raw = new StringBuilder();
            int depth = 1;
            while (pos < limit && depth > 0) {
                int b = data[pos] & 0xFF;
                pos++;
                if (b == '\\' && pos < limit) {
                    int e = data[pos] & 0xFF;
                    pos++;
                    switch (e) {
                        case 'n' -> raw.append('\n');
                        case 'r' -> raw.append('\r');
                        case 't' -> raw.append('\t');
                        case 'b' -> raw.append('\b');
                        case 'f' -> raw.append('\f');
                        case '(', ')', '\\' -> raw.append((char) e);
                        case '\r' -> { if (pos < limit && data[pos] == '\n') pos++; }
                        case '\n' -> { /* line continuation */ }
                        default -> {
                            if (e >= '0' && e <= '7') {
                                int value = e - '0';
                                for (int k = 0; k < 2 && pos < limit; k++) {
                                    int d = data[pos] & 0xFF;
                                    if (d < '0' || d > '7') break;
                                    value = value * 8 + (d - '0');
                                    pos++;
                                }
                                raw.append((char) value);
                            } else {
                                raw.append((char) e);
                            }
                        }
                    }
                } else if (b == '(') {
                    depth++;
                    raw.append('(');
                } else if (b == ')') {
                    depth--;
                    if (depth > 0) raw.append(')');
                } else {
                    raw.append((char) b);
                }
            }
            byte[] bytes = new byte[raw.length()];
            for (int i = 0; i < raw.length(); i++) bytes[i] = (byte) raw.charAt(i);
            return new PdfStr(decodePdfString(bytes));
        }

        private Object parseWordOrNumber() {
            int start = pos;
            while (pos < limit) {
                int b = data[pos] & 0xFF;
                if (b <= 32 || b == '(' || b == ')' || b == '<' || b == '>' || b == '[' || b == ']'
                        || b == '{' || b == '}' || b == '/' || b == '%') break;
                pos++;
            }
            if (start == pos) {
                pos++;
                return null;
            }
            String word = new String(data, start, pos - start, StandardCharsets.ISO_8859_1);
            if (word.equals("true")) return Boolean.TRUE;
            if (word.equals("false")) return Boolean.FALSE;
            if (word.equals("null")) return null;
            Integer firstInt = tryInt(word);
            if (firstInt != null) {
                int saved = pos;
                Object second = parseValue();
                Integer secondInt = second instanceof Integer i ? i : null;
                if (secondInt != null) {
                    Object third = parseValue();
                    if (third instanceof Keyword k && k.value().equals("R")) {
                        return new Ref(firstInt, secondInt);
                    }
                }
                pos = saved;
                return firstInt;
            }
            Double number = tryDouble(word);
            if (number != null) return number;
            return new Keyword(word);
        }

        private static Integer tryInt(String word) {
            try {
                return Integer.valueOf(word);
            } catch (NumberFormatException _) {
                return null;
            }
        }

        private static Double tryDouble(String word) {
            try {
                return Double.valueOf(word);
            } catch (NumberFormatException _) {
                return null;
            }
        }
    }

    record Keyword(String value) {}
}
