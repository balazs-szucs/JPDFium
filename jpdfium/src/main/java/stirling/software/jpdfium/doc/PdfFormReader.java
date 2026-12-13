package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.FormFillBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Read form fields from widget annotations.
 *
 * <p>Requires a FORMHANDLE obtained via FPDFDOC_InitFormFillEnvironment.
 * Each widget annotation is inspected for field type, name, value, options, etc.
 *
 * <p>Both {@code Widget} (20) and {@code XFAWidget} (27) annotation subtypes
 * are enumerated. An {@code XFAWidget} field is reported with
 * {@link FormField#xfaWidget()} set and its name/value read from the AcroForm
 * shell (the form APIs resolve it by full field name); the XFA packet's own
 * template/dataset values are not merged, because the shipped PDFium build
 * has no XFA engine. Fields that exist only inside an XFA packet -- a pure
 * XFA form with no on-disk widget annotations -- are therefore not returned
 * here; call {@link #formKind(MemorySegment)} to tell that case apart from a
 * document with no form at all.
 */
public final class PdfFormReader {

    private PdfFormReader() {}

    /**
     * Read all form fields across all pages.
     *
     * @param rawDoc  raw FPDF_DOCUMENT
     * @param pages   list of rawPage MemorySegments, one per page
     * @return all form fields found
     */
    public static List<FormField> readAll(MemorySegment rawDoc, List<MemorySegment> pages) {
        try (var res = initFormResource(rawDoc)) {
            if (res.formHandle.equals(MemorySegment.NULL)) return Collections.emptyList();
            List<FormField> fields = new ArrayList<>();
            for (int p = 0; p < pages.size(); p++) {
                fields.addAll(readPageInternal(res.formHandle, pages.get(p), p));
            }
            return Collections.unmodifiableList(fields);
        }
    }

    /**
     * Read form fields from a single page.
     *
     * @param rawDoc  raw FPDF_DOCUMENT
     * @param rawPage raw FPDF_PAGE
     * @param pageIndex 0-based page index
     * @return form fields on this page
     */
    public static List<FormField> readPage(MemorySegment rawDoc, MemorySegment rawPage, int pageIndex) {
        try (var res = initFormResource(rawDoc)) {
            if (res.formHandle.equals(MemorySegment.NULL)) return Collections.emptyList();
            return readPageInternal(res.formHandle, rawPage, pageIndex);
        }
    }

    private static List<FormField> readPageInternal(MemorySegment formHandle, MemorySegment rawPage, int pageIndex) {
        // FORM_OnAfterLoadPage is required for export values, IsChecked, and other
        // form-field metadata to become available on the annotations.
        try { FormFillBindings.FORM_OnAfterLoadPage.invokeExact(rawPage, formHandle); }
        catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

        try {
            return readPageAnnotations(formHandle, rawPage, pageIndex);
        } finally {
            try { FormFillBindings.FORM_OnBeforeClosePage.invokeExact(rawPage, formHandle); }
            catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        }
    }

    private static List<FormField> readPageAnnotations(MemorySegment formHandle, MemorySegment rawPage, int pageIndex) {
        int annotCount;
        try {
            annotCount = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(rawPage);
        } catch (Throwable t) { throw new JPDFiumException(t); }

        List<FormField> fields = new ArrayList<>();
        for (int i = 0; i < annotCount; i++) {
            MemorySegment annot;
            try {
                annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(rawPage, i);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (annot.equals(MemorySegment.NULL)) continue;

            try {
                int subtype;
                try {
                    subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
                } catch (Throwable t) { throw new JPDFiumException(t); }
                boolean xfaWidget = subtype == AnnotationType.XFA_WIDGET.code();
                if (subtype != AnnotationType.WIDGET.code() && !xfaWidget) continue;

                int fieldTypeCode;
                try {
                    fieldTypeCode = (int) AnnotationBindings.FPDFAnnot_GetFormFieldType.invokeExact(formHandle, annot);
                } catch (Throwable t) { continue; }

                FormFieldType fieldType = FormFieldType.fromCode(fieldTypeCode);
                String name = getFormFieldString(AnnotationBindings.FPDFAnnot_GetFormFieldName, formHandle, annot);
                String value = getFormFieldString(AnnotationBindings.FPDFAnnot_GetFormFieldValue, formHandle, annot);
                String exportValue = getFormFieldString(AnnotationBindings.FPDFAnnot_GetFormFieldExportValue, formHandle, annot);
                String tooltip = getFormFieldString(AnnotationBindings.FPDFAnnot_GetFormFieldAlternateName, formHandle, annot);

                if (xfaWidget) {
                    // The form APIs resolve a field by full name through the
                    // AcroForm tree; an XFAWidget dict that is not (or no
                    // longer) registered there reads back empty. Fall back to
                    // the annotation dictionary itself (/T, /V, /TU, /FT),
                    // which FPDFAnnot_GetStringValue reads subtype-blind.
                    if (name.isEmpty()) name = getAnnotDictString(annot, "T");
                    if (fieldType == FormFieldType.UNKNOWN) {
                        fieldType = switch (getAnnotDictString(annot, "FT")) {
                            case "Tx" -> FormFieldType.TEXT;
                            case "Sig" -> FormFieldType.SIGNATURE;
                            // Btn/Ch need /Ff to distinguish pushbutton,
                            // checkbox, radio, combo and list: leave UNKNOWN.
                            default -> FormFieldType.UNKNOWN;
                        };
                    }
                    if (value.isEmpty()) value = getAnnotDictString(annot, "V");
                    if (tooltip.isEmpty()) tooltip = getAnnotDictString(annot, "TU");
                }

                boolean checked = false;
                try {
                    checked = (int) AnnotationBindings.FPDFAnnot_IsChecked.invokeExact(formHandle, annot) != 0;
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

                int flags = 0;
                try {
                    flags = (int) AnnotationBindings.FPDFAnnot_GetFormFieldFlags.invokeExact(formHandle, annot);
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                boolean readOnly = (flags & 1) != 0;
                boolean required = (flags & 2) != 0;

                // Options
                int optCount = 0;
                try {
                    optCount = (int) AnnotationBindings.FPDFAnnot_GetOptionCount.invokeExact(formHandle, annot);
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

                List<String> options = new ArrayList<>();
                List<Integer> selectedIndices = new ArrayList<>();
                for (int o = 0; o < optCount; o++) {
                    String label = getOptionLabel(formHandle, annot, o);
                    options.add(label);
                    try {
                        if ((int) AnnotationBindings.FPDFAnnot_IsOptionSelected.invokeExact(formHandle, annot, o) != 0) {
                            selectedIndices.add(o);
                        }
                    } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                }

                Rect rect = getAnnotRect(annot);
                fields.add(new FormField(pageIndex, name, fieldType, value, exportValue,
                        checked, readOnly, required, tooltip, options, selectedIndices, rect,
                        xfaWidget));
            } finally {
                try { AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot); }
                catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
        }
        return fields;
    }

    private static String getFormFieldString(MethodHandle mh,
                                              MemorySegment formHandle, MemorySegment annot) {
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) mh.invokeExact(formHandle, annot, MemorySegment.NULL, 0L);
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = (long) mh.invokeExact(formHandle, annot, buf, needed);
            return FfmHelper.fromWideString(buf, written);
        } catch (Throwable t) { return ""; }
    }

    /** Read a string (or name) entry directly from the annotation dictionary. */
    private static String getAnnotDictString(MemorySegment annot, String key) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment keySeg = arena.allocateFrom(key);
            long needed = (long) AnnotationBindings.FPDFAnnot_GetStringValue.invokeExact(
                    annot, keySeg, MemorySegment.NULL, 0L);
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = (long) AnnotationBindings.FPDFAnnot_GetStringValue.invokeExact(
                    annot, keySeg, buf, needed);
            return FfmHelper.fromWideString(buf, written);
        } catch (Throwable t) { NativeRuntime.rethrowFatal(t); return ""; }
    }

    /**
     * Declared form kind of the document (see {@link FormKind}), via the
     * EmbedPDF form model snapshot. Returns {@link FormKind#UNKNOWN} when the
     * loaded native lacks the probe or the model cannot be built -- never
     * throws for a merely unavailable binding.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     */
    public static FormKind formKind(MemorySegment rawDoc) {
        if (FormFillBindings.EPDFForm_LoadModel == null
                || FormFillBindings.EPDFForm_CloseModel == null
                || FormFillBindings.EPDFForm_GetFormKind == null
                || rawDoc == null || rawDoc.equals(MemorySegment.NULL)) {
            return FormKind.UNKNOWN;
        }
        MemorySegment model;
        try {
            model = (MemorySegment) FormFillBindings.EPDFForm_LoadModel.invokeExact(rawDoc);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return FormKind.UNKNOWN;
        }
        if (model.equals(MemorySegment.NULL)) return FormKind.UNKNOWN;
        try {
            return FormKind.fromCode(
                    (int) FormFillBindings.EPDFForm_GetFormKind.invokeExact(model));
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return FormKind.UNKNOWN;
        } finally {
            try { FormFillBindings.EPDFForm_CloseModel.invokeExact(model); }
            catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        }
    }

    private static String getOptionLabel(MemorySegment formHandle, MemorySegment annot, int index) {
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) AnnotationBindings.FPDFAnnot_GetOptionLabel.invokeExact(
                    formHandle, annot, index, MemorySegment.NULL, 0L);
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = (long) AnnotationBindings.FPDFAnnot_GetOptionLabel.invokeExact(formHandle, annot, index, buf, needed);
            return FfmHelper.fromWideString(buf, written);
        } catch (Throwable t) { return ""; }
    }

    private static Rect getAnnotRect(MemorySegment annot) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment rectSeg = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
            int ok = (int) AnnotationBindings.FPDFAnnot_GetRect.invokeExact(annot, rectSeg);
            if (ok == 0) return new Rect(0, 0, 0, 0);
            float left = rectSeg.get(ValueLayout.JAVA_FLOAT, 0);
            float top = rectSeg.get(ValueLayout.JAVA_FLOAT, 4);
            float right = rectSeg.get(ValueLayout.JAVA_FLOAT, 8);
            float bottom = rectSeg.get(ValueLayout.JAVA_FLOAT, 12);
            return new Rect(left, bottom, right - left, top - bottom);
        } catch (Throwable t) { return new Rect(0, 0, 0, 0); }
    }

    /**
     * Holds a FORMHANDLE together with the Arena that backs its FPDF_FORMFILLINFO struct.
     * The arena must stay open while PDFium holds a pointer to formInfo.
     */
    private record FormResource(MemorySegment formHandle, Arena arena) implements AutoCloseable {
        @Override
        public void close() {
            try {
                DocBindings.FPDFDOC_ExitFormFillEnvironment.invokeExact(formHandle);
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            arena.close();
        }
    }

    private static FormResource initFormResource(MemorySegment rawDoc) {
        Arena arena = Arena.ofConfined();
        try {
            MemorySegment formInfo = arena.allocate(168);
            formInfo.set(ValueLayout.JAVA_INT, 0, 1); // version = 1
            MemorySegment formHandle = (MemorySegment) DocBindings.FPDFDOC_InitFormFillEnvironment
                    .invokeExact(rawDoc, formInfo);
            return new FormResource(formHandle, arena);
        } catch (Throwable t) {
            arena.close();
            return new FormResource(MemorySegment.NULL, Arena.ofConfined());
        }
    }
}
