package stirling.software.jpdfium.text;

import stirling.software.jpdfium.doc.Annotation;
import stirling.software.jpdfium.doc.AnnotationType;
import stirling.software.jpdfium.doc.PdfAnnotations;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.text.PdfRawObjects.Cursor;
import stirling.software.jpdfium.text.PdfRawObjects.Keyword;
import stirling.software.jpdfium.text.PdfRawObjects.Name;
import stirling.software.jpdfium.text.PdfRawObjects.PdfStr;
import stirling.software.jpdfium.text.PdfRawObjects.StreamObj;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class AnnotationTextRecovery {

    private static final float DEFAULT_SIZE = 12f;
    private static final int FLAG_INVISIBLE = 0x01;
    private static final int FLAG_HIDDEN = 0x02;
    private static final int FLAG_NO_VIEW = 0x20;
    private static final int FIELD_FLAG_PASSWORD = 1 << 13;

    private final PdfRawObjects objects;

    AnnotationTextRecovery(PdfRawObjects objects) {
        this.objects = objects;
    }

    /** Synthetic chars for one page's annotations, at their rect placements */
    List<TextChar> syntheticChars(MemorySegment rawPage, int pageIndex) {
        List<Annotation> annotations = PdfAnnotations.list(rawPage);
        List<TextChar> out = new ArrayList<>();
        for (Annotation annotation : annotations) {
            if (annotation.type() != AnnotationType.FREETEXT
                    && annotation.type() != AnnotationType.WIDGET) continue;
            if ((annotation.flags() & (FLAG_INVISIBLE | FLAG_HIDDEN | FLAG_NO_VIEW)) != 0) continue;
            try {
                out.addAll(charsFor(rawPage, annotation));
            } catch (RuntimeException _) {
            }
        }
        return out;
    }

    private List<TextChar> charsFor(MemorySegment rawPage, Annotation annotation) {
        int objectNumber = safeObjectNumber(rawPage, annotation.index());
        Map<String, Object> dict = objectNumber > 0 ? objects.asDict(objectNumber) : null;
        boolean hasAppearance = dict != null
                ? objects.resolve(dict.get("AP")) != null
                : safeHasAppearance(rawPage, annotation.index());

        if (hasAppearance) {
            List<TextChar> fromAppearance = appearanceChars(dict, annotation.rect());
            if (!fromAppearance.isEmpty()) return fromAppearance;
        }

        if (annotation.type() == AnnotationType.FREETEXT) {
            String text = annotation.contents().orElseGet(() -> stringAt(dict, "Contents"));
            if (text == null || text.isBlank()) return List.of();
            float size = daSize(dict, DEFAULT_SIZE);
            return layoutWrapped(text, annotation.rect(), size);
        }

        FieldView field = fieldView(dict, rawPage, annotation.index());
        if (field == null || field.value() == null || field.value().isBlank()) return List.of();
        if ((field.flags() & FIELD_FLAG_PASSWORD) != 0) return List.of();
        if (!field.type().equals("Tx") && !field.type().equals("Ch")) return List.of();
        return layoutWrapped(field.value(), annotation.rect(), field.daSize());
    }

    private record FieldView(String type, String value, int flags, float daSize) {}

    private FieldView fieldView(Map<String, Object> widget, MemorySegment rawPage, int index) {
        String type = null;
        String value = null;
        int flags = 0;
        float size = DEFAULT_SIZE;
        Map<String, Object> node = widget;
        for (int hops = 0; node != null && hops < 16; hops++) {
            if (type == null) {
                Object ft = objects.resolve(node.get("FT"));
                if (ft instanceof Name n) type = n.value();
            }
            if (value == null) value = stringOrFirstOfArray(node.get("V"));
            Integer ff = objects.asInt(node.get("Ff"));
            if (ff != null) flags = ff;
            if (size == DEFAULT_SIZE) {
                String da = objects.asString(node.get("DA"));
                if (da != null) size = daSize(da, DEFAULT_SIZE);
            }
            node = objects.asDict(node.get("Parent"));
        }
        if (value == null) {
            value = PdfAnnotations.getStringValue(rawPage, index, "V").orElse(null);
        }
        return new FieldView(type == null ? "" : type, value, flags, size);
    }

    private String stringOrFirstOfArray(Object value) {
        Object resolved = objects.resolve(value);
        if (resolved instanceof PdfStr s) return s.value();
        if (resolved instanceof List<?> list) {
            for (Object item : list) {
                String s = stringOrFirstOfArray(item);
                if (s != null) return s;
            }
        }
        return null;
    }

    private String stringAt(Map<String, Object> dict, String key) {
        return dict == null ? null : objects.asString(dict.get(key));
    }

    private int safeObjectNumber(MemorySegment rawPage, int index) {
        try {
            return PdfAnnotations.objectNumber(rawPage, index);
        } catch (RuntimeException _) {
            return 0;
        }
    }

    private boolean safeHasAppearance(MemorySegment rawPage, int index) {
        try {
            return PdfAnnotations.hasAppearance(rawPage, index);
        } catch (RuntimeException _) {
            return false;
        }
    }


    private List<TextChar> appearanceChars(Map<String, Object> annotDict, Rect rect) {
        if (annotDict == null) return List.of();
        Map<String, Object> ap = objects.asDict(annotDict.get("AP"));
        if (ap == null) return List.of();
        Object normal = ap.get("N");
        int streamNum = objects.refNum(normal);
        StreamObj stream = streamNum >= 0 ? objects.stream(streamNum) : null;
        if (stream == null && objects.resolve(normal) instanceof Map) {
            return List.of();
        }
        if (stream == null) return List.of();
        byte[] content = stream.decoded();
        if (content == null) return List.of();
        return appearanceTextChars(content, rect);
    }

    private List<TextChar> appearanceTextChars(byte[] content, Rect rect) {
        List<TextChar> out = new ArrayList<>();
        List<Object> operands = new ArrayList<>();
        double tdX = 0;
        double tdY = 0;
        float size = DEFAULT_SIZE;
        Cursor cursor = new Cursor(content, 0, content.length);
        int guard = 0;
        while (!cursor.atEnd() && guard++ < 1_000_000) {
            Object token = cursor.parseValue();
            if (token == null) {
                operands.clear();
                continue;
            }
            if (!(token instanceof Keyword op)) {
                operands.add(token);
                continue;
            }
            switch (op.value()) {
                case "Tf" -> {
                    if (operands.size() >= 2 && operands.get(1) instanceof Number n) {
                        size = n.floatValue() > 0 ? n.floatValue() : DEFAULT_SIZE;
                    }
                }
                case "Td", "TD" -> {
                    double[] m = lastNumbers(operands, 2);
                    if (m != null) {
                        tdX = m[0];
                        tdY = m[1];
                    }
                }
                case "Tj", "'", "\"" -> {
                    String shown = stringOperand(operands);
                    if (shown != null) appendFragment(out, shown, rect, tdX, tdY, size);
                }
                case "TJ" -> {
                    StringBuilder shown = new StringBuilder();
                    if (!operands.isEmpty() && operands.get(operands.size() - 1) instanceof List<?> arr) {
                        for (Object item : arr) {
                            if (item instanceof PdfStr s) shown.append(s.value());
                        }
                    }
                    if (!shown.isEmpty()) appendFragment(out, shown.toString(), rect, tdX, tdY, size);
                }
                default -> { }
            }
            operands.clear();
        }
        return out;
    }

    private static void appendFragment(List<TextChar> out, String text, Rect rect,
                                       double tdX, double tdY, float size) {
        String cleaned = text.replace('\r', ' ').replace('\n', ' ');
        float charW = 0.5f * size;
        float x = rect.x() + (float) tdX;
        float y = rect.y() + (float) tdY - 0.2f * size;
        int at = 0;
        int slot = 0;
        while (at < cleaned.length()) {
            int cp = cleaned.codePointAt(at);
            out.add(new TextChar(-1, cp, x + charW * slot, y, charW, 0.8f * size, "AnnotationAppearance", size));
            at = cleaned.offsetByCodePoints(at, 1);
            slot++;
        }
    }

    private static String stringOperand(List<Object> operands) {
        for (int i = operands.size() - 1; i >= 0; i--) {
            if (operands.get(i) instanceof PdfStr s) return s.value();
        }
        return null;
    }

    private static double[] lastNumbers(List<Object> operands, int count) {
        if (operands.size() < count) return null;
        double[] out = new double[count];
        for (int i = 0; i < count; i++) {
            Object v = operands.get(operands.size() - count + i);
            if (v instanceof Number n) out[i] = n.doubleValue();
            else return null;
        }
        return out;
    }


    private float daSize(Map<String, Object> dict, float fallback) {
        String da = dict == null ? null : objects.asString(dict.get("DA"));
        return da == null ? fallback : daSize(da, fallback);
    }

    static float daSize(String da, float fallback) {
        Cursor cursor = new Cursor(da.getBytes(StandardCharsets.ISO_8859_1), 0, da.length());
        List<Object> operands = new ArrayList<>();
        while (!cursor.atEnd()) {
            Object token = cursor.parseValue();
            if (token == null) {
                operands.clear();
                continue;
            }
            if (token instanceof Keyword op) {
                if (op.value().equals("Tf") && operands.size() >= 2
                        && operands.get(1) instanceof Number n && n.floatValue() > 0) {
                    return n.floatValue();
                }
                operands.clear();
            } else {
                operands.add(token);
            }
        }
        return fallback;
    }


    static List<TextChar> layoutWrapped(String text, Rect rect, float size) {
        List<TextChar> out = new ArrayList<>();
        if (text == null || rect.width() <= 0 || rect.height() <= 0) return out;
        float charW = 0.5f * size;
        float lineHeight = 1.4f * size;
        int maxChars = Math.max(1, (int) Math.floor(rect.width() / charW));
        List<String> lines = wrap(text.replace('\r', ' ').replace('\n', ' '), maxChars);
        for (int li = 0; li < lines.size(); li++) {
            String line = lines.get(li);
            float y = rect.y() + rect.height() - lineHeight * (li + 1) + 0.2f * size;
            if (y < rect.y() - size) break;
            int at = 0;
            int slot = 0;
            while (at < line.length()) {
                int cp = line.codePointAt(at);
                out.add(new TextChar(-1, cp, rect.x() + charW * slot, y, charW, 0.8f * size,
                        "Annotation", size));
                at = line.offsetByCodePoints(at, 1);
                slot++;
            }
        }
        return out;
    }

    private static List<String> wrap(String text, int maxChars) {
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String word : text.split(" +")) {
            if (word.isEmpty()) continue;
            if (current.length() > 0 && current.length() + 1 + word.length() > maxChars) {
                lines.add(current.toString());
                current.setLength(0);
            }
            while (word.length() > maxChars) {
                if (current.length() > 0) {
                    lines.add(current.toString());
                    current.setLength(0);
                }
                lines.add(word.substring(0, maxChars));
                word = word.substring(maxChars);
            }
            if (current.length() > 0) current.append(' ');
            current.append(word);
        }
        if (current.length() > 0) lines.add(current.toString());
        return lines;
    }
}
