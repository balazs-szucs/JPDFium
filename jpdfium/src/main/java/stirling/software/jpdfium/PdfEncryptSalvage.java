package stirling.software.jpdfium;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Best-effort repair of a defective Standard encryption dictionary, applied only
 * after the native open has already failed.
 *
 * <p>PDFium rejects (as a password error) documents whose {@code /Encrypt}
 * dictionary omits {@code /V} or {@code /R}, omits {@code /Length} on a V=2
 * handler, or omits/mismatches {@code /StmF}/{@code /StrF} against its
 * {@code /CF} crypt filters - even when the supplied password is correct.
 * Other readers recover these files: MuPDF guesses a missing revision from
 * {@code /V}, and qpdf accepts a missing {@code /StrF} and a missing V=2
 * {@code /Length}. This class makes the same determinations in Java - the
 * {@code /V}&harr;{@code /R} correspondence and a sole crypt filter are not
 * guesses - and appends an incremental update overriding the encryption
 * object with the corrected dictionary. Nothing is rewritten when no defect
 * is found, and callers rethrow the original failure when no candidate opens,
 * so salvage can never turn a readable document into a different one.
 */
final class PdfEncryptSalvage {

    /** Salvage materialises the whole document on the heap; refuse absurd inputs. */
    static final long MAX_SALVAGE_BYTES = 256L << 20;

    private static final Pattern ENCRYPT_REF = Pattern.compile("/Encrypt\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern ROOT_REF = Pattern.compile("/Root\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern INFO_REF = Pattern.compile("/Info\\s+(\\d+)\\s+(\\d+)\\s+R");
    private static final Pattern ID_VALUE = Pattern.compile("/ID\\s*(\\[[^\\]]*\\])");
    private static final Pattern SIZE_VALUE = Pattern.compile("/Size\\s+(\\d+)");
    private static final Pattern STARTXREF = Pattern.compile("startxref\\s+(\\d+)");
    private static final Pattern OBJECT_HEADER = Pattern.compile("(\\d+)\\s+(\\d+)\\s+obj\\b");

    private PdfEncryptSalvage() {}

    private record DictEntry(String key, int valueStart, int valueEnd, String value) {}

    /**
     * Returns candidate byte strings (original bytes plus an incremental
     * encryption-dictionary fix), in the order they should be tried, or an
     * empty list when no unambiguous defect was found. More than one candidate
     * is returned only for a missing V=2 {@code /Length}, where both 128 and
     * 40 bits are plausible; authentication decides between them.
     */
    static List<byte[]> candidates(byte[] data) {
        if (data == null || data.length < 8 || data.length > MAX_SALVAGE_BYTES) {
            return List.of();
        }
        String text = new String(data, StandardCharsets.ISO_8859_1);

        Matcher encryptRef = last(ENCRYPT_REF, text);
        if (encryptRef == null) {
            return List.of();
        }
        int encryptNumber = Integer.parseInt(encryptRef.group(1));

        // Locate the last revision of the encryption object by scanning object
        // headers. A dictionary compressed into an object stream is invisible
        // to this scan and yields no candidates (the native parser handles
        // that layout itself).
        int encryptGeneration = -1;
        int bodyStart = -1;
        int maxObject = 0;
        Matcher objects = OBJECT_HEADER.matcher(text);
        while (objects.find()) {
            int number = Integer.parseInt(objects.group(1));
            int generation = Integer.parseInt(objects.group(2));
            if (number > maxObject) {
                maxObject = number;
            }
            if (number == encryptNumber) {
                encryptGeneration = generation;
                bodyStart = objects.end();
            }
        }
        if (bodyStart < 0) {
            return List.of();
        }
        int dictStart = text.indexOf("<<", bodyStart);
        int bodyEnd = text.indexOf("endobj", bodyStart);
        if (dictStart < 0 || (bodyEnd >= 0 && bodyEnd < dictStart)) {
            return List.of();
        }
        int dictEnd = dictTokenEnd(text, dictStart);
        if (dictEnd < 0) {
            return List.of();
        }
        String dict = text.substring(dictStart, dictEnd);
        Map<String, DictEntry> entries = topLevelEntries(dict);
        if (!entries.containsKey("Filter") && !entries.containsKey("CF")) {
            return List.of();
        }

        Map<String, String> fixes = new LinkedHashMap<>();
        Integer version = intValue(entries.get("V"));
        Integer revision = intValue(entries.get("R"));
        Integer length = intValue(entries.get("Length"));

        if (version == null && revision != null) {
            Integer inferred = switch (revision) {
                case 2 -> 1;
                case 3 -> 2;
                case 4 -> 4;
                case 5, 6 -> 5;
                default -> null;
            };
            if (inferred != null) {
                fixes.put("V", inferred.toString());
                version = inferred;
            }
        }
        if (revision == null && version != null) {
            // V=5 covers both R=5 and R=6, so it cannot be inferred safely.
            Integer inferred = switch (version) {
                case 1 -> 2;
                case 2 -> 3;
                case 4 -> 4;
                default -> null;
            };
            if (inferred != null) {
                fixes.put("R", inferred.toString());
            }
        }

        List<Integer> lengthCandidates = null;
        if (length == null) {
            if (version != null && version == 1) {
                lengthCandidates = List.of(40);
            } else if (version != null && version == 2) {
                lengthCandidates = List.of(128, 40);
            } else if (version != null && version == 4) {
                Integer bits = cfKeyBits(entries);
                lengthCandidates = List.of(bits != null ? bits : 128);
            }
            if (lengthCandidates != null) {
                fixes.put("Length", lengthCandidates.get(0).toString());
            }
        }

        fixCryptFilters(entries, fixes);

        if (fixes.isEmpty()) {
            return List.of();
        }

        Matcher rootRef = last(ROOT_REF, text);
        Matcher prev = last(STARTXREF, text);
        if (rootRef == null || prev == null) {
            return List.of();
        }
        long prevOffset = Long.parseLong(prev.group(1));
        if (prevOffset <= 0 || prevOffset >= data.length) {
            return List.of();
        }
        Matcher infoRef = last(INFO_REF, text);
        Matcher idValue = last(ID_VALUE, text);
        Matcher sizeValue = last(SIZE_VALUE, text);
        int size = Math.max(maxObject, encryptNumber) + 1;
        if (sizeValue != null) {
            size = Math.max(size, Integer.parseInt(sizeValue.group(1)));
        }

        List<byte[]> result = new ArrayList<>();
        List<Integer> lengths = lengthCandidates == null ? List.of() : lengthCandidates;
        if (lengths.isEmpty()) {
            Map<String, String> fixCopy = new LinkedHashMap<>(fixes);
            result.add(appendFix(data, dict, entries, fixCopy, encryptNumber, encryptGeneration,
                    rootRef, infoRef, idValue, size, prevOffset));
        } else {
            for (Integer bits : lengths) {
                Map<String, String> fixCopy = new LinkedHashMap<>(fixes);
                fixCopy.put("Length", bits.toString());
                result.add(appendFix(data, dict, entries, fixCopy, encryptNumber, encryptGeneration,
                        rootRef, infoRef, idValue, size, prevOffset));
            }
        }
        return result;
    }

    /** Fills or substitutes /StmF and /StrF from the defined crypt filters. */
    private static void fixCryptFilters(Map<String, DictEntry> entries, Map<String, String> fixes) {
        DictEntry cf = entries.get("CF");
        if (cf == null || !cf.value().startsWith("<<")) {
            return;
        }
        Map<String, DictEntry> filters = topLevelEntries(cf.value());
        if (filters.isEmpty()) {
            return;
        }
        Map<String, String> methods = new LinkedHashMap<>();
        for (Map.Entry<String, DictEntry> filter : filters.entrySet()) {
            DictEntry method = topLevelEntries(filter.getValue().value()).get("CFM");
            methods.put(filter.getKey(), method == null ? null : stripSlash(method.value()));
        }
        String streams = nameValue(entries.get("StmF"));
        String strings = nameValue(entries.get("StrF"));
        String preferred = preferredFilter(filters, methods, streams, strings);
        if (preferred == null) {
            return;
        }
        if (!isUsable(streams, filters, methods) && !("/" + preferred).equals(
                entries.get("StmF") == null ? null : entries.get("StmF").value().trim())) {
            fixes.put("StmF", "/" + preferred);
        }
        if (!isUsable(strings, filters, methods) && !("/" + preferred).equals(
                entries.get("StrF") == null ? null : entries.get("StrF").value().trim())) {
            fixes.put("StrF", "/" + preferred);
        }
    }

    private static String preferredFilter(Map<String, DictEntry> filters,
            Map<String, String> methods, String streams, String strings) {
        if (filters.size() == 1) {
            return filters.keySet().iterator().next();
        }
        if (isUsable(streams, filters, methods)) {
            return streams;
        }
        if (isUsable(strings, filters, methods)) {
            return strings;
        }
        for (Map.Entry<String, String> method : methods.entrySet()) {
            if (!"None".equals(method.getValue())) {
                return method.getKey();
            }
        }
        return null;
    }

    /** A filter reference is usable only when defined in /CF with a real method. */
    private static boolean isUsable(String name, Map<String, DictEntry> filters,
            Map<String, String> methods) {
        return name != null && filters.containsKey(name) && !"None".equals(methods.get(name));
    }

    /** Top-level /Length for V=4 is the crypt filter key length, in bits. */
    private static Integer cfKeyBits(Map<String, DictEntry> entries) {
        DictEntry cf = entries.get("CF");
        if (cf == null || !cf.value().startsWith("<<")) {
            return null;
        }
        for (DictEntry filter : topLevelEntries(cf.value()).values()) {
            Integer bytes = intValue(topLevelEntries(filter.value()).get("Length"));
            if (bytes != null) {
                return bytes * 8;
            }
        }
        return null;
    }

    private static byte[] appendFix(byte[] data, String dict, Map<String, DictEntry> entries,
            Map<String, String> fixes, int encryptNumber, int encryptGeneration,
            Matcher rootRef, Matcher infoRef, Matcher idValue, int size, long prevOffset) {
        String corrected = applyFixes(dict, entries, fixes);
        StringBuilder update = new StringBuilder();
        update.append('\n');
        long objectOffset = (long) data.length + update.length();
        update.append(encryptNumber).append(' ').append(encryptGeneration).append(" obj\n");
        update.append(corrected).append("\nendobj\n");
        long xrefOffset = (long) data.length + update.length();
        update.append("xref\n").append(encryptNumber).append(" 1\n");
        update.append(String.format("%010d %05d n \n", objectOffset, encryptGeneration));
        update.append("trailer\n<< /Size ").append(size);
        update.append(" /Root ").append(rootRef.group(1)).append(' ').append(rootRef.group(2)).append(" R");
        if (infoRef != null) {
            update.append(" /Info ").append(infoRef.group(1)).append(' ').append(infoRef.group(2)).append(" R");
        }
        update.append(" /Encrypt ").append(encryptNumber).append(' ').append(encryptGeneration).append(" R");
        if (idValue != null) {
            update.append(" /ID ").append(idValue.group(1).replaceAll("\\s+", ""));
        }
        update.append(" /Prev ").append(prevOffset).append(" >>\n");
        update.append("startxref\n").append(xrefOffset).append("\n%%EOF\n");

        byte[] original = data;
        byte[] tail = update.toString().getBytes(StandardCharsets.ISO_8859_1);
        byte[] result = new byte[original.length + tail.length];
        System.arraycopy(original, 0, result, 0, original.length);
        System.arraycopy(tail, 0, result, original.length, tail.length);
        return result;
    }

    /** Replaces present values in place and inserts absent keys before the closing >>. */
    private static String applyFixes(String dict, Map<String, DictEntry> entries,
            Map<String, String> fixes) {
        StringBuilder out = new StringBuilder(dict);
        List<DictEntry> present = new ArrayList<>();
        for (String key : fixes.keySet()) {
            DictEntry entry = entries.get(key);
            if (entry != null) {
                present.add(entry);
            }
        }
        present.sort((a, b) -> Integer.compare(b.valueStart(), a.valueStart()));
        for (DictEntry entry : present) {
            out.replace(entry.valueStart(), entry.valueEnd(), fixes.get(entry.key()));
        }
        StringBuilder inserts = new StringBuilder();
        for (Map.Entry<String, String> fix : fixes.entrySet()) {
            if (!entries.containsKey(fix.getKey())) {
                inserts.append('/').append(fix.getKey()).append(' ').append(fix.getValue()).append(' ');
            }
        }
        if (inserts.length() > 0) {
            int close = out.lastIndexOf(">>");
            out.insert(close, inserts);
        }
        return out.toString();
    }

    /**
     * Parses the entries of one dictionary level. Keys are returned in order;
     * values keep their raw token text so untouched entries survive verbatim.
     */
    private static Map<String, DictEntry> topLevelEntries(String dict) {
        Map<String, DictEntry> entries = new LinkedHashMap<>();
        int[] pos = {0};
        if (dict.startsWith("<<")) {
            pos[0] = 2;
        }
        while (pos[0] < dict.length()) {
            skipTrivia(dict, pos);
            if (pos[0] >= dict.length() || dict.startsWith(">>", pos[0])) {
                break;
            }
            if (dict.charAt(pos[0]) != '/') {
                break;
            }
            int keyStart = pos[0] + 1;
            int keyEnd = keyStart;
            while (keyEnd < dict.length() && !isDelimiter(dict.charAt(keyEnd))) {
                keyEnd++;
            }
            String key = dict.substring(keyStart, keyEnd);
            pos[0] = keyEnd;
            skipTrivia(dict, pos);
            int valueStart = pos[0];
            int valueEnd = valueTokenEnd(dict, valueStart);
            if (valueEnd < 0) {
                break;
            }
            entries.put(key, new DictEntry(key, valueStart, valueEnd, dict.substring(valueStart, valueEnd)));
            pos[0] = valueEnd;
        }
        return entries;
    }

    private static int valueTokenEnd(String text, int start) {
        if (start >= text.length()) {
            return -1;
        }
        char first = text.charAt(start);
        if (first == '/') {
            int end = start + 1;
            while (end < text.length() && !isDelimiter(text.charAt(end))) {
                end++;
            }
            return end;
        }
        if (first == '<' && start + 1 < text.length() && text.charAt(start + 1) == '<') {
            return dictTokenEnd(text, start);
        }
        if (first == '<') {
            int end = text.indexOf('>', start);
            return end < 0 ? -1 : end + 1;
        }
        if (first == '(') {
            return literalStringEnd(text, start);
        }
        if (first == '[') {
            int depth = 0;
            int i = start;
            while (i < text.length()) {
                char c = text.charAt(i);
                if (c == '(') {
                    i = literalStringEnd(text, i);
                    continue;
                }
                if (c == '[') {
                    depth++;
                } else if (c == ']') {
                    depth--;
                    if (depth == 0) {
                        return i + 1;
                    }
                }
                i++;
            }
            return -1;
        }
        int end = start;
        while (end < text.length() && !isDelimiter(text.charAt(end))) {
            end++;
        }
        return end;
    }

    /** End (exclusive) of the dictionary token starting at {@code start}. */
    private static int dictTokenEnd(String text, int start) {
        int depth = 0;
        int i = start;
        while (i < text.length()) {
            if (text.startsWith("<<", i)) {
                depth++;
                i += 2;
            } else if (text.startsWith(">>", i)) {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
            } else if (text.charAt(i) == '(') {
                i = literalStringEnd(text, i);
                if (i < 0) {
                    return -1;
                }
            } else if (text.charAt(i) == '<') {
                int end = text.indexOf('>', i);
                if (end < 0) {
                    return -1;
                }
                i = end + 1;
            } else {
                i++;
            }
        }
        return -1;
    }

    private static int literalStringEnd(String text, int start) {
        int depth = 0;
        int i = start;
        while (i < text.length()) {
            char c = text.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
            i++;
        }
        return -1;
    }

    private static void skipTrivia(String text, int[] pos) {
        while (pos[0] < text.length()) {
            char c = text.charAt(pos[0]);
            if (c <= ' ' || c == '%') {
                if (c == '%') {
                    while (pos[0] < text.length() && text.charAt(pos[0]) != '\n') {
                        pos[0]++;
                    }
                } else {
                    pos[0]++;
                }
            } else {
                return;
            }
        }
    }

    private static boolean isDelimiter(char c) {
        return c <= ' ' || c == '(' || c == ')' || c == '<' || c == '>' || c == '[' || c == ']'
                || c == '{' || c == '}' || c == '/' || c == '%';
    }

    private static Integer intValue(DictEntry entry) {
        if (entry == null) {
            return null;
        }
        try {
            return Integer.valueOf(entry.value().trim());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String nameValue(DictEntry entry) {
        return entry == null ? null : stripSlash(entry.value());
    }

    private static String stripSlash(String value) {
        String trimmed = value.trim();
        return trimmed.startsWith("/") ? trimmed.substring(1) : trimmed;
    }

    private static Matcher last(Pattern pattern, String text) {
        Matcher matcher = pattern.matcher(text);
        int foundStart = -1;
        while (matcher.find()) {
            foundStart = matcher.start();
        }
        if (foundStart < 0) {
            return null;
        }
        Matcher result = pattern.matcher(text);
        result.find(foundStart);
        return result;
    }
}
