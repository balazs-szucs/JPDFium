package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Export and import annotations using XFDF (XML Forms Data Format) - the
 * industry-standard annotation exchange format for PDF review workflows.
 *
 * <p>XFDF is a human-readable XML format supported by Adobe Acrobat, Foxit,
 * PDF-XChange, and other PDF tools. It enables extracting annotations from
 * one document and importing them into another.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(path)) {
 *     // Export all annotations to XFDF
 *     String xfdf = PdfAnnotationExchange.exportXfdf(doc);
 *     Files.writeString(Path.of("annotations.xfdf"), xfdf);
 *
 *     // Import into another document
 *     try (PdfDocument target = PdfDocument.open(otherPath)) {
 *         ImportResult result = PdfAnnotationExchange.importXfdf(target, xfdf);
 *         System.out.println("Imported: " + result.annotationsImported());
 *     }
 * }
 * }</pre>
 */
public final class PdfAnnotationExchange {

    private static final Pattern PATTERN = Pattern.compile("\\s+");
    private static final Pattern XFDF_FIELD_TOKEN =
            Pattern.compile("<(/?)(field|value)(?=[\\s/>])([^>]*)>");

    private PdfAnnotationExchange() {}

    private static final DateTimeFormatter PDF_DATE_FMT =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);

    /**
     * Export all annotations to XFDF format.
     *
     * @param doc open PDF document
     * @return XFDF XML string
     */
    public static String exportXfdf(PdfDocument doc) {
        return exportXfdf(doc, null);
    }

    /**
     * Export annotations from specific pages to XFDF format.
     *
     * @param doc   open PDF document
     * @param pages set of page indices to export (null = all pages)
     * @return XFDF XML string
     */
    public static String exportXfdf(PdfDocument doc, Set<Integer> pages) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<xfdf xmlns=\"http://ns.adobe.com/xfdf/\" xml:space=\"preserve\">\n");
        sb.append("  <annots>\n");

        for (int p = 0; p < doc.pageCount(); p++) {
            if (pages != null && !pages.contains(p)) continue;

            try (PdfPage page = doc.page(p)) {
                MemorySegment rawPage = page.rawHandle();
                int count;
                try {
                    count = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(rawPage);
                } catch (Throwable t) { continue; }

                for (int i = 0; i < count; i++) {
                    MemorySegment annot;
                    try {
                        annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(rawPage, i);
                    } catch (Throwable t) { continue; }
                    if (annot.equals(MemorySegment.NULL)) continue;

                    try {
                        appendAnnotXfdf(sb, annot, p);
                    } finally {
                        try { AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot); }
                        catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                    }
                }
            }
        }

        sb.append("  </annots>\n");

        // Export form field values if any
        appendFormFields(sb, doc);

        sb.append("</xfdf>\n");
        return sb.toString();
    }

    /**
     * Export to FDF (binary) format.
     *
     * <p>FDF is the legacy binary annotation format. XFDF is preferred for
     * new workflows as it covers 95%+ of use cases and is human-readable.
     *
     * @param doc open PDF document
     * @return FDF bytes (simplified text-based FDF structure)
     */
    public static byte[] exportFdf(PdfDocument doc) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("%FDF-1.2\n");
        sb.append("1 0 obj\n<< /FDF << /Fields [\n");
        for (ExportField field : exportableFields(doc)) {
            appendFieldFdf(sb, field);
        }
        sb.append("] /Annots [\n");

        for (int p = 0; p < doc.pageCount(); p++) {
            try (PdfPage page = doc.page(p)) {
                MemorySegment rawPage = page.rawHandle();
                int count;
                try {
                    count = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(rawPage);
                } catch (Throwable t) { continue; }

                for (int i = 0; i < count; i++) {
                    MemorySegment annot;
                    try {
                        annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(rawPage, i);
                    } catch (Throwable t) { continue; }
                    if (annot.equals(MemorySegment.NULL)) continue;

                    try {
                        appendAnnotFdf(sb, annot, p);
                    } finally {
                        try { AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot); }
                        catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                    }
                }
            }
        }

        sb.append("] >> >>\nendobj\n");
        sb.append("trailer\n<< /Root 1 0 R >>\n%%EOF\n");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Import annotations from XFDF string.
     *
     * @param doc  target PDF document
     * @param xfdf XFDF XML string
     * @return import result with counts and warnings
     */
    public static ImportResult importXfdf(PdfDocument doc, String xfdf) {
        int annotationsImported = 0;
        int fieldsImported;
        List<String> warnings = new ArrayList<>();

        // Parse XFDF annotations
        int pos = 0;
        while (pos < xfdf.length()) {
            // Find annotation elements
            int tagStart = findAnnotTag(xfdf, pos);
            if (tagStart < 0) break;

            int tagNameEnd = xfdf.indexOf(' ', tagStart + 1);
            if (tagNameEnd < 0) tagNameEnd = xfdf.indexOf('>', tagStart + 1);
            if (tagNameEnd < 0) break;

            String tagName = xfdf.substring(tagStart + 1, tagNameEnd);
            AnnotationType type = xfdfTagToType(tagName);

            if (type == null) {
                pos = tagNameEnd;
                continue;
            }

            // Parse attributes
            int tagEnd = xfdf.indexOf('>', tagStart);
            if (tagEnd < 0) break;
            String attrs = xfdf.substring(tagStart, tagEnd);

            int pageIndex = parseIntAttr(attrs, "page", 0);
            float[] rect = parseRectAttr(attrs);
            String color = parseStringAttr(attrs, "color");
            String contents = parseContents(xfdf, tagStart, tagName);

            if (rect != null && pageIndex >= 0 && pageIndex < doc.pageCount()) {
                try (PdfPage page = doc.page(pageIndex)) {
                    Rect r = Rect.of(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1]);
                    PdfAnnotationBuilder builder = PdfAnnotationBuilder.on(page.rawHandle())
                            .type(type)
                            .rect(r);

                    if (color != null) {
                        int[] rgb = parseColorString(color);
                        if (rgb != null) builder.color(rgb[0], rgb[1], rgb[2]);
                    }

                    if (contents != null) builder.contents(contents);

                    builder.build();
                    annotationsImported++;
                } catch (Exception e) {
                    warnings.add("Failed to import annotation on page " + pageIndex + ": " + e.getMessage());
                }
            }

            pos = tagEnd + 1;
        }

        // Parse form field values
        fieldsImported = importFormValues(doc, xfdf, warnings);
        if (annotationsImported == 0 && fieldsImported == 0) {
            warnings.add("No XFDF annotations or form fields found");
        }

        return new ImportResult(annotationsImported, fieldsImported, warnings);
    }

    /**
     * Import annotations from XFDF file.
     *
     * @param doc      target PDF document
     * @param xfdfFile path to XFDF file
     * @return import result
     * @throws IOException if the file cannot be read
     */
    public static ImportResult importXfdf(PdfDocument doc, Path xfdfFile) throws IOException {
        return importXfdf(doc, Files.readString(xfdfFile));
    }

    /**
     * Import annotations from FDF bytes.
     *
     * @param doc target PDF document
     * @param fdf FDF binary data
     * @return import result
     */
    public static ImportResult importFdf(PdfDocument doc, byte[] fdf) {
        // Parse the simplified FDF format
        String fdfStr = new String(fdf, StandardCharsets.UTF_8);
        int annotationsImported = 0;
        List<String> warnings = new ArrayList<>();

        // Form field values come first so a fields-only FDF still imports.
        int fieldsImported = importFdfFields(doc, fdfStr, warnings);

        // Find /Annots array
        int annotsIdx = fdfStr.indexOf("/Annots");
        if (annotsIdx < 0) {
            if (fieldsImported == 0) warnings.add("No /Annots array in FDF");
            return new ImportResult(0, fieldsImported, warnings);
        }

        int arrayStart = fdfStr.indexOf('[', annotsIdx);
        int arrayEnd = fdfStr.indexOf(']', arrayStart);
        if (arrayStart < 0 || arrayEnd < 0) {
            warnings.add("Malformed /Annots array");
            return new ImportResult(0, fieldsImported, warnings);
        }

        String annotsStr = fdfStr.substring(arrayStart + 1, arrayEnd);

        // Parse individual annotation dictionaries
        int pos = 0;
        while (pos < annotsStr.length()) {
            int dictStart = annotsStr.indexOf("<<", pos);
            int dictEnd = annotsStr.indexOf(">>", dictStart);
            if (dictStart < 0 || dictEnd < 0) break;

            String dict = annotsStr.substring(dictStart + 2, dictEnd);
            pos = dictEnd + 2;

            int pageIndex = parseFdfInt(dict, "/Page");
            String subtype = parseFdfName(dict, "/Subtype");
            float[] rect = parseFdfRect(dict);

            if (subtype != null && rect != null && pageIndex >= 0 && pageIndex < doc.pageCount()) {
                AnnotationType type = fdfNameToType(subtype);
                if (type == null) {
                    warnings.add("Unknown subtype: " + subtype);
                    continue;
                }

                try (PdfPage page = doc.page(pageIndex)) {
                    Rect r = Rect.of(rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1]);
                    PdfAnnotationBuilder.on(page.rawHandle())
                            .type(type)
                            .rect(r)
                            .build();
                    annotationsImported++;
                } catch (Exception e) {
                    warnings.add("FDF import failed for page " + pageIndex + ": " + e.getMessage());
                }
            }
        }

        return new ImportResult(annotationsImported, fieldsImported, warnings);
    }

    /**
     * Export form field values as XFDF.
     *
     * @param doc open PDF document
     * @return XFDF XML string with form field values
     */
    public static String exportFormXfdf(PdfDocument doc) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<xfdf xmlns=\"http://ns.adobe.com/xfdf/\" xml:space=\"preserve\">\n");
        sb.append("  <fields>\n");
        appendFormFields(sb, doc);
        sb.append("  </fields>\n");
        sb.append("</xfdf>\n");
        return sb.toString();
    }

    /**
     * Import form field values from XFDF.
     *
     * @param doc  target PDF document
     * @param xfdf XFDF XML with field values
     * @return import result
     */
    public static ImportResult importFormXfdf(PdfDocument doc, String xfdf) {
        List<String> warnings = new ArrayList<>();
        int fields = importFormValues(doc, xfdf, warnings);
        if (fields == 0 && warnings.isEmpty()) {
            warnings.add("No XFDF form fields found");
        }
        return new ImportResult(0, fields, warnings);
    }

    /**
     * Result of an import operation.
     *
     * @param annotationsImported number of annotations created
     * @param fieldsImported      number of form fields updated
     * @param warnings            any warnings during import
     */
    public record ImportResult(int annotationsImported, int fieldsImported, List<String> warnings) {
        public ImportResult {
            warnings = List.copyOf(warnings);
        }

        public int total() {
            return annotationsImported + fieldsImported;
        }

        public boolean hasWarnings() {
            return !warnings.isEmpty();
        }
    }


    private static void appendAnnotXfdf(StringBuilder sb, MemorySegment annot, int pageIndex) {
        try (Arena arena = Arena.ofConfined()) {
            int subtype;
            try {
                subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
            } catch (Throwable t) { return; }

            AnnotationType type = AnnotationType.fromCode(subtype);
            String xfdfTag = typeToXfdfTag(type);
            if (xfdfTag == null) return;

            // Get rect
            MemorySegment rect = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
            try {
                int ok = (int) AnnotationBindings.FPDFAnnot_GetRect.invokeExact(annot, rect);
                if (ok == 0) return;
            } catch (Throwable t) { return; }

            float left = rect.get(ValueLayout.JAVA_FLOAT, 0);
            float bottom = rect.get(ValueLayout.JAVA_FLOAT, 4);
            float right = rect.get(ValueLayout.JAVA_FLOAT, 8);
            float top = rect.get(ValueLayout.JAVA_FLOAT, 12);

            // Get color
            MemorySegment r = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment g = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment a = arena.allocate(ValueLayout.JAVA_INT);
            String colorStr = "";
            try {
                int ok = (int) AnnotationBindings.FPDFAnnot_GetColor.invokeExact(annot, 0, r, g, b, a);
                if (ok != 0) {
                    colorStr = String.format("#%02X%02X%02X",
                            r.get(ValueLayout.JAVA_INT, 0),
                            g.get(ValueLayout.JAVA_INT, 0),
                            b.get(ValueLayout.JAVA_INT, 0));
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            // Get contents
            String contents = readAnnotString(annot, AnnotationKeys.CONTENTS);

            String date = "D:" + PDF_DATE_FMT.format(Instant.now()) + "Z";

            sb.append("    <").append(xfdfTag);
            sb.append(" page=\"").append(pageIndex).append("\"");
            sb.append(" rect=\"").append(left).append(",").append(bottom)
              .append(",").append(right).append(",").append(top).append("\"");
            if (!colorStr.isEmpty()) {
                sb.append(" color=\"").append(colorStr).append("\"");
            }
            sb.append(" date=\"").append(date).append("\"");
            sb.append(" flags=\"print\"");

            if (contents != null && !contents.isEmpty()) {
                sb.append(">\n");
                sb.append("      <contents-richtext>\n");
                sb.append("        ").append(escapeXml(contents)).append("\n");
                sb.append("      </contents-richtext>\n");
                sb.append("    </").append(xfdfTag).append(">\n");
            } else {
                sb.append("/>\n");
            }
        }
    }

    private static void appendAnnotFdf(StringBuilder sb, MemorySegment annot, int pageIndex) {
        try (Arena arena = Arena.ofConfined()) {
            int subtype;
            try {
                subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
            } catch (Throwable t) { return; }

            AnnotationType type = AnnotationType.fromCode(subtype);
            String subtypeName = typeToFdfName(type);
            if (subtypeName == null) return;

            MemorySegment rect = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
            try {
                int ok = (int) AnnotationBindings.FPDFAnnot_GetRect.invokeExact(annot, rect);
                if (ok == 0) return;
            } catch (Throwable t) { return; }

            float left = rect.get(ValueLayout.JAVA_FLOAT, 0);
            float bottom = rect.get(ValueLayout.JAVA_FLOAT, 4);
            float right = rect.get(ValueLayout.JAVA_FLOAT, 8);
            float top = rect.get(ValueLayout.JAVA_FLOAT, 12);

            sb.append("  << /Type /Annot /Subtype /").append(subtypeName);
            sb.append(" /Page ").append(pageIndex);
            sb.append(" /Rect [").append(left).append(" ").append(bottom)
              .append(" ").append(right).append(" ").append(top).append("]");
            sb.append(" >>\n");
        }
    }

    // One exportable form field: widgets sharing a name collapse to one entry.
    private record ExportField(String name, List<String> values, List<Integer> indices, boolean button) {}

    private static void appendFormFields(StringBuilder sb, PdfDocument doc) {
        for (ExportField field : exportableFields(doc)) {
            sb.append("    <field name=\"").append(escapeXml(field.name())).append("\">\n");
            for (String value : field.values()) {
                sb.append("      <value>").append(escapeXml(value)).append("</value>\n");
            }
            sb.append("    </field>\n");
        }
    }

    private static void appendFieldFdf(StringBuilder sb, ExportField field) {
        sb.append("  << /T ").append(fdfString(field.name())).append(" /V ");
        if (field.button()) {
            String v = field.values().isEmpty() ? "Off" : field.values().getFirst();
            sb.append('/').append(fdfName(v));
        } else if (field.values().size() > 1) {
            sb.append('[');
            for (String v : field.values()) {
                sb.append(' ').append(fdfString(v));
            }
            sb.append(" ]");
        } else {
            sb.append(fdfString(field.values().isEmpty() ? "" : field.values().getFirst()));
        }
        if (!field.indices().isEmpty()) {
            sb.append(" /I [");
            for (Integer idx : field.indices()) {
                sb.append(' ').append(idx.intValue());
            }
            sb.append(" ]");
        }
        sb.append(" >>\n");
    }

    /**
     * Widget annotations grouped by field name, minus signature and pushbutton
     * fields (neither carries exportable data). Reading through the form
     * fill environment (like {@code PdfFormReader}) resolves the parent field
     * dict for non-merged widgets, where {@code /T} and {@code /V} do not live
     * on the widget dict itself.
     */
    private static List<ExportField> exportableFields(PdfDocument doc) {
        Map<String, List<FormField>> byName = new LinkedHashMap<>();
        for (FormField widget : readAllFields(doc)) {
            if (widget.name() == null || widget.name().isEmpty()) {
                continue;
            }
            byName.computeIfAbsent(widget.name(), k -> new ArrayList<>()).add(widget);
        }
        List<ExportField> out = new ArrayList<>();
        for (Map.Entry<String, List<FormField>> entry : byName.entrySet()) {
            ExportField field = toExportField(entry.getKey(), entry.getValue());
            if (field != null) {
                out.add(field);
            }
        }
        return out;
    }

    private static ExportField toExportField(String name, List<FormField> group) {
        FormField first = group.getFirst();
        return switch (first.type()) {
            case SIGNATURE, PUSHBUTTON -> null;
            case CHECKBOX -> new ExportField(name,
                    List.of(first.checked() ? buttonValue(first) : "Off"), List.of(), true);
            case RADIO -> {
                String value = "Off";
                for (FormField widget : group) {
                    if (widget.checked()) {
                        value = buttonValue(widget);
                        break;
                    }
                }
                yield new ExportField(name, List.of(value), List.of(), true);
            }
            case COMBOBOX, LISTBOX -> {
                List<String> selected = new ArrayList<>();
                List<Integer> indices = new ArrayList<>();
                for (Integer idx : first.selectedOptionIndices()) {
                    if (idx != null && idx >= 0 && idx < first.options().size()) {
                        String label = first.options().get(idx);
                        if (label != null && !label.isEmpty()) {
                            selected.add(label);
                            indices.add(idx);
                        }
                    }
                }
                if (selected.isEmpty()) {
                    selected.add(first.value() == null ? "" : first.value());
                }
                yield new ExportField(name, List.copyOf(selected), List.copyOf(indices), false);
            }
            default -> new ExportField(name,
                    List.of(first.value() == null ? "" : first.value()), List.of(), false);
        };
    }

    private static String buttonValue(FormField widget) {
        String value = widget.exportValue();
        if (value == null || value.isEmpty()) {
            value = widget.value();
        }
        if (value == null || value.isEmpty() || "Off".equalsIgnoreCase(value)) {
            value = "Yes";
        }
        value = value.trim();
        return value.startsWith("/") ? value.substring(1) : value;
    }

    private static List<FormField> readAllFields(PdfDocument doc) {
        List<PdfPage> openPages = new ArrayList<>();
        List<MemorySegment> pages = new ArrayList<>();
        try {
            for (int p = 0; p < doc.pageCount(); p++) {
                PdfPage page = doc.page(p);
                openPages.add(page);
                pages.add(page.rawHandle());
            }
            return PdfFormReader.readAll(doc.rawHandle(), pages);
        } catch (RuntimeException e) {
            return List.of();
        } finally {
            for (PdfPage page : openPages) {
                page.close();
            }
        }
    }

    private static int importFormValues(PdfDocument doc, String xfdf, List<String> warnings) {
        Map<String, List<String>> values = new LinkedHashMap<>();
        // Stack of enclosing field names; nested XFDF fields join with '.'
        Deque<String> names = new ArrayDeque<>();
        Matcher m = XFDF_FIELD_TOKEN.matcher(xfdf);
        while (m.find()) {
            boolean closing = !m.group(1).isEmpty();
            boolean selfClosing = m.group(3).endsWith("/");
            if ("field".equals(m.group(2))) {
                if (closing) {
                    names.pollLast();
                } else if (!selfClosing) {
                    String name = parseStringAttr(m.group(3), "name");
                    names.addLast(name == null ? "" : name);
                }
            } else if (!closing && !names.isEmpty() && !names.peekLast().isEmpty()) {
                String full = String.join(".", names.stream().filter(n -> !n.isEmpty()).toList());
                int valEnd = selfClosing ? m.end() : xfdf.indexOf("</value>", m.end());
                if (valEnd < 0) {
                    break;
                }
                String value = selfClosing ? "" : unescapeXml(xfdf.substring(m.end(), valEnd));
                values.computeIfAbsent(full, k -> new ArrayList<>()).add(value);
                m.region(selfClosing ? m.end() : valEnd + 8, xfdf.length());
            }
        }
        if (values.isEmpty()) {
            return 0;
        }
        return fillParsedValues(doc, values, Map.of(), warnings, "XFDF");
    }

    private static int fillParsedValues(PdfDocument doc, Map<String, List<String>> values,
                                        Map<String, List<Integer>> indices,
                                        List<String> warnings, String format) {
        try {
            Map<String, FormFieldType> types = targetFieldTypes(doc);
            PdfFormFiller filler = PdfFormFiller.fill(doc);
            Set<String> fieldNames = new LinkedHashSet<>(values.keySet());
            fieldNames.addAll(indices.keySet());
            for (String name : fieldNames) {
                List<String> vals = values.getOrDefault(name, List.of());
                if (types.get(name) == FormFieldType.CHECKBOX && vals.size() == 1) {
                    if (isOffValue(vals.getFirst())) {
                        filler.uncheck(name);
                    } else {
                        filler.check(name);
                    }
                } else if (!vals.isEmpty()) {
                    filler.fromMap(Map.of(name, vals.getFirst()));
                    if (vals.size() > 1) {
                        filler.selectMultiple(name, vals);
                    }
                }
                List<Integer> idx = indices.get(name);
                if (idx != null && !idx.isEmpty()) {
                    filler.selectByIndices(name, idx);
                }
            }
            FillResult result = filler.apply();
            if (!result.skippedFields().isEmpty()) {
                warnings.add("Skipped " + format + " form fields: "
                        + String.join(", ", result.skippedFields()));
            }
            return result.filledCount();
        } catch (RuntimeException e) {
            warnings.add("Failed to import " + format + " form fields: " + e.getMessage());
            return 0;
        }
    }

    private static Map<String, FormFieldType> targetFieldTypes(PdfDocument doc) {
        Map<String, FormFieldType> types = new LinkedHashMap<>();
        for (FormField field : readAllFields(doc)) {
            if (field.name() != null && !field.name().isEmpty()) {
                types.putIfAbsent(field.name(), field.type());
            }
        }
        return types;
    }

    private static boolean isOffValue(String value) {
        if (value == null) {
            return true;
        }
        String trimmed = value.trim();
        return "Off".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed)
                || "no".equalsIgnoreCase(trimmed) || "0".equals(trimmed);
    }

    /** Parse the /Fields array of an FDF document and fill the target fields. */
    private static int importFdfFields(PdfDocument doc, String fdfStr, List<String> warnings) {
        String fieldsArray = fdfArrayContent(fdfStr, "/Fields");
        if (fieldsArray == null) {
            return 0;
        }
        Map<String, List<String>> values = new LinkedHashMap<>();
        Map<String, List<Integer>> indices = new LinkedHashMap<>();
        for (String dict : fdfDicts(fieldsArray)) {
            String name = fdfObjectString(dict, "/T");
            if (name == null || name.isEmpty()) {
                continue;
            }
            List<String> vals = fdfObjectValues(dict, "/V");
            if (vals != null) {
                values.put(name, vals);
            }
            List<Integer> idx = fdfIndices(dict);
            if (!idx.isEmpty()) {
                indices.put(name, idx);
            }
        }
        if (values.isEmpty() && indices.isEmpty()) {
            return 0;
        }
        return fillParsedValues(doc, values, indices, warnings, "FDF");
    }

    private record FdfParsed(List<String> values, int end) {}

    private static String fdfObjectString(String dict, String key) {
        List<String> values = fdfObjectValues(dict, key);
        return values == null || values.isEmpty() ? null : values.getFirst();
    }

    private static List<String> fdfObjectValues(String dict, String key) {
        int pos = fdfValueStart(dict, key);
        if (pos < 0) {
            return null;
        }
        return parseFdfObject(dict, pos);
    }

    private static List<Integer> fdfIndices(String dict) {
        int pos = fdfValueStart(dict, "/I");
        List<Integer> out = new ArrayList<>();
        if (pos < 0) {
            return out;
        }
        int i = skipFdfWs(dict, pos);
        if (i < dict.length() && dict.charAt(i) == '[') {
            i++;
        }
        while (i < dict.length()) {
            i = skipFdfWs(dict, i);
            if (i >= dict.length() || dict.charAt(i) == ']') {
                break;
            }
            int start = i;
            if (dict.charAt(i) == '-') {
                i++;
            }
            while (i < dict.length() && Character.isDigit(dict.charAt(i))) {
                i++;
            }
            if (i == start) {
                break;
            }
            try {
                out.add(Integer.parseInt(dict.substring(start, i)));
            } catch (NumberFormatException e) {
                break;
            }
        }
        return out;
    }

    /** Index just past {@code key} at a token boundary, or -1. */
    private static int fdfValueStart(String dict, String key) {
        int idx = 0;
        while ((idx = dict.indexOf(key, idx)) >= 0) {
            boolean beforeOk = idx == 0 || isFdfDelimiter(dict.charAt(idx - 1));
            int after = idx + key.length();
            boolean afterOk = after >= dict.length() || isFdfDelimiter(dict.charAt(after));
            if (beforeOk && afterOk) {
                return after;
            }
            idx = after;
        }
        return -1;
    }

    private static boolean isFdfDelimiter(char c) {
        return Character.isWhitespace(c) || c == '(' || c == ')' || c == '<' || c == '>'
                || c == '[' || c == ']' || c == '{' || c == '}' || c == '/' || c == '%';
    }

    private static int skipFdfWs(String s, int i) {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
        return i;
    }

    /** Values of one FDF object: scalar, or every element of an array object. */
    private static List<String> parseFdfObject(String s, int pos) {
        int i = skipFdfWs(s, pos);
        if (i >= s.length()) {
            return null;
        }
        if (s.charAt(i) == '[') {
            List<String> out = new ArrayList<>();
            i++;
            while (true) {
                i = skipFdfWs(s, i);
                if (i >= s.length() || s.charAt(i) == ']') {
                    break;
                }
                FdfParsed parsed = parseFdfScalar(s, i);
                if (parsed == null) {
                    break;
                }
                out.addAll(parsed.values());
                i = parsed.end();
            }
            return out;
        }
        FdfParsed parsed = parseFdfScalar(s, i);
        return parsed == null ? null : parsed.values();
    }

    private static FdfParsed parseFdfScalar(String s, int pos) {
        char c = s.charAt(pos);
        if (c == '(') {
            StringBuilder sb = new StringBuilder();
            int i = pos + 1;
            int depth = 1;
            while (i < s.length() && depth > 0) {
                char ch = s.charAt(i);
                if (ch == '\\' && i + 1 < s.length()) {
                    i = appendFdfEscape(s, i, sb);
                } else if (ch == '(') {
                    depth++;
                    sb.append(ch);
                    i++;
                } else if (ch == ')') {
                    depth--;
                    if (depth > 0) {
                        sb.append(ch);
                    }
                    i++;
                } else {
                    sb.append(ch);
                    i++;
                }
            }
            return new FdfParsed(List.of(sb.toString()), i);
        }
        if (c == '<') {
            if (pos + 1 < s.length() && s.charAt(pos + 1) == '<') {
                return null;
            }
            int end = s.indexOf('>', pos);
            if (end < 0) {
                return null;
            }
            return new FdfParsed(List.of(decodeFdfHex(s.substring(pos + 1, end))), end + 1);
        }
        if (c == '/') {
            int i = pos + 1;
            StringBuilder sb = new StringBuilder();
            while (i < s.length() && !isFdfDelimiter(s.charAt(i))) {
                if (s.charAt(i) == '#' && i + 2 < s.length()) {
                    int hi = Character.digit(s.charAt(i + 1), 16);
                    int lo = Character.digit(s.charAt(i + 2), 16);
                    if (hi >= 0 && lo >= 0) {
                        sb.append((char) (hi * 16 + lo));
                        i += 3;
                        continue;
                    }
                }
                sb.append(s.charAt(i));
                i++;
            }
            return new FdfParsed(List.of(sb.toString()), i);
        }
        int i = pos;
        while (i < s.length() && !isFdfDelimiter(s.charAt(i))) {
            i++;
        }
        if (i == pos) {
            return null;
        }
        return new FdfParsed(List.of(s.substring(pos, i)), i);
    }

    private static int appendFdfEscape(String s, int slashPos, StringBuilder sb) {
        char esc = s.charAt(slashPos + 1);
        switch (esc) {
            case 'n' -> sb.append('\n');
            case 'r' -> sb.append('\r');
            case 't' -> sb.append('\t');
            case 'b' -> sb.append('\b');
            case 'f' -> sb.append('\f');
            case '(', ')', '\\' -> sb.append(esc);
            case '\n' -> { /* line continuation */ }
            case '\r' -> { /* line continuation, possibly CRLF */ }
            default -> {
                if (esc >= '0' && esc <= '7') {
                    int value = 0;
                    int i = slashPos + 1;
                    int count = 0;
                    while (i < s.length() && count < 3 && s.charAt(i) >= '0' && s.charAt(i) <= '7') {
                        value = value * 8 + (s.charAt(i) - '0');
                        i++;
                        count++;
                    }
                    sb.append((char) value);
                    return i;
                }
                sb.append(esc);
            }
        }
        int next = slashPos + 2;
        if (esc == '\r' && next < s.length() && s.charAt(next) == '\n') {
            next++;
        }
        return next;
    }

    private static String decodeFdfHex(String hex) {
        StringBuilder digits = new StringBuilder();
        for (int i = 0; i < hex.length(); i++) {
            char c = hex.charAt(i);
            if (!Character.isWhitespace(c)) {
                digits.append(c);
            }
        }
        if ((digits.length() & 1) == 1) {
            digits.append('0');
        }
        byte[] bytes = new byte[digits.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            int hi = Character.digit(digits.charAt(i * 2), 16);
            int lo = Character.digit(digits.charAt(i * 2 + 1), 16);
            bytes[i] = (byte) ((hi < 0 ? 0 : hi) * 16 + (lo < 0 ? 0 : lo));
        }
        if (bytes.length >= 2 && bytes[0] == (byte) 0xFE && bytes[1] == (byte) 0xFF) {
            StringBuilder sb = new StringBuilder();
            for (int i = 2; i + 1 < bytes.length; i += 2) {
                sb.append((char) (((bytes[i] & 0xFF) << 8) | (bytes[i + 1] & 0xFF)));
            }
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            sb.append((char) (b & 0xFF));
        }
        return sb.toString();
    }

    /** Inner text of the array object following {@code key}, or null. */
    private static String fdfArrayContent(String s, String key) {
        int keyPos = fdfValueStart(s, key);
        if (keyPos < 0) {
            return null;
        }
        int start = s.indexOf('[', keyPos);
        if (start < 0) {
            return null;
        }
        int depth = 1;
        int i = start + 1;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '(') {
                i = skipFdfLiteral(s, i);
            } else if (c == '[') {
                depth++;
                i++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return s.substring(start + 1, i);
                }
                i++;
            } else {
                i++;
            }
        }
        return null;
    }

    private static List<String> fdfDicts(String content) {
        List<String> out = new ArrayList<>();
        int i = 0;
        while (i < content.length()) {
            int start = content.indexOf("<<", i);
            if (start < 0) {
                break;
            }
            int depth = 1;
            int j = start + 2;
            while (j < content.length() && depth > 0) {
                char c = content.charAt(j);
                if (c == '(') {
                    j = skipFdfLiteral(content, j);
                } else if (c == '<' && j + 1 < content.length() && content.charAt(j + 1) == '<') {
                    depth++;
                    j += 2;
                } else if (c == '>' && j + 1 < content.length() && content.charAt(j + 1) == '>') {
                    depth--;
                    j += 2;
                } else {
                    j++;
                }
            }
            if (depth != 0) {
                break;
            }
            out.add(content.substring(start + 2, j - 2));
            i = j;
        }
        return out;
    }

    private static int skipFdfLiteral(String s, int pos) {
        int depth = 1;
        int i = pos + 1;
        while (i < s.length() && depth > 0) {
            char c = s.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == '(') {
                depth++;
                i++;
            } else if (c == ')') {
                depth--;
                i++;
            } else {
                i++;
            }
        }
        return i;
    }

    private static String fdfString(String s) {
        boolean ascii = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c > 0x7E) {
                ascii = false;
                break;
            }
        }
        if (!ascii) {
            StringBuilder sb = new StringBuilder("<FEFF");
            for (int i = 0; i < s.length(); i++) {
                sb.append(String.format("%04X", (int) s.charAt(i)));
            }
            return sb.append('>').toString();
        }
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '(' || c == ')') {
                sb.append('\\');
            }
            sb.append(c);
        }
        return sb.append(')').toString();
    }

    private static String fdfName(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c > 0x21 && c < 0x7F && "#()<>[]{}/%".indexOf(c) < 0) {
                sb.append(c);
            } else {
                sb.append(String.format("#%02X", (int) c));
            }
        }
        return sb.toString();
    }

    private static String typeToXfdfTag(AnnotationType type) {
        return type == null ? null : type.xfdfTag();
    }

    private static AnnotationType xfdfTagToType(String tag) {
        return AnnotationType.fromXfdfTag(tag);
    }

    private static String typeToFdfName(AnnotationType type) {
        return type == null ? null : type.fdfName();
    }

    private static AnnotationType fdfNameToType(String name) {
        return AnnotationType.fromFdfName(name);
    }

    private static int findAnnotTag(String xfdf, int from) {
        String[] tags = {"<text ", "<text>", "<highlight ", "<highlight>",
                "<underline ", "<underline>", "<squiggly ", "<squiggly>",
                "<strikeout ", "<strikeout>", "<freetext ", "<freetext>",
                "<line ", "<line>", "<square ", "<square>",
                "<circle ", "<circle>", "<polygon ", "<polygon>",
                "<polyline ", "<polyline>", "<stamp ", "<stamp>",
                "<caret ", "<caret>", "<ink ", "<ink>",
                "<link ", "<link>", "<fileattachment ", "<fileattachment>",
                "<sound ", "<sound>", "<redact ", "<redact>"};

        int earliest = -1;
        for (String tag : tags) {
            int idx = xfdf.indexOf(tag, from);
            if (idx >= 0 && (earliest < 0 || idx < earliest)) {
                earliest = idx;
            }
        }
        return earliest;
    }

    private static int parseIntAttr(String attrs, String name, int defaultVal) {
        String prefix = name + "=\"";
        int idx = attrs.indexOf(prefix);
        if (idx < 0) return defaultVal;
        int start = idx + prefix.length();
        int end = attrs.indexOf('"', start);
        if (end < 0) return defaultVal;
        try {
            return Integer.parseInt(attrs.substring(start, end));
        } catch (NumberFormatException e) {
            return defaultVal;
        }
    }

    private static String parseStringAttr(String attrs, String name) {
        String prefix = name + "=\"";
        int idx = attrs.indexOf(prefix);
        if (idx < 0) return null;
        int start = idx + prefix.length();
        int end = attrs.indexOf('"', start);
        if (end < 0) return null;
        return unescapeXml(attrs.substring(start, end));
    }

    private static float[] parseRectAttr(String attrs) {
        String prefix = "rect=\"";
        int idx = attrs.indexOf(prefix);
        if (idx < 0) return null;
        int start = idx + prefix.length();
        int end = attrs.indexOf('"', start);
        if (end < 0) return null;
        String[] parts = attrs.substring(start, end).split(",");
        if (parts.length != 4) return null;
        try {
            return new float[]{
                    Float.parseFloat(parts[0].trim()),
                    Float.parseFloat(parts[1].trim()),
                    Float.parseFloat(parts[2].trim()),
                    Float.parseFloat(parts[3].trim())
            };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String parseContents(String xfdf, int tagStart, String tagName) {
        int contentsStart = xfdf.indexOf("<contents-richtext>", tagStart);
        int closeTag = xfdf.indexOf("</" + tagName + ">", tagStart);
        if (contentsStart >= 0 && closeTag >= 0 && contentsStart < closeTag) {
            int textStart = contentsStart + "<contents-richtext>".length();
            int textEnd = xfdf.indexOf("</contents-richtext>", textStart);
            if (textEnd >= 0) {
                return unescapeXml(xfdf.substring(textStart, textEnd).trim());
            }
        }
        return null;
    }

    private static int[] parseColorString(String color) {
        if (color == null || !(!color.isEmpty() && color.charAt(0) == '#') || color.length() < 7) return null;
        try {
            return new int[]{
                    Integer.parseInt(color.substring(1, 3), 16),
                    Integer.parseInt(color.substring(3, 5), 16),
                    Integer.parseInt(color.substring(5, 7), 16)
            };
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int parseFdfInt(String dict, String key) {
        int idx = dict.indexOf(key);
        if (idx < 0) return 0;
        String rest = dict.substring(idx + key.length()).trim();
        StringBuilder num = new StringBuilder();
        for (char c : rest.toCharArray()) {
            if (Character.isDigit(c) || c == '-') num.append(c);
            else break;
        }
        try { return Integer.parseInt(num.toString()); }
        catch (NumberFormatException e) { return 0; }
    }

    private static String parseFdfName(String dict, String key) {
        int idx = dict.indexOf(key);
        if (idx < 0) return null;
        String rest = dict.substring(idx + key.length()).trim();
        if (!(!rest.isEmpty() && rest.charAt(0) == '/')) return null;
        StringBuilder name = new StringBuilder();
        for (int i = 1; i < rest.length(); i++) {
            char c = rest.charAt(i);
            if (c == ' ' || c == '/' || c == '\n' || c == '\r') break;
            name.append(c);
        }
        return name.toString();
    }

    private static float[] parseFdfRect(String dict) {
        int idx = dict.indexOf("/Rect");
        if (idx < 0) return null;
        int arrStart = dict.indexOf('[', idx);
        int arrEnd = dict.indexOf(']', arrStart);
        if (arrStart < 0 || arrEnd < 0) return null;
        String[] parts = PATTERN.split(dict.substring(arrStart + 1, arrEnd).trim());
        if (parts.length != 4) return null;
        try {
            return new float[]{
                    Float.parseFloat(parts[0]),
                    Float.parseFloat(parts[1]),
                    Float.parseFloat(parts[2]),
                    Float.parseFloat(parts[3])
            };
        } catch (NumberFormatException e) { return null; }
    }

    private static String readAnnotString(MemorySegment annot, String key) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment keySeg = arena.allocateFrom(key);
            long needed;
            try {
                needed = (long) AnnotationBindings.FPDFAnnot_GetStringValue.invokeExact(
                        annot, keySeg, MemorySegment.NULL, 0L);
            } catch (Throwable t) { return null; }
            if (needed <= 2) return null;

            MemorySegment buf = arena.allocate(needed);
            try {
                long _ = (long) AnnotationBindings.FPDFAnnot_GetStringValue.invokeExact(
                        annot, keySeg, buf, needed);
            } catch (Throwable t) { return null; }
            return FfmHelper.fromWideString(buf, needed);
        }
    }

    private static String escapeXml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&apos;");
    }

    private static String unescapeXml(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'");
    }
}
