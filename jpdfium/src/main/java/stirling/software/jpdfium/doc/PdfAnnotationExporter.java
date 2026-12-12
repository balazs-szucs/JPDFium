package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Export and import PDF annotations as structured JSON.
 *
 * <p>Critical for review workflows: export annotations from one copy, send the
 * JSON file (tiny), and import into another copy.
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("reviewed.pdf"))) {
 *     String json = PdfAnnotationExporter.exportJson(doc);
 *     Files.writeString(Path.of("annotations.json"), json);
 * }
 * }</pre>
 */
public final class PdfAnnotationExporter {

    private PdfAnnotationExporter() {}

    /** A serializable annotation record. */
    public record AnnotationData(
            int pageIndex,
            String type,
            float left, float bottom, float right, float top,
            String contents,
            int r, int g, int b, int a,
            int flags,
            String title,
            String modDate
    ) {
        /** Backwards-compatible constructor without flags/title/date */
        public AnnotationData(
                int pageIndex,
                String type,
                float left, float bottom, float right, float top,
                String contents,
                int r, int g, int b, int a) {
            this(pageIndex, type, left, bottom, right, top, contents, r, g, b, a, 0, null, null);
        }
    }

    /**
     * Export all annotations from a document as a list.
     *
     * @param doc open PDF document
     * @return list of annotation data records
     */
    public static List<AnnotationData> export(PdfDocument doc) {
        List<AnnotationData> result = new ArrayList<>();
        for (int p = 0; p < doc.pageCount(); p++) {
            try (PdfPage page = doc.page(p)) {
                MemorySegment rawPage = page.rawHandleForRead();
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
                        AnnotationData data = readAnnotation(annot, p);
                        if (data != null) result.add(data);
                    } finally {
                        try { AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot); }
                        catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                    }
                }
            }
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Export annotations as JSON string.
     */
    public static String exportJson(PdfDocument doc) {
        List<AnnotationData> data = export(doc);
        StringBuilder sb = new StringBuilder("[\n");
        for (int i = 0; i < data.size(); i++) {
            AnnotationData d = data.get(i);
            sb.append("  {");
            sb.append("\"page\":").append(d.pageIndex()).append(",");
            sb.append("\"type\":\"").append(escapeJson(d.type())).append("\",");
            sb.append("\"rect\":[").append(d.left()).append(",").append(d.bottom())
              .append(",").append(d.right()).append(",").append(d.top()).append("],");
            sb.append("\"contents\":\"").append(escapeJson(d.contents() != null ? d.contents() : "")).append("\",");
            sb.append("\"color\":[").append(d.r()).append(",").append(d.g())
              .append(",").append(d.b()).append(",").append(d.a()).append("],");
            sb.append("\"flags\":").append(d.flags()).append(",");
            sb.append("\"title\":\"").append(escapeJson(d.title() != null ? d.title() : "")).append("\",");
            sb.append("\"modDate\":\"").append(escapeJson(d.modDate() != null ? d.modDate() : "")).append("\"");
            sb.append("}");
            if (i < data.size() - 1) sb.append(",");
            sb.append("\n");
        }
        sb.append("]");
        return sb.toString();
    }

    /**
     * Import annotations from a list of annotation data.
     *
     * @param doc  target document
     * @param data annotation records to create
     * @return number of annotations successfully created
     */
    public static int importAnnotations(PdfDocument doc, List<AnnotationData> data) {
        int created = 0;
        for (AnnotationData d : data) {
            if (d.pageIndex() < 0 || d.pageIndex() >= doc.pageCount()) continue;

            try (PdfPage page = doc.page(d.pageIndex())) {
                MemorySegment rawPage = page.rawHandle();
                AnnotationType type = AnnotationType.valueOf(d.type());

                MemorySegment annot;
                try {
                    annot = (MemorySegment) AnnotationBindings.FPDFPage_CreateAnnot.invokeExact(
                            rawPage, type.code());
                } catch (Throwable t) { continue; }
                if (annot.equals(MemorySegment.NULL)) continue;

                try {
                    try (Arena arena = Arena.ofConfined()) {
                        MemorySegment rect = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
                        rect.set(ValueLayout.JAVA_FLOAT, 0, d.left());
                        rect.set(ValueLayout.JAVA_FLOAT, 4, d.top());
                        rect.set(ValueLayout.JAVA_FLOAT, 8, d.right());
                        rect.set(ValueLayout.JAVA_FLOAT, 12, d.bottom());
                        try {
                            int ok = (int) AnnotationBindings.FPDFAnnot_SetRect.invokeExact(annot, rect);
            if (ok == 0) {
                throw new JPDFiumException("FPDFAnnot_SetRect failed");
            }
                        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                    }

                    // Set color
                    try {
                        int ok = (int) AnnotationBindings.FPDFAnnot_SetColor.invokeExact(
                                annot, 0, d.r(), d.g(), d.b(), d.a());
            if (ok == 0) {
                throw new JPDFiumException("FPDFAnnot_SetColor failed");
            }
                    } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

                    try (Arena arena = Arena.ofConfined()) {
                        if (d.contents() != null && !d.contents().isEmpty()) {
                            setAnnotString(annot, arena, AnnotationKeys.CONTENTS, d.contents());
                        }
                        if (d.title() != null && !d.title().isEmpty()) {
                            setAnnotString(annot, arena, AnnotationKeys.TITLE, d.title());
                        }
                        if (d.modDate() != null && !d.modDate().isEmpty()) {
                            setAnnotString(annot, arena, AnnotationKeys.M, d.modDate());
                        }
                    } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

                    if (d.flags() != 0) {
                        try {
                            int ok = (int) AnnotationBindings.FPDFAnnot_SetFlags.invokeExact(annot, d.flags());
                            if (ok == 0) throw new JPDFiumException("FPDFAnnot_SetFlags failed");
                        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                    }

                    created++;
                } finally {
                    try { AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot); }
                    catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                }
            }
        }
        return created;
    }

    private static AnnotationData readAnnotation(MemorySegment annot, int pageIndex) {
        try (Arena arena = Arena.ofConfined()) {
            int subtype;
            try {
                subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
            } catch (Throwable t) { return null; }

            AnnotationType type = AnnotationType.fromCode(subtype);
            String typeName = (type != null) ? type.name() : "UNKNOWN_" + subtype;

            // Get rect
            MemorySegment rect = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
            try {
                int ok = (int) AnnotationBindings.FPDFAnnot_GetRect.invokeExact(annot, rect);
                if (ok == 0) return null;
            } catch (Throwable t) { return null; }

            float left = rect.get(ValueLayout.JAVA_FLOAT, 0);
            float top = rect.get(ValueLayout.JAVA_FLOAT, 4);
            float right = rect.get(ValueLayout.JAVA_FLOAT, 8);
            float bottom = rect.get(ValueLayout.JAVA_FLOAT, 12);

            MemorySegment r = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment g = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment b = arena.allocate(ValueLayout.JAVA_INT);
            MemorySegment a = arena.allocate(ValueLayout.JAVA_INT);
            int ri = 0;
            int gi = 0;
            int bi = 0;
            int ai = 255;
            try {
                boolean read = false;
                if (stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings.EPDFAnnot_GetColor != null) {
                    int ok = (int) stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings.EPDFAnnot_GetColor
                            .invokeExact(annot, 0, r, g, b);
                    read = ok != 0;
                }
                int okA = (int) AnnotationBindings.FPDFAnnot_GetColor.invokeExact(
                        annot, 0, r, g, b, a);
                if (okA != 0) {
                    ai = a.get(ValueLayout.JAVA_INT, 0);
                    read = true;
                }
                if (read) {
                    ri = r.get(ValueLayout.JAVA_INT, 0);
                    gi = g.get(ValueLayout.JAVA_INT, 0);
                    bi = b.get(ValueLayout.JAVA_INT, 0);
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            String contents = PdfAnnotations.getAnnotStringValue(annot, AnnotationKeys.CONTENTS).orElse(null);
            String title = PdfAnnotations.getAnnotStringValue(annot, AnnotationKeys.TITLE).orElse(null);
            String modDate = PdfAnnotations.getAnnotStringValue(annot, AnnotationKeys.M).orElse(null);
            int flags = 0;
            try {
                flags = (int) AnnotationBindings.FPDFAnnot_GetFlags.invokeExact(annot);
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            return new AnnotationData(pageIndex, typeName, left, bottom, right, top,
                    contents, ri, gi, bi, ai, flags, title, modDate);
        }
    }

    private static void setAnnotString(MemorySegment annot, Arena arena, String key, String value)
            throws Throwable {
        MemorySegment keySeg = arena.allocateFrom(key);
        MemorySegment valueSeg = stirling.software.jpdfium.panama.FfmHelper.toWideString(arena, value);
        int ok = (int) AnnotationBindings.FPDFAnnot_SetStringValue.invokeExact(annot, keySeg, valueSeg);
        if (ok == 0) throw new JPDFiumException("FPDFAnnot_SetStringValue failed for " + key);
    }

    private static String escapeJson(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t");
    }
}
