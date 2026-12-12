package stirling.software.jpdfium.text;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class UnicodeRecovery {

    /** One content-stream char code, in stream order */
    private record Code(String baseFont, int cid, FontPlan font) {}

    private static final class FontPlan {
        final boolean hasToUnicode;
        final int[] cidToGid;
        final Map<Integer, Integer> gidToUnicode;

        FontPlan(boolean hasToUnicode, int[] cidToGid, Map<Integer, Integer> gidToUnicode) {
            this.hasToUnicode = hasToUnicode;
            this.cidToGid = cidToGid;
            this.gidToUnicode = gidToUnicode;
        }

        Integer recover(int cid) {
            int gid = cidToGid != null && cid < cidToGid.length ? cidToGid[cid] : cid;
            if (gid <= 0) return null;
            return gidToUnicode.get(gid);
        }
    }

    private final List<List<Code>> pageCodes;

    private UnicodeRecovery(List<List<Code>> pageCodes) {
        this.pageCodes = pageCodes;
    }

    static boolean isPrivateUse(int cp) {
        return cp >= 0xE000 && cp <= 0xF8FF
                || cp >= 0xF0000 && cp <= 0xFFFFD
                || cp >= 0x100000 && cp <= 0x10FFFD;
    }

    static UnicodeRecovery parse(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return null;
        try {
            PdfRawObjects raw = PdfRawObjects.parse(bytes);
            List<Map<String, Object>> pages = pageDicts(raw);
            if (pages.isEmpty()) return null;
            Map<Integer, FontPlan> plansByObject = new HashMap<>();
            Map<String, FontPlan> plansByFontKey = new HashMap<>();
            List<List<Code>> all = new ArrayList<>(pages.size());
            for (Map<String, Object> page : pages) {
                all.add(pageCodes(raw, page, plansByObject, plansByFontKey));
            }
            return new UnicodeRecovery(all);
        } catch (RuntimeException _) {
            return null;
        }
    }

    List<TextChar> recoverPage(int pageIndex, List<TextChar> nativeChars) {
        if (pageIndex < 0 || pageIndex >= pageCodes.size()) return nativeChars;
        List<Code> codes = pageCodes.get(pageIndex);
        List<Integer> textIndexes = new ArrayList<>(nativeChars.size());
        for (int i = 0; i < nativeChars.size(); i++) {
            if (!isSyntheticSeparator(nativeChars.get(i))) textIndexes.add(i);
        }
        if (codes.size() != textIndexes.size()) return nativeChars;

        List<TextChar> recovered = null;
        for (int k = 0; k < codes.size(); k++) {
            Code code = codes.get(k);
            int at = textIndexes.get(k);
            TextChar ch = nativeChars.get(at);
            if (!fontMatches(code.baseFont(), ch.fontName())) return nativeChars;
            FontPlan plan = code.font();
            if (plan == null) continue;
            int cp = ch.unicode();
            boolean broken = isPrivateUse(cp) || !plan.hasToUnicode && cp == code.cid();
            if (!broken) continue;
            Integer fixed = plan.recover(code.cid());
            if (fixed == null || fixed == cp || isPrivateUse(fixed)) continue;
            if (recovered == null) recovered = new ArrayList<>(nativeChars);
            recovered.set(at, new TextChar(ch.index(), fixed, ch.x(), ch.y(), ch.width(), ch.height(),
                    ch.fontName(), ch.fontSize()));
        }
        return recovered != null ? recovered : nativeChars;
    }

    private static boolean isSyntheticSeparator(TextChar c) {
        return (c.unicode() == '\n' || c.unicode() == '\r')
                && (c.fontName() == null || c.fontName().isEmpty());
    }

    private static String stripSubsetPrefix(String name) {
        if (name == null) return null;
        int plus = name.indexOf('+');
        if (plus == 6) {
            boolean prefix = true;
            for (int i = 0; i < 6; i++) {
                prefix &= name.charAt(i) >= 'A' && name.charAt(i) <= 'Z';
            }
            if (prefix) return name.substring(7);
        }
        return name;
    }

    private static boolean fontMatches(String baseFont, String pdfiumName) {
        String a = stripSubsetPrefix(baseFont);
        String b = stripSubsetPrefix(pdfiumName);
        if (a == null || b == null) return false;
        return a.equals(b) || b.startsWith(a) || a.startsWith(b);
    }


    private static List<Map<String, Object>> pageDicts(PdfRawObjects raw) {
        Map<String, Object> catalog = null;
        for (int num : raw.objectNumbers()) {
            Map<String, Object> dict = raw.asDict(raw.get(num));
            if (dict != null && "Catalog".equals(nameOf(raw, dict.get("Type")))) {
                catalog = dict;
                break;
            }
        }
        if (catalog == null) return List.of();
        List<Map<String, Object>> out = new ArrayList<>();
        collectPages(raw, catalog.get("Pages"), out, 0);
        return out;
    }

    private static void collectPages(PdfRawObjects raw, Object node, List<Map<String, Object>> out, int depth) {
        if (node == null || depth > 32) return;
        Map<String, Object> dict = raw.asDict(node);
        if (dict == null) return;
        Object kids = raw.resolve(dict.get("Kids"));
        if (kids instanceof List<?> list) {
            for (Object kid : list) collectPages(raw, kid, out, depth + 1);
        } else {
            out.add(dict);
        }
    }

    private static Map<String, Object> resourcesOf(PdfRawObjects raw, Map<String, Object> page) {
        Map<String, Object> node = page;
        for (int hops = 0; node != null && hops < 16; hops++) {
            Map<String, Object> res = raw.asDict(node.get("Resources"));
            if (res != null) return res;
            node = raw.asDict(node.get("Parent"));
        }
        return null;
    }


    private static List<Code> pageCodes(PdfRawObjects raw, Map<String, Object> page,
            Map<Integer, FontPlan> plansByObject, Map<String, FontPlan> plansByFontKey) {
        Map<String, Object> resources = resourcesOf(raw, page);
        if (resources == null) return List.of();
        Map<String, Object> fonts = raw.asDict(resources.get("Font"));
        if (fonts == null) return List.of();

        Map<String, String> baseFontByResource = new HashMap<>();
        Map<String, FontPlan> planByResource = new HashMap<>();
        Map<String, Integer> widthByResource = new HashMap<>();
        for (Map.Entry<String, Object> e : fonts.entrySet()) {
            Map<String, Object> fontDict = raw.asDict(e.getValue());
            if (fontDict == null) continue;
            String baseFont = nameOf(raw, fontDict.get("BaseFont"));
            if (baseFont == null) continue;
            baseFontByResource.put(e.getKey(), baseFont);
            widthByResource.put(e.getKey(), "Type0".equals(nameOf(raw, fontDict.get("Subtype"))) ? 2 : 1);
            int ref = raw.refNum(e.getValue());
            FontPlan plan = ref > 0 ? plansByObject.get(ref) : null;
            if (plan == null && ref <= 0) plan = plansByFontKey.get(baseFont);
            if (plan == null) {
                plan = fontPlan(raw, fontDict);
                if (ref > 0) plansByObject.put(ref, plan);
                plansByFontKey.put(baseFont, plan);
            }
            if (plan != null) planByResource.put(e.getKey(), plan);
        }

        List<byte[]> streams = contentStreams(raw, page);
        if (streams.isEmpty()) return List.of();
        List<Code> codes = new ArrayList<>();
        for (byte[] stream : streams) {
            scanContent(stream, baseFontByResource, planByResource, widthByResource, codes);
        }
        return codes;
    }

    private static List<byte[]> contentStreams(PdfRawObjects raw, Map<String, Object> page) {
        Object contents = page.get("Contents");
        List<byte[]> out = new ArrayList<>();
        Object resolved = raw.resolve(contents);
        if (resolved instanceof List<?> list) {
            for (Object item : list) addStream(raw, item, out);
        } else {
            addStream(raw, contents, out);
        }
        return out;
    }

    private static void addStream(PdfRawObjects raw, Object refValue, List<byte[]> out) {
        int num = raw.refNum(refValue);
        PdfRawObjects.StreamObj stream = num > 0 ? raw.stream(num) : null;
        if (stream == null) return;
        byte[] decoded = stream.decoded();
        if (decoded != null) out.add(decoded);
    }

    /** Plan for a Type0 font dict, or null when recovery does not apply */
    private static FontPlan fontPlan(PdfRawObjects raw, Map<String, Object> fontDict) {
        if (!"Type0".equals(nameOf(raw, fontDict.get("Subtype")))) return null;
        String encoding = nameOf(raw, raw.resolve(fontDict.get("Encoding")));
        boolean identity = "Identity-H".equals(encoding) || "Identity-V".equals(encoding);
        if (!identity) return null;

        Object descendants = raw.resolve(fontDict.get("DescendantFonts"));
        if (!(descendants instanceof List<?> list) || list.isEmpty()) return null;
        Map<String, Object> cidFont = raw.asDict(list.getFirst());
        if (cidFont == null || !"CIDFontType2".equals(nameOf(raw, cidFont.get("Subtype")))) return null;

        int[] cidToGid = null;
        Object gidMap = cidFont.get("CIDToGIDMap");
        if (gidMap instanceof PdfRawObjects.Ref ref) {
            PdfRawObjects.StreamObj stream = raw.stream(ref.num());
            byte[] data = stream == null ? null : stream.decoded();
            if (data != null) {
                cidToGid = new int[data.length / 2];
                for (int i = 0; i < cidToGid.length; i++) {
                    cidToGid[i] = ((data[2 * i] & 0xFF) << 8) | data[2 * i + 1] & 0xFF;
                }
            }
        } else if (gidMap != null && !"Identity".equals(nameOf(raw, raw.resolve(gidMap)))) {
            return null;
        }

        Map<String, Object> descriptor = raw.asDict(cidFont.get("FontDescriptor"));
        if (descriptor == null) return null;
        byte[] program = fontProgram(raw, descriptor);
        if (program == null) return null;
        Map<Integer, Integer> inverse = TtfCmap.inverse(program);
        if (inverse.isEmpty()) return null;
        return new FontPlan(fontDict.containsKey("ToUnicode"), cidToGid, inverse);
    }

    private static byte[] fontProgram(PdfRawObjects raw, Map<String, Object> descriptor) {
        for (String key : new String[] {"FontFile2", "FontFile3", "FontFile"}) {
            Object value = descriptor.get(key);
            if (value instanceof PdfRawObjects.Ref ref) {
                PdfRawObjects.StreamObj stream = raw.stream(ref.num());
                if (stream != null) {
                    byte[] decoded = stream.decoded();
                    if (decoded != null) return decoded;
                }
            }
        }
        return null;
    }

    private static String nameOf(PdfRawObjects raw, Object value) {
        Object resolved = raw.resolve(value);
        return resolved instanceof PdfRawObjects.Name n ? n.value() : null;
    }


    private record OperandString(byte[] bytes) {}
    private record OperandArray(List<Object> items) {}
    private record OperandName(String name) {}

    private static void scanContent(byte[] data, Map<String, String> baseFontByResource,
            Map<String, FontPlan> planByResource, Map<String, Integer> widthByResource, List<Code> codes) {
        ContentCursor cur = new ContentCursor(data);
        List<Object> operands = new ArrayList<>();
        String currentFont = null;
        while (cur.hasNext()) {
            Object token = cur.next();
            if (token == null) continue;
            if (token instanceof ContentCursor.Operator op) {
                switch (op.text()) {
                    case "Tf" -> {
                        for (Object o : operands) {
                            if (o instanceof OperandName n) currentFont = n.name();
                        }
                    }
                    case "BT" -> currentFont = null;
                    case "Tj", "'" -> emitLastString(operands, currentFont, baseFontByResource, planByResource, widthByResource, codes);
                    case "\"" -> emitLastString(operands, currentFont, baseFontByResource, planByResource, widthByResource, codes);
                    case "TJ" -> {
                        for (Object o : operands) {
                            if (o instanceof OperandArray arr) {
                                for (Object item : arr.items()) {
                                    if (item instanceof OperandString s) {
                                        emitCodes(s.bytes(), currentFont, baseFontByResource, planByResource, widthByResource, codes);
                                    }
                                }
                            }
                        }
                    }
                    case "BI" -> cur.skipInlineImage();
                    default -> {}
                }
                operands.clear();
            } else {
                operands.add(token);
            }
        }
    }

    private static void emitLastString(List<Object> operands, String currentFont,
            Map<String, String> baseFontByResource, Map<String, FontPlan> planByResource,
            Map<String, Integer> widthByResource, List<Code> codes) {
        for (int i = operands.size() - 1; i >= 0; i--) {
            if (operands.get(i) instanceof OperandString s) {
                emitCodes(s.bytes(), currentFont, baseFontByResource, planByResource, widthByResource, codes);
                return;
            }
        }
    }

    private static void emitCodes(byte[] bytes, String resource, Map<String, String> baseFontByResource,
            Map<String, FontPlan> planByResource, Map<String, Integer> widthByResource, List<Code> codes) {
        if (resource == null) return;
        String baseFont = baseFontByResource.get(resource);
        if (baseFont == null) return;
        FontPlan plan = planByResource.get(resource);
        int width = widthByResource.getOrDefault(resource, 2);
        for (int i = 0; i + width <= bytes.length; i += width) {
            int cid = 0;
            for (int b = 0; b < width; b++) cid = cid << 8 | bytes[i + b] & 0xFF;
            codes.add(new Code(baseFont, cid, plan));
        }
    }

    /** Minimal content-stream tokenizer: strings, arrays, names, operators */
    private static final class ContentCursor {
        record Operator(String text) {}

        private final byte[] data;
        private int pos;

        ContentCursor(byte[] data) {
            this.data = data;
        }

        boolean hasNext() {
            skipWhitespaceAndComments();
            return pos < data.length;
        }

        Object next() {
            skipWhitespaceAndComments();
            if (pos >= data.length) return null;
            byte b = data[pos];
            if (b == '/') return readName();
            if (b == '<') {
                if (pos + 1 < data.length && data[pos + 1] == '<') return readDictSkip();
                return readHexString();
            }
            if (b == '(') return readLiteralString();
            if (b == '[') return readArray();
            if (b == ']') { pos++; return null; }
            return readWord();
        }

        void skipInlineImage() {
            String latin = new String(data, pos, data.length - pos, StandardCharsets.ISO_8859_1);
            int at = 0;
            while (at < latin.length()) {
                int ei = latin.indexOf("EI", at);
                if (ei < 0) { pos = data.length; return; }
                boolean before = ei > 0 && isDelimiter(latin.charAt(ei - 1));
                boolean after = ei + 2 >= latin.length() || isDelimiter(latin.charAt(ei + 2));
                if (before && after) {
                    pos += ei + 2;
                    return;
                }
                at = ei + 2;
            }
            pos = data.length;
        }

        private Object readDictSkip() {
            int depth = 0;
            while (pos < data.length) {
                if (data[pos] == '<' && pos + 1 < data.length && data[pos + 1] == '<') {
                    depth++;
                    pos += 2;
                } else if (data[pos] == '>' && pos + 1 < data.length && data[pos + 1] == '>') {
                    depth--;
                    pos += 2;
                    if (depth == 0) break;
                } else if (data[pos] == '(') {
                    readLiteralString();
                } else {
                    pos++;
                }
            }
            return new OperandName("");
        }

        private Object readArray() {
            pos++;
            List<Object> items = new ArrayList<>();
            while (hasNext()) {
                if (data[pos] == ']') { pos++; break; }
                Object token = next();
                if (token != null) items.add(token);
            }
            return new OperandArray(items);
        }

        private OperandName readName() {
            pos++;
            int start = pos;
            while (pos < data.length && !isDelimiter(data[pos])) pos++;
            return new OperandName(new String(data, start, pos - start, StandardCharsets.ISO_8859_1));
        }

        private OperandString readHexString() {
            pos++;
            StringBuilder hex = new StringBuilder();
            while (pos < data.length && data[pos] != '>') {
                byte b = data[pos++];
                if (!isWhitespace(b)) hex.append((char) b);
            }
            if (pos < data.length) pos++;
            int n = hex.length() / 2;
            byte[] bytes = new byte[n];
            for (int i = 0; i < n; i++) {
                bytes[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
            }
            return new OperandString(bytes);
        }

        private OperandString readLiteralString() {
            pos++;
            List<Byte> out = new ArrayList<>();
            int depth = 1;
            while (pos < data.length && depth > 0) {
                byte b = data[pos++];
                if (b == '\\') {
                    if (pos >= data.length) break;
                    byte e = data[pos++];
                    switch (e) {
                        case 'n' -> out.add((byte) '\n');
                        case 'r' -> out.add((byte) '\r');
                        case 't' -> out.add((byte) '\t');
                        case 'b' -> out.add((byte) '\b');
                        case 'f' -> out.add((byte) '\f');
                        case '(', ')', '\\' -> out.add(e);
                        default -> {
                            if (e >= '0' && e <= '7') {
                                int value = e - '0';
                                for (int k = 0; k < 2 && pos < data.length && data[pos] >= '0' && data[pos] <= '7'; k++) {
                                    value = value * 8 + data[pos++] - '0';
                                }
                                out.add((byte) value);
                            } else {
                                out.add(e);
                            }
                        }
                    }
                } else if (b == '(') {
                    depth++;
                    out.add(b);
                } else if (b == ')') {
                    depth--;
                    if (depth > 0) out.add(b);
                } else {
                    out.add(b);
                }
            }
            byte[] bytes = new byte[out.size()];
            for (int i = 0; i < bytes.length; i++) bytes[i] = out.get(i);
            return new OperandString(bytes);
        }

        private Object readWord() {
            int start = pos;
            while (pos < data.length && !isDelimiter(data[pos])) pos++;
            if (start == pos) { pos++; return null; }
            String word = new String(data, start, pos - start, StandardCharsets.ISO_8859_1);
            if (isNumber(word)) return word;
            return new Operator(word);
        }

        private boolean isNumber(String word) {
            if (word.isEmpty()) return false;
            for (int i = 0; i < word.length(); i++) {
                char c = word.charAt(i);
                if (!(c >= '0' && c <= '9' || c == '-' || c == '+' || c == '.')) return false;
            }
            return true;
        }

        private void skipWhitespaceAndComments() {
            while (pos < data.length) {
                byte b = data[pos];
                if (isWhitespace(b)) {
                    pos++;
                } else if (b == '%') {
                    while (pos < data.length && data[pos] != '\n' && data[pos] != '\r') pos++;
                } else {
                    break;
                }
            }
        }

        private static boolean isWhitespace(byte b) {
            return b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32;
        }

        private static boolean isDelimiter(byte b) {
            return isWhitespace(b) || b == '(' || b == ')' || b == '<' || b == '>' || b == '[' || b == ']'
                    || b == '{' || b == '}' || b == '/' || b == '%';
        }

        private static boolean isDelimiter(char c) {
            return c <= 32 || c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']' || c == '/';
        }
    }


    private static final class TtfCmap {

        private static final int[][] PREFERENCE = {
            {3, 10}, {0, 4}, {3, 1}, {0, 3}, {0, 2}, {0, 1}, {0, 0}, {1, 0}
        };

        private TtfCmap() {}

        static Map<Integer, Integer> inverse(byte[] font) {
            try {
                return parse(font);
            } catch (RuntimeException _) {
                return Map.of();
            }
        }

        private static Map<Integer, Integer> parse(byte[] font) {
            if (font.length < 12) return Map.of();
            ByteBuffer buf = ByteBuffer.wrap(font).order(ByteOrder.BIG_ENDIAN);
            int version = buf.getInt(0);
            if (version != 0x00010000 && version != 0x4F54544F && version != 0x74727565 && version != 0x74746366) {
                return Map.of();
            }
            int numTables = buf.getShort(4) & 0xFFFF;
            int cmapOffset = -1;
            for (int i = 0; i < numTables; i++) {
                int at = 12 + i * 16;
                if (at + 16 > font.length) break;
                if (buf.getInt(at) == 0x636D6170) cmapOffset = buf.getInt(at + 8);
            }
            if (cmapOffset < 0 || cmapOffset + 4 > font.length) return Map.of();
            int numSub = buf.getShort(cmapOffset + 2) & 0xFFFF;

            int bestOffset = -1;
            int bestFormat = -1;
            int bestRank = Integer.MAX_VALUE;
            for (int s = 0; s < numSub; s++) {
                int at = cmapOffset + 4 + s * 8;
                if (at + 8 > font.length) break;
                int platform = buf.getShort(at) & 0xFFFF;
                int encoding = buf.getShort(at + 2) & 0xFFFF;
                int subOffset = buf.getInt(at + 4);
                if (subOffset <= 0 || cmapOffset + subOffset + 2 > font.length) continue;
                int format = buf.getShort(cmapOffset + subOffset) & 0xFFFF;
                if (format != 4 && format != 12) continue;
                int rank = PREFERENCE.length;
                for (int r = 0; r < PREFERENCE.length; r++) {
                    if (PREFERENCE[r][0] == platform && PREFERENCE[r][1] == encoding) rank = r;
                }
                if (rank < bestRank) {
                    bestRank = rank;
                    bestOffset = cmapOffset + subOffset;
                    bestFormat = format;
                }
            }
            if (bestOffset < 0) return Map.of();
            return bestFormat == 12 ? parseFormat12(buf, bestOffset, font.length)
                    : parseFormat4(buf, bestOffset, font.length);
        }

        private static void offer(Map<Integer, Integer> inverse, int gid, int cp) {
            if (gid <= 0 || cp <= 0 || cp > 0x10FFFF || isPrivateUse(cp)) return;
            inverse.putIfAbsent(gid, cp);
        }

        private static Map<Integer, Integer> parseFormat12(ByteBuffer buf, int base, int length) {
            Map<Integer, Integer> inverse = new LinkedHashMap<>();
            int groups = buf.getInt(base + 12);
            if (groups < 0 || groups > 0x100000) return inverse;
            for (int g = 0; g < groups; g++) {
                int at = base + 16 + g * 12;
                if (at + 12 > length) break;
                int start = buf.getInt(at);
                int end = buf.getInt(at + 4);
                int gid = buf.getInt(at + 8);
                if (end < start || end - start > 0x110000) continue;
                for (int cp = start; cp <= end; cp++) {
                    offer(inverse, gid, cp);
                    gid++;
                }
            }
            return inverse.isEmpty() ? Map.of() : Collections.unmodifiableMap(inverse);
        }

        private static Map<Integer, Integer> parseFormat4(ByteBuffer buf, int base, int length) {
            Map<Integer, Integer> inverse = new LinkedHashMap<>();
            int segCount = (buf.getShort(base + 6) & 0xFFFF) / 2;
            int endAt = base + 14;
            int startAt = endAt + segCount * 2 + 2;
            int deltaAt = startAt + segCount * 2;
            int rangeAt = deltaAt + segCount * 2;
            if (segCount <= 0 || rangeAt + segCount * 2 > length) return inverse;
            for (int s = 0; s < segCount; s++) {
                int end = buf.getShort(endAt + s * 2) & 0xFFFF;
                int start = buf.getShort(startAt + s * 2) & 0xFFFF;
                int delta = buf.getShort(deltaAt + s * 2);
                int rangeOffset = buf.getShort(rangeAt + s * 2) & 0xFFFF;
                if (start == 0xFFFF && end == 0xFFFF) continue;
                if (end < start || end - start > 0x10000) continue;
                for (int cp = start; cp <= end; cp++) {
                    int gid;
                    if (rangeOffset == 0) {
                        gid = (cp + delta) & 0xFFFF;
                    } else {
                        int glyphAt = rangeAt + s * 2 + rangeOffset + (cp - start) * 2;
                        if (glyphAt + 2 > length) break;
                        int mapped = buf.getShort(glyphAt) & 0xFFFF;
                        gid = mapped == 0 ? 0 : (mapped + delta) & 0xFFFF;
                    }
                    offer(inverse, gid, cp);
                }
            }
            return inverse.isEmpty() ? Map.of() : Collections.unmodifiableMap(inverse);
        }
    }
}
