package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.FormFillBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

/**
 * Shared, read-only probing of field additional actions (/AA) and the
 * /AcroForm calculation order (/CO).
 *
 * <p>Every method here only <em>reads</em> JavaScript source or declared
 * order. Nothing is executed: JPDFium has no JavaScript engine, so a
 * trigger reported here is one a viewer would run but this library did
 * not. /K, /F, /V and /C are read through
 * {@code FPDFAnnot_GetFormAdditionalActionJavaScript} with the
 * {@code FPDF_ANNOT_AACTION_*} event codes (12-15); /Fo and /Bl are
 * annotation-plane events that API cannot reach, so they are read through
 * the detached {@code EPDFAnnot_GetActionModel} model (root node only)
 * when the loaded native provides it.
 */
final class FieldActionProbe {

    private static final boolean C_ULONG_64 =
            ((ValueLayout) Linker.nativeLinker().canonicalLayouts().get("long")).byteSize()
                    == ValueLayout.JAVA_LONG.byteSize();

    private FieldActionProbe() {}

    /** True when the loaded native exposes the EPDF focus/blur action model. */
    static boolean focusBlurReadable() {
        return FormFillBindings.EPDFAnnot_GetActionModel != null
                && FormFillBindings.EPDFAction_GetNodeJavaScript != null
                && FormFillBindings.EPDFAction_GetRootNode != null;
    }

    /**
     * Non-empty JavaScript for one trigger on this annotation, or "" when
     * the action is absent, is not JavaScript, or cannot be read.
     */
    static String javaScriptFor(MemorySegment formHandle, MemorySegment annot,
                                FormFieldActionTrigger trigger) {
        return switch (trigger) {
            case KEYSTROKE -> fieldActionJs(formHandle, annot,
                    AnnotationBindings.FPDF_ANNOT_AACTION_KEY_STROKE);
            case FORMAT -> fieldActionJs(formHandle, annot,
                    AnnotationBindings.FPDF_ANNOT_AACTION_FORMAT);
            case VALIDATE -> fieldActionJs(formHandle, annot,
                    AnnotationBindings.FPDF_ANNOT_AACTION_VALIDATE);
            case CALCULATE -> fieldActionJs(formHandle, annot,
                    AnnotationBindings.FPDF_ANNOT_AACTION_CALCULATE);
            case FOCUS -> annotActionJs(annot, FormFillBindings.EPDF_ANNOT_ACTION_FOCUS);
            case BLUR -> annotActionJs(annot, FormFillBindings.EPDF_ANNOT_ACTION_BLUR);
        };
    }

    /** All triggers with non-empty JavaScript on this annotation, in enum order. */
    static List<FormFieldActionTrigger> presentTriggers(MemorySegment formHandle,
                                                          MemorySegment annot) {
        EnumSet<FormFieldActionTrigger> found = EnumSet.noneOf(FormFieldActionTrigger.class);
        for (FormFieldActionTrigger trigger : FormFieldActionTrigger.values()) {
            if (!javaScriptFor(formHandle, annot, trigger).isEmpty()) {
                found.add(trigger);
            }
        }
        return List.copyOf(found);
    }

    /** Fully qualified field name for a widget annotation, or "" when unreadable. */
    static String fieldName(MemorySegment formHandle, MemorySegment annot) {
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) AnnotationBindings.FPDFAnnot_GetFormFieldName
                    .invokeExact(formHandle, annot, MemorySegment.NULL, 0L);
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = (long) AnnotationBindings.FPDFAnnot_GetFormFieldName
                    .invokeExact(formHandle, annot, buf, needed);
            return FfmHelper.fromWideString(buf, written);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        }
    }

    /**
     * Declared /CO order as fully qualified field names. Unresolved or
     * malformed slots are reported as "" so positions are preserved.
     * {@code known} is false (with an empty list) when the loaded native
     * lacks the EPDF calculation-order API or its model cannot be loaded;
     * callers must not read that as "no /CO declared".
     */
    record CalculationOrder(List<String> fieldNames, boolean known) {}

    static CalculationOrder calculationOrder(MemorySegment rawDoc) {
        if (FormFillBindings.EPDFForm_LoadModel == null
                || FormFillBindings.EPDFForm_CountCalculationOrder == null
                || FormFillBindings.EPDFForm_GetCalculationOrderFieldIndex == null
                || FormFillBindings.EPDFForm_GetFieldName == null) {
            return new CalculationOrder(List.of(), false);
        }
        MemorySegment model;
        try {
            model = (MemorySegment) FormFillBindings.EPDFForm_LoadModel.invokeExact(rawDoc);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return new CalculationOrder(List.of(), false);
        }
        if (model.equals(MemorySegment.NULL)) {
            return new CalculationOrder(List.of(), false);
        }
        try {
            int count = (int) FormFillBindings.EPDFForm_CountCalculationOrder.invokeExact(model);
            List<String> names = new ArrayList<>(Math.max(count, 0));
            for (int i = 0; i < count; i++) {
                int fieldIndex = (int) FormFillBindings.EPDFForm_GetCalculationOrderFieldIndex
                        .invokeExact(model, i);
                names.add(fieldIndex < 0 ? "" : formFieldName(model, fieldIndex));
            }
            return new CalculationOrder(Collections.unmodifiableList(names), true);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return new CalculationOrder(List.of(), false);
        } finally {
            try {
                if (FormFillBindings.EPDFForm_CloseModel != null) {
                    FormFillBindings.EPDFForm_CloseModel.invokeExact(model);
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        }
    }

    private static String fieldActionJs(MemorySegment formHandle, MemorySegment annot, int event) {
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) AnnotationBindings.FPDFAnnot_GetFormAdditionalActionJavaScript
                    .invokeExact(formHandle, annot, event, MemorySegment.NULL, 0L);
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = (long) AnnotationBindings.FPDFAnnot_GetFormAdditionalActionJavaScript
                    .invokeExact(formHandle, annot, event, buf, needed);
            return FfmHelper.fromWideString(buf, written);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        }
    }

    private static String annotActionJs(MemorySegment annot, int event) {
        if (!focusBlurReadable()) return "";
        MemorySegment model;
        try {
            model = (MemorySegment) FormFillBindings.EPDFAnnot_GetActionModel
                    .invokeExact(annot, event);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        }
        if (model.equals(MemorySegment.NULL)) return "";
        try {
            int root = (int) FormFillBindings.EPDFAction_GetRootNode.invokeExact(model);
            if (root == -1) return ""; // EPDF_ACTION_NODE_INVALID (uint32 max)
            return nodeJavaScript(model, root);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        } finally {
            try {
                if (FormFillBindings.EPDFAction_CloseModel != null) {
                    FormFillBindings.EPDFAction_CloseModel.invokeExact(model);
                }
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        }
    }

    private static String nodeJavaScript(MemorySegment model, int node) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            long needed = C_ULONG_64
                    ? (long) FormFillBindings.EPDFAction_GetNodeJavaScript
                            .invokeExact(model, node, MemorySegment.NULL, 0L)
                    : Integer.toUnsignedLong((int) FormFillBindings.EPDFAction_GetNodeJavaScript
                            .invokeExact(model, node, MemorySegment.NULL, 0));
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = C_ULONG_64
                    ? (long) FormFillBindings.EPDFAction_GetNodeJavaScript
                            .invokeExact(model, node, buf, needed)
                    : Integer.toUnsignedLong((int) FormFillBindings.EPDFAction_GetNodeJavaScript
                            .invokeExact(model, node, buf, (int) needed));
            return FfmHelper.fromWideString(buf, written);
        }
    }

    private static String formFieldName(MemorySegment model, int fieldIndex) {
        try (Arena arena = Arena.ofConfined()) {
            long needed = C_ULONG_64
                    ? (long) FormFillBindings.EPDFForm_GetFieldName
                            .invokeExact(model, fieldIndex, MemorySegment.NULL, 0L)
                    : Integer.toUnsignedLong((int) FormFillBindings.EPDFForm_GetFieldName
                            .invokeExact(model, fieldIndex, MemorySegment.NULL, 0));
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            long written = C_ULONG_64
                    ? (long) FormFillBindings.EPDFForm_GetFieldName
                            .invokeExact(model, fieldIndex, buf, needed)
                    : Integer.toUnsignedLong((int) FormFillBindings.EPDFForm_GetFieldName
                            .invokeExact(model, fieldIndex, buf, (int) needed));
            return FfmHelper.fromWideString(buf, written);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        }
    }
}
