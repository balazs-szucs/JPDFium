package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.DocBindings;
import stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

/**
 * Java-side synthesis of appearance streams for Stamp annotations that carry
 * only a {@code /Name} (and {@code /C} colour) but no {@code /AP}.
 *
 * <p>PDFium cannot invent this artwork: {@code EPDFAnnot_GenerateAppearance}
 * returns false for Stamp, {@code EPDFAnnot_SetIcon} is not exported by the
 * bundled build, and {@code EPDFAnnot_UpdateAppearanceToRect} merely wraps an
 * empty form. Viewers such as MuPDF instead draw a bordered word from the
 * standard stamp name, so without synthesis these stamps render as nothing
 * (0 ink). This class draws that artwork on a temporary scratch page appended
 * to the same document (a stroked rectangle plus centred bold text in the
 * annotation's {@code /C} colour at its {@code /CA} opacity), deep-clones the
 * page into the stamp's normal appearance with
 * {@code EPDFAnnot_SetAppearanceFromPage}, then deletes the scratch page.
 * The synthesised appearance persists through save/reopen and is drawn by
 * other viewers.
 *
 * <p>Synthesis is best-effort: any native failure leaves the annotation as it
 * was, so callers on the render path can simply proceed to render.
 */
public final class PdfStampAppearances {

    /** FPDF annotation subtype for {@code /Stamp}. */
    private static final int FPDF_ANNOT_STAMP = 13;
    /** Annotation flag bit: hidden (never drawn). */
    private static final int FLAG_HIDDEN = 0x02;

    /** Standard stamp names (ISO 32000-2 Table 175) to their displayed wording. */
    private static final Map<String, String> TEXT = Map.ofEntries(
            Map.entry("Approved", "APPROVED"),
            Map.entry("AsIs", "AS IS"),
            Map.entry("Confidential", "CONFIDENTIAL"),
            Map.entry("Departmental", "DEPARTMENTAL"),
            Map.entry("Draft", "DRAFT"),
            Map.entry("Experimental", "EXPERIMENTAL"),
            Map.entry("Expired", "EXPIRED"),
            Map.entry("Final", "FINAL"),
            Map.entry("ForComment", "FOR COMMENT"),
            Map.entry("ForPublicRelease", "FOR PUBLIC RELEASE"),
            Map.entry("Information", "Information"),
            Map.entry("NotApproved", "NOT APPROVED"),
            Map.entry("NotForPublicRelease", "NOT FOR PUBLIC RELEASE"),
            Map.entry("Sold", "SOLD"),
            Map.entry("TopSecret", "TOP SECRET"));

    private PdfStampAppearances() {}

    /**
     * Display wording for a stamp {@code /Name}: the standard wording for a
     * predefined name, the name itself for a custom one, and {@code "Draft"}
     * when the stamp carries no name (the default several viewers draw).
     * Characters a core font cannot encode are replaced, and the result is
     * capped so a hostile name cannot produce an unbounded text object.
     */
    static String stampText(String name) {
        String word = name == null || name.isBlank()
                ? "Draft"
                : TEXT.getOrDefault(name.strip(), name.strip().startsWith("/")
                        ? name.strip().substring(1) : name.strip());
        StringBuilder clean = new StringBuilder(word.length());
        for (int i = 0; i < word.length(); i++) {
            char c = word.charAt(i);
            clean.append(c >= 32 && c < 256 ? c : '?');
        }
        String stripped = clean.toString().strip();
        return stripped.length() > 48 ? stripped.substring(0, 48) : stripped;
    }

    /**
     * Synthesise a normal appearance for every visible Stamp annotation on the
     * page that has none.
     *
     * @param rawDoc  raw FPDF_DOCUMENT owning the page
     * @param rawPage raw FPDF_PAGE
     * @return number of appearances synthesised (0 when the native build cannot
     *         do this, or no AP-less stamp is present)
     */
    public static int synthesizeMissingAppearances(MemorySegment rawDoc, MemorySegment rawPage) {
        if (!NativeRuntime.isFull()
                || EmbedPdfAnnotationBindings.EPDFAnnot_SetAppearanceFromPage == null) {
            return 0;
        }
        int made = 0;
        try {
            int count = PdfAnnotations.count(rawPage);
            for (int i = 0; i < count; i++) {
                try {
                    if (synthesizeOne(rawDoc, rawPage, i)) {
                        made++;
                    }
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                    // Best effort per stamp: one failure must not stop the rest.
                }
            }
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
        }
        return made;
    }

    private static boolean synthesizeOne(MemorySegment rawDoc, MemorySegment rawPage, int index)
            throws Throwable {
        MemorySegment annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(rawPage, index);
        if (annot.equals(MemorySegment.NULL)) {
            return false;
        }
        try {
            if ((int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot) != FPDF_ANNOT_STAMP) {
                return false;
            }
            if ((int) EmbedPdfAnnotationBindings.EPDFAnnot_HasAppearanceStream.invokeExact(annot, 0) != 0) {
                return false;
            }
            int flags = (int) AnnotationBindings.FPDFAnnot_GetFlags.invokeExact(annot);
            if ((flags & FLAG_HIDDEN) != 0) {
                return false;
            }
            float[] rect = annotRect(annot);
            if (rect == null) {
                return false;
            }
            float w = rect[2] - rect[0];
            float h = rect[3] - rect[1];
            if (!(w > 0) || !(h > 0)) {
                return false;
            }
            String text = stampText(annotName(annot));
            if (text.isEmpty()) {
                return false;
            }
            int[] rgb = annotColor(annot);
            int alpha = annotAlpha(annot);

            int scratchIndex = (int) DocBindings.FPDF_GetPageCount.invokeExact(rawDoc);
            MemorySegment scratch = PdfPageEditor.newPage(rawDoc, scratchIndex, w, h);
            boolean scratchClosed = false;
            try {
                drawStampArtwork(rawDoc, scratch, w, h, text, rgb, alpha);
                if (!PdfPageEditor.generateContent(scratch)) {
                    return false;
                }
                PageEditBindings.FPDF_ClosePage.invokeExact(scratch);
                scratchClosed = true;
                int ok = (int) EmbedPdfAnnotationBindings.EPDFAnnot_SetAppearanceFromPage.invokeExact(
                        annot, rawDoc, scratchIndex);
                return ok != 0;
            } finally {
                if (!scratchClosed) {
                    try {
                        PageEditBindings.FPDF_ClosePage.invokeExact(scratch);
                    } catch (Throwable t) {
                        NativeRuntime.rethrowFatal(t);
                    }
                }
                try {
                    PdfPageEditor.deletePage(rawDoc, scratchIndex);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                }
            }
        } finally {
            AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
        }
    }

    /** Draw the bordered-word artwork on a scratch page of exactly the stamp's size. */
    private static void drawStampArtwork(MemorySegment rawDoc, MemorySegment scratch,
                                         float w, float h, String text, int[] rgb, int alpha)
            throws Throwable {
        float inset = Math.max(1f, Math.min(w, h) * 0.05f);
        MemorySegment border = PdfPageEditor.createRect(inset, inset, w - 2 * inset, h - 2 * inset);
        PdfPageEditor.setStrokeColor(border, rgb[0], rgb[1], rgb[2], alpha);
        // Best effort: a refused width leaves the 1pt default border. The int
        // result must be consumed or invokeExact fails its exact-type check.
        int strokeOk = (int) PageEditBindings.FPDFPageObj_SetStrokeWidth.invokeExact(
                border, Math.max(0.5f, Math.min(w, h) / 14f));
        if (strokeOk == 0) {
            // fall through with the default width
        }
        PdfPageEditor.setDrawMode(border, PdfPageEditor.FillMode.NONE, true);
        PdfPageEditor.insertObject(scratch, border);

        float fontSize = Math.min(h * 0.5f, w * 0.5f);
        MemorySegment textObj = PdfPageEditor.createTextObject(rawDoc, "Helvetica-Bold", fontSize);
        PdfPageEditor.setText(textObj, text);
        PdfPageEditor.setFillColor(textObj, rgb[0], rgb[1], rgb[2], alpha);
        float textWidth = measuredTextWidth(textObj, text, fontSize);
        float scale = textWidth > w * 0.86f ? (w * 0.86f) / textWidth : 1f;
        if (scale < 1f) {
            PdfPageEditor.transform(textObj, scale, 0, 0, scale, 0, 0);
        }
        float shownWidth = textWidth * scale;
        float shownSize = fontSize * scale;
        float tx = Math.max(0f, (w - shownWidth) / 2f);
        float ty = Math.max(0f, (h - shownSize) / 2f + shownSize * 0.18f);
        PdfPageEditor.transform(textObj, 1, 0, 0, 1, tx, ty);
        PdfPageEditor.insertObject(scratch, textObj);
    }

    private static float measuredTextWidth(MemorySegment textObj, String text, float fontSize) {
        float[] bounds = PdfPageEditor.getBounds(textObj);
        if (bounds != null && bounds[2] > bounds[0]) {
            return bounds[2] - bounds[0];
        }
        // Fallback estimate (average Helvetica-Bold advance) when PDFium
        // reports no bounds for a not-yet-inserted text object.
        return text.length() * fontSize * 0.62f;
    }

    /** Normalised {left, bottom, right, top} of the annotation, or null. */
    private static float[] annotRect(MemorySegment annot) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment rect = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
            if ((int) AnnotationBindings.FPDFAnnot_GetRect.invokeExact(annot, rect) == 0) {
                return null;
            }
            float left = rect.get(JAVA_FLOAT, 0);
            float top = rect.get(JAVA_FLOAT, 4);
            float right = rect.get(JAVA_FLOAT, 8);
            float bottom = rect.get(JAVA_FLOAT, 12);
            return new float[]{
                    Math.min(left, right), Math.min(bottom, top),
                    Math.max(left, right), Math.max(bottom, top)};
        }
    }

    /** The stamp's {@code /Name} text, or null when it carries none. */
    private static String annotName(MemorySegment annot) throws Throwable {
        var getName = EmbedPdfAnnotationBindings.EPDFAnnot_GetName;
        if (getName == null) {
            return null;
        }
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) getName.invokeExact(annot, MemorySegment.NULL, 0L);
            if (needed <= 1) {
                return null;
            }
            MemorySegment buf = arena.allocate(needed);
            long written = (long) getName.invokeExact(annot, buf, needed);
            if (written <= 1) {
                return null;
            }
            return new String(buf.reinterpret(written - 1).toArray(ValueLayout.JAVA_BYTE),
                    StandardCharsets.UTF_8);
        }
    }

    /** The stamp's {@code /C} colour as RGB (gray/CMYK expanded by PDFium), black when unset. */
    private static int[] annotColor(MemorySegment annot) throws Throwable {
        var getColor = EmbedPdfAnnotationBindings.EPDFAnnot_GetColor;
        if (getColor == null) {
            return new int[]{0, 0, 0};
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment r = arena.allocate(JAVA_INT);
            MemorySegment g = arena.allocate(JAVA_INT);
            MemorySegment b = arena.allocate(JAVA_INT);
            if ((int) getColor.invokeExact(annot, 0, r, g, b) == 0) {
                return new int[]{0, 0, 0};
            }
            return new int[]{
                    clamp255(r.get(JAVA_INT, 0)), clamp255(g.get(JAVA_INT, 0)), clamp255(b.get(JAVA_INT, 0))};
        }
    }

    /** The stamp's {@code /CA} opacity as an alpha byte, fully opaque when unset. */
    private static int annotAlpha(MemorySegment annot) throws Throwable {
        var getOpacity = EmbedPdfAnnotationBindings.EPDFAnnot_GetOpacity;
        if (getOpacity == null) {
            return 255;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buf = arena.allocate(JAVA_FLOAT);
            if ((int) getOpacity.invokeExact(annot, buf) == 0) {
                return 255;
            }
            float opacity = Math.clamp(buf.get(JAVA_FLOAT, 0), 0f, 1f);
            return Math.round(opacity * 255f);
        }
    }

    private static int clamp255(int v) {
        return Math.clamp(v, 0, 255);
    }
}
