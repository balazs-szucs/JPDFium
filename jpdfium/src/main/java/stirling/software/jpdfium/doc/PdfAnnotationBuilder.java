package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings;
import stirling.software.jpdfium.panama.FfmHelper;

import stirling.software.jpdfium.exception.JPDFiumException;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * Builder for creating annotations on PDF pages.
 *
 * <p>Supports highlight, underline, strikeout, ink, square, circle, free text,
 * line, stamp, link, and redact annotations with color, border (style, dash
 * pattern, cloudy border effect, interior fill), opacity, rotation, overlay
 * text, and content control.
 *
 * <p>EmbedPDF properties (opacity, rotation, overlay text, border style,
 * appearance generation) are applied when set.
 */
public final class PdfAnnotationBuilder {

    private final MemorySegment rawPage;
    private AnnotationType type = AnnotationType.HIGHLIGHT;
    private Rect rect;
    private int r = 255;
    private int g = 255;
    private int b;
    private int a = 255;
    private String contents;
    private String uri;
    private float borderWidth = 1f;

    // EmbedPDF annotation properties
    private int opacity = -1;              // -1 = not set
    private float rotation = Float.NaN;    // NaN = not set
    private String overlayText;            // for REDACT annotations
    private int borderStyle = -1;          // -1 = not set
    private float[] borderDashPattern;     // null = not set
    private float borderEffect = Float.NaN; // NaN = not set (cloudy /BE intensity)
    private int[] interiorColor;           // null = not set (/IC, distinct from border color)
    private int textAlignment = -1;        // -1 = not set
    private int icon = -1;                 // -1 = not set
    private boolean generateAppearance;    // auto-generate AP after build

    private PdfAnnotationBuilder(MemorySegment rawPage) {
        this.rawPage = rawPage;
    }

    public static PdfAnnotationBuilder on(MemorySegment rawPage) {
        return new PdfAnnotationBuilder(rawPage);
    }

    public PdfAnnotationBuilder type(AnnotationType type) {
        this.type = type;
        return this;
    }
    public PdfAnnotationBuilder rect(Rect rect) {
        this.rect = rect;
        return this;
    }
    public PdfAnnotationBuilder rect(float x, float y, float w, float h) {
        this.rect = new Rect(x, y, w, h);
        return this;
    }
    public PdfAnnotationBuilder color(int r, int g, int b) {
        this.r = r;
        this.g = g;
        this.b = b;
        return this;
    }
    public PdfAnnotationBuilder color(int r, int g, int b, int a) {
        this.r = r;
        this.g = g;
        this.b = b;
        this.a = a;
        return this;
    }
    public PdfAnnotationBuilder contents(String text) {
        this.contents = text;
        return this;
    }
    /**
     * Set the link target. Only {@code http}, {@code https}, {@code mailto}, {@code tel}, and
     * scheme-less relative links are allowed, so a generated PDF cannot carry a script or custom
     * handler action.
     */
    public PdfAnnotationBuilder uri(String uri) {
        this.uri = validateUri(uri);
        return this;
    }
    public PdfAnnotationBuilder borderWidth(float w) {
        this.borderWidth = w;
        return this;
    }

    /**
     * Set annotation opacity (0 = transparent, 255 = opaque).
     */
    public PdfAnnotationBuilder opacity(int opacity) {
        this.opacity = opacity;
        return this;
    }

    /**
     * Set annotation rotation in degrees.
     */
    public PdfAnnotationBuilder rotation(float degrees) {
        this.rotation = degrees;
        return this;
    }

    /**
     * Set overlay text for REDACT annotations.
     */
    public PdfAnnotationBuilder overlayText(String text) {
        this.overlayText = text;
        return this;
    }

    /**
     * Set border style (0=unknown, 1=solid, 2=dashed, 3=beveled, 4=inset, 5=underline, 6=cloudy).
     */
    public PdfAnnotationBuilder borderStyle(int style) {
        this.borderStyle = style;
        return this;
    }

    /**
     * Set the dash pattern stored in the border ({@code /BS /D}).
     *
     * <p>Only a dashed border ({@code borderStyle(2)}) draws the pattern;
     * setting a pattern alone does not make the border dashed, and a dashed
     * border with no pattern draws the default {@code [3 3]} dash (ISO 32000).
     * An empty array removes {@code /D}. Applied before appearance generation.
     *
     * @param dash dash/gap lengths in points, each finite and {@code >= 0}
     */
    public PdfAnnotationBuilder borderDashPattern(float... dash) {
        EmbedPdfAnnotations.validateDashPattern(dash);
        this.borderDashPattern = dash == null ? null : dash.clone();
        return this;
    }

    /**
     * Set a cloudy border effect ({@code /BE << /S /C /I intensity >>}).
     *
     * <p>Supported only for Square, Circle, Polygon, and FreeText
     * annotations; {@link #build()} rejects other subtypes. This is
     * distinct from the cloudy {@code /BS} style: {@code /BE} is what makes
     * viewers draw the bumpy cloudy outline. Applied before appearance
     * generation, which grows {@code /Rect} to hold the bumps.
     *
     * @param intensity typically 1.0 or 2.0
     */
    public PdfAnnotationBuilder borderEffect(float intensity) {
        if (!Float.isFinite(intensity) || intensity < 0) {
            throw new IllegalArgumentException("border effect intensity must be finite and >= 0: " + intensity);
        }
        this.borderEffect = intensity;
        return this;
    }

    /**
     * Set the interior (fill) color ({@code /IC}), distinct from the border
     * (stroke) color set by {@link #color} / {@link #borderColor}. For
     * Square/Circle annotations viewers fill the shape with {@code /IC}
     * and stroke the outline with {@code /C}.
     */
    public PdfAnnotationBuilder interiorColor(int r, int g, int b) {
        this.interiorColor = new int[]{r, g, b};
        return this;
    }

    /** Alias for {@link #color(int, int, int)} naming the border/stroke role. */
    public PdfAnnotationBuilder borderColor(int r, int g, int b) {
        return color(r, g, b);
    }

    /** Alias for {@link #color(int, int, int, int)} naming the border/stroke role. */
    public PdfAnnotationBuilder borderColor(int r, int g, int b, int a) {
        return color(r, g, b, a);
    }

    /**
     * Set text alignment for FreeText annotations (0=left, 1=center, 2=right).
     */
    public PdfAnnotationBuilder textAlignment(int alignment) {
        this.textAlignment = alignment;
        return this;
    }

    /**
     * Set annotation icon (for Text, FileAttachment, Sound, Stamp annotations).
     */
    public PdfAnnotationBuilder icon(int icon) {
        this.icon = icon;
        return this;
    }

    /**
     * Auto-generate the appearance stream after building.
     */
    public PdfAnnotationBuilder generateAppearance() {
        this.generateAppearance = true;
        return this;
    }

    /**
     * Consumes a native int result without changing the call into a void
     * {@code invokeExact} descriptor. Signature-polymorphic calls must keep the
     * exact return type declared by their {@code MethodHandle}.
     */
    private static void consume(int value) {
        if (value == Integer.MIN_VALUE) {
            throw new IllegalStateException("unexpected native return value");
        }
    }

    /**
     * Build and add the annotation to the page.
     *
     * @return the index of the new annotation
     */
    public int build() {
        if (rect == null) throw new IllegalStateException("rect is required");
        // Cloudy /BE is native-supported only for these subtypes; fail
        // before creating the annotation instead of leaving a half-built one.
        if (!Float.isNaN(borderEffect) && type != AnnotationType.SQUARE && type != AnnotationType.CIRCLE
                && type != AnnotationType.POLYGON && type != AnnotationType.FREETEXT) {
            throw new IllegalArgumentException("borderEffect is supported only for "
                    + "Square, Circle, Polygon, FreeText, not " + type);
        }
        if (AnnotationBindings.FPDFPage_CreateAnnot == null) {
            if (NativeRuntime.isFull()) {
                throw new JPDFiumException(
                        "FPDFPage_CreateAnnot is not available in this native build");
            }
            return 0;  // stub bridge keeps its historical no-op contract
        }

        MemorySegment annot;
        try {
            annot = (MemorySegment) AnnotationBindings.FPDFPage_CreateAnnot.invokeExact(rawPage, type.code());
        } catch (Throwable t) { throw new JPDFiumException("Failed to create annotation", t); }

        if (annot.equals(MemorySegment.NULL)) {
            throw new JPDFiumException("FPDFPage_CreateAnnot returned null for type " + type);
        }

        try {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment rectSeg = arena.allocate(AnnotationBindings.FS_RECTF_LAYOUT);
                rectSeg.set(ValueLayout.JAVA_FLOAT, 0, rect.x());
                rectSeg.set(ValueLayout.JAVA_FLOAT, 4, rect.y() + rect.height());
                rectSeg.set(ValueLayout.JAVA_FLOAT, 8, rect.x() + rect.width());
                rectSeg.set(ValueLayout.JAVA_FLOAT, 12, rect.y());
                try {
                    // Non-fatal: markup annotations (highlight/underline/etc.) may derive rect
                    // from quad points in some PDFium builds; annotation still persists.
                    consume((int) AnnotationBindings.FPDFAnnot_SetRect.invokeExact(annot, rectSeg));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }

            try {
                consume((int) AnnotationBindings.FPDFAnnot_SetColor.invokeExact(annot, 0, r, g, b, a));
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            if (contents != null) {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment key = arena.allocateFrom(AnnotationKeys.CONTENTS);
                    MemorySegment value = FfmHelper.toWideString(arena, contents);
                    consume((int) AnnotationBindings.FPDFAnnot_SetStringValue.invokeExact(annot, key, value));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }

            try {
                consume((int) AnnotationBindings.FPDFAnnot_SetBorder.invokeExact(annot, 0f, 0f, borderWidth));
            } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }

            if (uri != null) {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment uriSeg = arena.allocateFrom(uri);
                    consume((int) AnnotationBindings.FPDFAnnot_SetURI.invokeExact(annot, uriSeg));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }

            if (type == AnnotationType.HIGHLIGHT || type == AnnotationType.UNDERLINE
                    || type == AnnotationType.STRIKEOUT || type == AnnotationType.SQUIGGLY) {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment qp = arena.allocate(AnnotationBindings.FS_QUADPOINTSF_LAYOUT);
                    float left = rect.x();
                    float bottom = rect.y();
                    float right = rect.x() + rect.width();
                    float top = rect.y() + rect.height();
                    qp.set(ValueLayout.JAVA_FLOAT, 0, left);
                    qp.set(ValueLayout.JAVA_FLOAT, 4, top);
                    qp.set(ValueLayout.JAVA_FLOAT, 8, right);
                    qp.set(ValueLayout.JAVA_FLOAT, 12, top);
                    qp.set(ValueLayout.JAVA_FLOAT, 16, left);
                    qp.set(ValueLayout.JAVA_FLOAT, 20, bottom);
                    qp.set(ValueLayout.JAVA_FLOAT, 24, right);
                    qp.set(ValueLayout.JAVA_FLOAT, 28, bottom);
                    consume((int) AnnotationBindings.FPDFAnnot_AppendAttachmentPoints.invokeExact(annot, qp));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }

            if (opacity >= 0) {
                try {
                    float opacityNorm = Math.clamp(opacity, 0, 255) / 255.0f;
                    if ((int) EmbedPdfAnnotationBindings.EPDFAnnot_SetOpacity.invokeExact(annot, opacityNorm) == 0) {
                        NativeRuntime.rethrowFatal(new JPDFiumException("EPDFAnnot_SetOpacity failed"));
                    }
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (!Float.isNaN(rotation)) {
                try {
                    consume((int) EmbedPdfAnnotationBindings.EPDFAnnot_SetRotate.invokeExact(annot, rotation));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (overlayText != null && type == AnnotationType.REDACT) {
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment textSeg = FfmHelper.toWideString(arena, overlayText);
                    consume((int) EmbedPdfAnnotationBindings.EPDFAnnot_SetOverlayText.invokeExact(annot, textSeg));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (borderStyle >= 0) {
                try {
                    consume((int) EmbedPdfAnnotationBindings.EPDFAnnot_SetBorderStyle.invokeExact(annot, borderStyle, borderWidth));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (borderDashPattern != null) {
                // After SetBorderStyle: the style call preserves /D and the
                // dash call preserves /S, so either order keeps both; doing
                // the dash last mirrors the /BS dictionary a viewer reads.
                try (Arena arena = Arena.ofConfined()) {
                    int ok;
                    if (borderDashPattern.length == 0) {
                        ok = (int) EmbedPdfAnnotationBindings.EPDFAnnot_SetBorderDashPattern.invokeExact(
                                annot, MemorySegment.NULL, 0L);
                    } else {
                        MemorySegment dashSeg = arena.allocateFrom(ValueLayout.JAVA_FLOAT, borderDashPattern);
                        ok = (int) EmbedPdfAnnotationBindings.EPDFAnnot_SetBorderDashPattern.invokeExact(
                                annot, dashSeg, (long) borderDashPattern.length);
                    }
                    if (ok == 0) {
                        throw new JPDFiumException("EPDFAnnot_SetBorderDashPattern failed");
                    }
                } catch (JPDFiumException e) { throw e; }
                  catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (!Float.isNaN(borderEffect)) {
                try {
                    var setEffect = EmbedPdfAnnotationBindings.EPDFAnnot_SetBorderEffect;
                    if (setEffect == null) {
                        throw new JPDFiumException("EPDFAnnot_SetBorderEffect not in this native build");
                    }
                    if ((int) setEffect.invokeExact(annot, borderEffect) == 0) {
                        throw new JPDFiumException("EPDFAnnot_SetBorderEffect failed "
                                + "(supported only for Square, Circle, Polygon, FreeText)");
                    }
                } catch (JPDFiumException e) { throw e; }
                  catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (interiorColor != null) {
                try {
                    if ((int) EmbedPdfAnnotationBindings.EPDFAnnot_SetColor.invokeExact(
                            annot, 1, interiorColor[0], interiorColor[1], interiorColor[2]) == 0) {
                        throw new JPDFiumException("EPDFAnnot_SetColor(interior) failed");
                    }
                } catch (JPDFiumException e) { throw e; }
                  catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (textAlignment >= 0) {
                try {
                    consume((int) EmbedPdfAnnotationBindings.EPDFAnnot_SetTextAlignment.invokeExact(annot, textAlignment));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (icon >= 0) {
                try {
                    consume((int) EmbedPdfAnnotationBindings.EPDFAnnot_SetIcon.invokeExact(annot, icon));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }
            if (generateAppearance) {
                try {
                    consume((int) EmbedPdfAnnotationBindings.EPDFAnnot_GenerateAppearance.invokeExact(annot));
                } catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
            }

            try {
                return (int) AnnotationBindings.FPDFPage_GetAnnotIndex.invokeExact(rawPage, annot);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                return -1;
            }
        } finally {
            try { AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot); }
            catch (Throwable t) { NativeRuntime.rethrowFatal(t); }
        }
    }

    private static final Set<String> ALLOWED_URI_SCHEMES =
            Set.of("http", "https", "mailto", "tel");

    private static String validateUri(String uri) {
        if (uri == null) return null;
        final URI parsed;
        try {
            parsed = URI.create(uri);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid annotation URI: " + uri, e);
        }
        final String scheme = parsed.getScheme();
        if (scheme != null) {
            final String lower = scheme.toLowerCase(Locale.ROOT);
            if (!ALLOWED_URI_SCHEMES.contains(lower)) {
                throw new IllegalArgumentException("Annotation URI scheme is not allowed: " + scheme);
            }
        }
        return uri;
    }
}
