package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.FormFillBindings;
import stirling.software.jpdfium.panama.JavaScriptBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Inspect JavaScript actions in a PDF document without executing any.
 *
 * <p>Finds document-level JavaScript (named actions) and annotation-level
 * scripts from form-field additional actions: keystroke (/K), format
 * (/F), validate (/V) and calculate (/C) via
 * {@code FPDFAnnot_GetFormAdditionalActionJavaScript}, plus focus (/Fo)
 * and blur (/Bl) via the EPDF annotation action model when the loaded
 * native provides it. Also reports the declared /AcroForm calculation
 * order (/CO). JPDFium has no JavaScript engine; every script returned
 * here is source text that was not run.
 */
public final class PdfJavaScriptInspector {

    private PdfJavaScriptInspector() {}

    /**
     * Generate a JavaScript report for the document.
     *
     * @param rawDoc raw FPDF_DOCUMENT
     * @param pages  list of raw FPDF_PAGE segments (one per page)
     * @return report containing all document and annotation scripts
     */
    public static JavaScriptReport inspect(MemorySegment rawDoc, List<MemorySegment> pages) {
        List<JsAction> docScripts = documentScripts(rawDoc);
        List<JsAction> annotScripts = annotationScripts(rawDoc, pages);
        FieldActionProbe.CalculationOrder co = FieldActionProbe.calculationOrder(rawDoc);
        return new JavaScriptReport(
                Collections.unmodifiableList(docScripts),
                Collections.unmodifiableList(annotScripts),
                co.fieldNames(), co.known(), FieldActionProbe.focusBlurReadable());
    }

    /**
     * Get document-level JavaScript actions.
     */
    public static List<JsAction> documentScripts(MemorySegment rawDoc) {
        int count;
        try {
            count = (int) JavaScriptBindings.FPDFDoc_GetJavaScriptActionCount.invokeExact(rawDoc);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return Collections.emptyList();
        }

        List<JsAction> scripts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            MemorySegment jsAction;
            try {
                jsAction = (MemorySegment) JavaScriptBindings.FPDFDoc_GetJavaScriptAction.invokeExact(rawDoc, i);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                continue;
            }
            if (jsAction.equals(MemorySegment.NULL)) continue;

            try {
                String name = getJsString(JavaScriptBindings.FPDFJavaScriptAction_GetName, jsAction);
                String script = getJsString(JavaScriptBindings.FPDFJavaScriptAction_GetScript, jsAction);
                scripts.add(new JsAction(name, script, JsAction.JsLocation.DOCUMENT, -1, -1, "document-level"));
            } finally {
                try { JavaScriptBindings.FPDFDoc_CloseJavaScriptAction.invokeExact(jsAction); }
                catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
        }
        return scripts;
    }

    /**
     * Get annotation-level JavaScript from form field additional actions.
     * Reads source only; nothing is executed. When neither {@code /Fo} nor
     * {@code /Bl} can be read by the loaded native those triggers simply
     * never appear (see {@link JavaScriptReport#focusBlurInspected()}).
     */
    public static List<JsAction> annotationScripts(MemorySegment rawDoc, List<MemorySegment> pages) {
        // Form fill environment is needed for annotation JS
        Arena arena = Arena.ofConfined();  // NOPMD - closed in the finally block
        MemorySegment formHandle;
        try {
            MemorySegment formInfo = arena.allocate(168);
            formInfo.set(ValueLayout.JAVA_INT, 0, 1);
            formHandle = (MemorySegment) DocBindings.FPDFDOC_InitFormFillEnvironment
                    .invokeExact(rawDoc, formInfo);
        } catch (Throwable t) {
            arena.close();
            return Collections.emptyList();
        }
        if (formHandle.equals(MemorySegment.NULL)) {
            arena.close();
            return Collections.emptyList();
        }

        try {  // NOPMD - form environment needs ordered native teardown
            List<JsAction> scripts = new ArrayList<>();

            for (int p = 0; p < pages.size(); p++) {
                // Form-field data becomes available after this notification.
                try { FormFillBindings.FORM_OnAfterLoadPage.invokeExact(pages.get(p), formHandle); }
                catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                try {
                    int annotCount;
                    try {
                        annotCount = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(pages.get(p));
                    } catch (Throwable t) {
                        NativeRuntime.rethrowFatal(t);
                        continue;
                    }

                    for (int ai = 0; ai < annotCount; ai++) {
                        MemorySegment annot;
                        try {
                            annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(pages.get(p), ai);
                        } catch (Throwable t) {
                            NativeRuntime.rethrowFatal(t);
                            continue;
                        }
                        if (annot.equals(MemorySegment.NULL)) continue;

                        try {
                            String fieldName = FieldActionProbe.fieldName(formHandle, annot);
                            String baseName = fieldName.isEmpty() ? "annot-" + p + "-" + ai : fieldName;
                            for (FormFieldActionTrigger trigger : FormFieldActionTrigger.values()) {
                                String js = FieldActionProbe.javaScriptFor(formHandle, annot, trigger);
                                if (!js.isEmpty()) {
                                    scripts.add(new JsAction(baseName, js,
                                            JsAction.JsLocation.ANNOTATION, p, ai, trigger.label()));
                                }
                            }
                        } finally {
                            try { AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot); }
                            catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                        }
                    }
                } finally {
                    try { FormFillBindings.FORM_OnBeforeClosePage.invokeExact(pages.get(p), formHandle); }
                    catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
                }
            }
            return scripts;
        } finally {
            try { DocBindings.FPDFDOC_ExitFormFillEnvironment.invokeExact(formHandle); }
            catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            arena.close();
        }
    }

    private static String getJsString(MethodHandle mh, MemorySegment jsAction) {
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) mh.invokeExact(jsAction, MemorySegment.NULL, 0L);
            if (needed <= 2) return "";
            MemorySegment buf = arena.allocate(needed);
            mh.invokeExact(jsAction, buf, needed);
            return FfmHelper.fromWideString(buf, needed);
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return "";
        }
    }
}
