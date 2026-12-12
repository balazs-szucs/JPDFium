package stirling.software.jpdfium.text;

import stirling.software.jpdfium.text.PdfRawObjects.Cursor;
import stirling.software.jpdfium.text.PdfRawObjects.Keyword;
import stirling.software.jpdfium.text.PdfRawObjects.StreamObj;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class ActualTextRecovery {

    private static final int MAX_SPAN_CHARS = 4096;
    private static final int MAX_STRUCT_VISITED = 200_000;
    private static final int MAX_STRUCT_DEPTH = 64;

    private final PdfRawObjects objects;
    /** Page object number -> page index, in document page order */
    private final Map<Integer, Integer> pageIndexByObject = new HashMap<>();
    final List<Integer> pageObjectsInOrder = new ArrayList<>();
    /** Page object number -> (MCID -> ActualText) from the structure tree */
    final Map<Integer, Map<Integer, String>> actualByPageObject = new HashMap<>();

    private ActualTextRecovery(PdfRawObjects objects) {
        this.objects = objects;
    }

    static ActualTextRecovery parse(byte[] pdfBytes) {
        return fromObjects(PdfRawObjects.parse(pdfBytes));
    }

    static ActualTextRecovery fromObjects(PdfRawObjects objects) {
        ActualTextRecovery recovery = new ActualTextRecovery(objects);
        try {
            recovery.indexPages();
            recovery.walkStructureTree();
        } catch (RuntimeException _) {
        }
        return recovery;
    }

    List<TextChar> syntheticChars(int pageIndex) {
        if (pageIndex < 0 || pageIndex >= pageObjectsInOrder.size()) return List.of();
        int pageObject = pageObjectsInOrder.get(pageIndex);
        Map<String, Object> page = objects.asDict(pageObject);
        if (page == null) return List.of();
        byte[] content = pageContent(page);
        if (content == null) return List.of();
        Map<Integer, String> byMcid = actualByPageObject.getOrDefault(pageObject, Map.of());
        List<Span> spans = scanContent(content, byMcid);
        List<TextChar> chars = new ArrayList<>();
        for (Span span : spans) {
            emit(span, chars);
            if (chars.size() >= MAX_SPAN_CHARS) break;
        }
        return chars;
    }

    boolean hasActualText() {
        return !actualByPageObject.isEmpty();
    }


    private void indexPages() {
        for (int num : allObjectNumbersByType("Catalog")) {
            Map<String, Object> catalog = objects.asDict(num);
            if (catalog == null) continue;
            Map<String, Object> pages = objects.asDict(catalog.get("Pages"));
            if (pages == null) continue;
            collectPages(pages, Collections.newSetFromMap(new IdentityHashMap<>()), 0);
            return;
        }
    }

    private void collectPages(Map<String, Object> node, Set<Object> seen, int depth) {
        if (node == null || depth > 32 || !seen.add(node)) return;
        String type = PdfRawObjects.nameValue(objects.resolve(node.get("Type")));
        Object kids = objects.resolve(node.get("Kids"));
        if ("Page".equals(type)) {
            return;
        }
        if (kids instanceof List<?> list) {
            for (Object kid : list) {
                int kidNum = objects.refNum(kid);
                Map<String, Object> kidDict = objects.asDict(kid);
                if (kidDict == null) continue;
                String kidType = PdfRawObjects.nameValue(objects.resolve(kidDict.get("Type")));
                if ("Page".equals(kidType)) {
                    if (kidNum >= 0 && !pageIndexByObject.containsKey(kidNum)) {
                        pageIndexByObject.put(kidNum, pageObjectsInOrder.size());
                        pageObjectsInOrder.add(kidNum);
                    }
                } else {
                    collectPages(kidDict, seen, depth + 1);
                }
            }
        }
    }

    private List<Integer> allObjectNumbersByType(String type) {
        List<Integer> out = new ArrayList<>();
        for (int num : objects.objectNumbers()) {
            Map<String, Object> dict = objects.asDict(num);
            if (dict != null && type.equals(PdfRawObjects.nameValue(objects.resolve(dict.get("Type"))))) {
                out.add(num);
            }
        }
        Collections.sort(out);
        return out;
    }


    private void walkStructureTree() {
        for (int num : allObjectNumbersByType("Catalog")) {
            Map<String, Object> catalog = objects.asDict(num);
            if (catalog == null) continue;
            Object root = catalog.get("StructTreeRoot");
            if (root == null) continue;
            Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            walkNode(root, null, -1, seen, 0);
            return;
        }
        for (int num : objects.objectNumbers()) {
            Map<String, Object> dict = objects.asDict(num);
            if (dict != null && dict.containsKey("StructTreeRoot")) {
                Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                walkNode(dict.get("StructTreeRoot"), null, -1, seen, 0);
                return;
            }
        }
    }

    private void walkNode(Object node, String inheritedActual, int pageObject, Set<Object> seen, int depth) {
        if (node == null || depth > MAX_STRUCT_DEPTH || seen.size() > MAX_STRUCT_VISITED) return;
        Object resolved = objects.resolve(node);
        if (resolved instanceof Integer mcid) {
            put(pageObject, mcid, inheritedActual);
            return;
        }
        if (resolved instanceof List<?> list) {
            for (Object kid : list) walkNode(kid, inheritedActual, pageObject, seen, depth + 1);
            return;
        }
        if (!(resolved instanceof Map)) return;
        if (!seen.add(resolved)) return;
        @SuppressWarnings("unchecked")
        Map<String, Object> dict = (Map<String, Object>) resolved;
        String text = objects.asString(dict.get("ActualText"));
        if (text == null) text = inheritedActual;
        int pg = objects.refNum(dict.get("Pg"));
        if (pg < 0) pg = pageObject;
        if ("MCR".equals(PdfRawObjects.nameValue(objects.resolve(dict.get("Type"))))) {
            Integer mcid = objects.asInt(dict.get("MCID"));
            if (mcid != null) put(pg, mcid, text);
            return;
        }
        if (dict.containsKey("K")) walkNode(dict.get("K"), text, pg, seen, depth + 1);
    }

    private void put(int pageObject, int mcid, String actual) {
        if (pageObject < 0 || mcid < 0 || actual == null) return;
        actualByPageObject.computeIfAbsent(pageObject, p -> new HashMap<>()).putIfAbsent(mcid, actual);
    }


    private byte[] pageContent(Map<String, Object> page) {
        Object contents = page.get("Contents");
        List<Object> refs = new ArrayList<>();
        Object resolved = objects.resolve(contents);
        if (resolved instanceof List<?> list) {
            for (Object item : list) refs.add(item);
        } else if (contents != null) {
            refs.add(contents);
        }
        StringBuilder joined = new StringBuilder();
        for (Object ref : refs) {
            int num = objects.refNum(ref);
            StreamObj stream = num >= 0 ? objects.stream(num) : null;
            byte[] data = stream == null ? null : stream.decoded();
            if (data == null) continue;
            joined.append(new String(data, StandardCharsets.ISO_8859_1)).append('\n');
        }
        return joined.length() == 0 ? null : joined.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private record Span(String inlineActual, Integer mcid, boolean hasText, Bounds bounds) {}

    private record Bounds(double minX, double minY, double maxX, double maxY) {
        Bounds union(Bounds other) {
            if (other == null) return this;
            return new Bounds(Math.min(minX, other.minX), Math.min(minY, other.minY),
                    Math.max(maxX, other.maxX), Math.max(maxY, other.maxY));
        }
    }

    private static final class SpanState {
        String inlineActual;
        Integer mcid;
        boolean hasText;
        Bounds bounds;
    }

    private List<Span> scanContent(byte[] content, Map<Integer, String> byMcid) {
        List<Span> done = new ArrayList<>();
        Deque<SpanState> spans = new ArrayDeque<>();
        Deque<double[]> matrixStack = new ArrayDeque<>();
        double[] ctm = {1, 0, 0, 1, 0, 0};
        List<Object> operands = new ArrayList<>();
        Cursor cursor = new Cursor(content, 0, content.length);
        int guard = 0;
        while (!cursor.atEnd() && guard++ < 2_000_000) {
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
                case "BDC" -> {
                    SpanState span = new SpanState();
                    Object props = operands.size() >= 2 ? operands.get(1) : null;
                    if (props instanceof Map) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> dict = (Map<String, Object>) props;
                        span.inlineActual = objects.asString(dict.get("ActualText"));
                        Integer mcid = objects.asInt(dict.get("MCID"));
                        if (mcid != null) span.mcid = mcid;
                    }
                    spans.push(span);
                }
                case "BMC" -> spans.push(new SpanState());
                case "EMC" -> {
                    if (!spans.isEmpty()) {
                        SpanState span = spans.pop();
                        String actual = span.inlineActual;
                        if (actual == null && span.mcid != null) actual = byMcid.get(span.mcid);
                        if (actual != null && !span.hasText) {
                            done.add(new Span(actual, span.mcid, false, span.bounds));
                        }
                    }
                }
                case "q" -> matrixStack.push(ctm.clone());
                case "Q" -> {
                    if (!matrixStack.isEmpty()) ctm = matrixStack.pop();
                }
                case "cm" -> {
                    double[] m = numbers(operands, 6);
                    if (m != null) ctm = multiply(m, ctm);
                }
                case "Do" -> {
                    if (!spans.isEmpty()) {
                        Bounds b = unitSquareBounds(ctm);
                        SpanState top = spans.peek();
                        top.bounds = top.bounds == null ? b : top.bounds.union(b);
                    }
                }
                case "Tj", "TJ", "'", "\"" -> {
                    if (!spans.isEmpty()) spans.peek().hasText = true;
                }
                default -> { /* operands simply consumed */ }
            }
            operands.clear();
        }
        return done;
    }

    private static double[] numbers(List<Object> operands, int count) {
        if (operands.size() < count) return null;
        double[] out = new double[count];
        for (int i = 0; i < count; i++) {
            Object v = operands.get(operands.size() - count + i);
            if (v instanceof Integer n) out[i] = n;
            else if (v instanceof Double d) out[i] = d;
            else return null;
        }
        return out;
    }

    private static double[] multiply(double[] m, double[] c) {
        return new double[]{
                m[0] * c[0] + m[1] * c[2],
                m[0] * c[1] + m[1] * c[3],
                m[2] * c[0] + m[3] * c[2],
                m[2] * c[1] + m[3] * c[3],
                m[4] * c[0] + m[5] * c[2] + c[4],
                m[4] * c[1] + m[5] * c[3] + c[5]};
    }

    private static Bounds unitSquareBounds(double[] m) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (double[] corner : new double[][]{{0, 0}, {1, 0}, {0, 1}, {1, 1}}) {
            double x = m[0] * corner[0] + m[2] * corner[1] + m[4];
            double y = m[1] * corner[0] + m[3] * corner[1] + m[5];
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
        }
        return new Bounds(minX, minY, maxX, maxY);
    }

    private static void emit(Span span, List<TextChar> out) {
        String text = clean(span.inlineActual());
        if (text == null || text.isBlank() || span.bounds() == null) return;
        Bounds b = span.bounds();
        double width = b.maxX() - b.minX();
        double height = b.maxY() - b.minY();
        if (!(width > 0) || !(height > 0)) return;
        int cpCount = text.codePointCount(0, text.length());
        if (cpCount <= 0) return;
        float size = (float) (height / 1.2);
        if (!(size > 0)) size = 12f;
        double perChar = width / cpCount;
        double baseline = b.minY() + 0.2 * height;
        float y = (float) (baseline - 0.2 * size);
        int at = 0;
        int slot = 0;
        while (at < text.length()) {
            int cp = text.codePointAt(at);
            out.add(new TextChar(-1, cp,
                    (float) (b.minX() + perChar * slot),
                    y, (float) perChar, size * 0.8f, "ActualText", size));
            at = text.offsetByCodePoints(at, 1);
            slot++;
        }
    }

    private static String clean(String actual) {
        if (actual == null) return null;
        return actual.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ');
    }
}
