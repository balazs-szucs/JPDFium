package stirling.software.jpdfium.doc;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Optional;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.RenderBindings;
import stirling.software.jpdfium.panama.TextPageBindings;
import stirling.software.jpdfium.transform.PdfPageBoxes;

/**
 * Auto-crop / whitespace trimming for PDF pages.
 *
 * <p>Detects the actual content bounding box on each page and sets the CropBox
 * to remove excess whitespace/margins. Supports two detection methods:
 * <ul>
 *   <li><b>Text-based</b> (fast): scans character bounding boxes via {@code FPDFText_GetCharBox}</li>
 *   <li><b>Bitmap-based</b> (content scan): renders at low DPI and scans for non-white pixels,
 *       catching images, vectors, and text alike</li>
 * </ul>
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("input.pdf"))) {
 *     PdfAutoCrop.cropAll(doc, 36f);  // 36pt = 0.5 inch margin
 *     doc.save(Path.of("cropped.pdf"));
 * }
 * }</pre>
 */
public final class PdfAutoCrop {

    private static final ValueLayout.OfInt PIXEL_LAYOUT =
            ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    private PdfAutoCrop() {}

    /**
     * Detect the content bounding box of a page using text character positions.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @return the tight bounding box of all text content, or null if page has no text
     */
    public static Rect detectContentBoundsText(PdfDocument doc, int pageIndex) {
        return detectContentBoundsText(doc, pageIndex, 0f);
    }

    /**
     * Detect the content bounding box of a page using text character positions.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @param margin    extra margin in PDF points to add around detected content
     * @return the bounding box with margin, or null if page has no text
     */
    public static Rect detectContentBoundsText(PdfDocument doc, int pageIndex, float margin) {
        try (TextScratch scratch = new TextScratch()) {
            return detectContentBoundsText(doc, pageIndex, margin, scratch);
        }
    }

    static Rect detectContentBoundsText(PdfDocument doc, int pageIndex, float margin,
                                        TextScratch scratch) {
        try (PdfPage page = doc.page(pageIndex)) {
            return scanPageTextBounds(page, margin, scratch);
        }
    }

    private static Rect scanPageTextBounds(PdfPage page, float margin, TextScratch scratch) {
        MemorySegment rawPage = page.rawHandle();
        MemorySegment textPage;
        try {
            textPage = (MemorySegment) TextPageBindings.FPDFText_LoadPage.invokeExact(rawPage);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFText_LoadPage failed", t);
        }
        if (textPage.equals(MemorySegment.NULL)) return null;

        try {
            int charCount;
            try {
                charCount = (int) TextPageBindings.FPDFText_CountChars.invokeExact(textPage);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFText_CountChars failed", t);
            }
            if (charCount <= 0) return null;

            return scanCharBoxes(textPage, charCount, margin, scratch);
        } finally {
            try {
                TextPageBindings.FPDFText_ClosePage.invokeExact(textPage);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
            }
        }
    }

    private static Rect scanCharBoxes(MemorySegment textPage, int charCount, float margin,
                                      TextScratch scratch) {
        float minLeft = Float.MAX_VALUE;
        float minBottom = Float.MAX_VALUE;
        float maxRight = -Float.MAX_VALUE;
        float maxTop = -Float.MAX_VALUE;
        boolean foundAny = false;

        MemorySegment left = scratch.left;
        MemorySegment right = scratch.right;
        MemorySegment bottom = scratch.bottom;
        MemorySegment top = scratch.top;

        for (int i = 0; i < charCount; i++) {
            int ok;
            try {
                ok = (int) TextPageBindings.FPDFText_GetCharBox.invokeExact(
                        textPage, i, left, right, bottom, top);
            } catch (Throwable t) {
                continue;
            }
            if (ok == 0) continue;

            float l = (float) left.get(ValueLayout.JAVA_DOUBLE, 0);
            float r = (float) right.get(ValueLayout.JAVA_DOUBLE, 0);
            float b = (float) bottom.get(ValueLayout.JAVA_DOUBLE, 0);
            float t2 = (float) top.get(ValueLayout.JAVA_DOUBLE, 0);

            // Skip generated space characters (width ~0, position ~0)
            if (l == r && b == t2) continue;

            if (l < minLeft) minLeft = l;
            if (r > maxRight) maxRight = r;
            if (b < minBottom) minBottom = b;
            if (t2 > maxTop) maxTop = t2;
            foundAny = true;
        }
        if (!foundAny) return null;

        // Apply margin
        minLeft = Math.max(0, minLeft - margin);
        minBottom = Math.max(0, minBottom - margin);
        maxRight += margin;
        maxTop += margin;

        return new Rect(minLeft, minBottom, maxRight - minLeft, maxTop - minBottom);
    }

    /**
     * Detect the content bounding box using bitmap rendering (catches images and vectors too).
     *
     * @param doc            open PDF document
     * @param pageIndex      zero-based page index
     * @param dpi            render DPI (72 = fast, 150 = more accurate)
     * @param whiteThreshold luminance threshold (0.0-1.0). Pixels brighter than this are "white".
     * @return the tight bounding box, or null if page appears blank
     */
    public static Rect detectContentBoundsBitmap(PdfDocument doc, int pageIndex,
                                                  int dpi, float whiteThreshold) {
        return detectContentBoundsBitmap(doc, pageIndex, dpi, whiteThreshold, 0f);
    }

    /**
     * Detect the content bounding box using bitmap rendering with margin.
     *
     * @param doc            open PDF document
     * @param pageIndex      zero-based page index
     * @param dpi            render DPI (72 = fast, 150 = more accurate)
     * @param whiteThreshold luminance threshold (0.0-1.0). Pixels brighter than this are "white".
     * @param margin         extra margin in PDF points to add around detected content
     * @return the tight bounding box with margin, or null if page appears blank
     */
    public static Rect detectContentBoundsBitmap(PdfDocument doc, int pageIndex,
                                                  int dpi, float whiteThreshold, float margin) {
        try (BitmapScratch scratch = new BitmapScratch()) {
            return detectContentBoundsBitmap(doc, pageIndex, dpi, whiteThreshold, margin, scratch);
        }
    }

    static Rect detectContentBoundsBitmap(PdfDocument doc, int pageIndex, int dpi,
                                          float whiteThreshold, float margin,
                                          BitmapScratch scratch) {
        try (PdfPage page = doc.page(pageIndex)) {
            MemorySegment rawPage = page.rawHandle();

            int objCount;
            int annotCount;
            try {
                objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(rawPage);
                annotCount = (int) AnnotationBindings.FPDFPage_GetAnnotCount.invokeExact(rawPage);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw new JPDFiumException("Page object inspection failed", t);
            }
            if (objCount == 0 && annotCount == 0) return null;

            // Get page dimensions in points
            float pageWidth = page.size().width();
            float pageHeight = page.size().height();

            if (objCount > 0 && whiteThreshold > 0f && whiteThreshold <= 1f
                    && (annotCount == 0 || !hasPrintingAnnotations(rawPage, annotCount))) {
                ObjectBoundsResult fast = tryDetectObjectBounds(
                        rawPage, objCount, pageWidth, pageHeight,
                        whiteThreshold, margin, scratch);
                if (!fast.bailed) return fast.bounds;
            }

            // Calculate bitmap dimensions
            int bmpW = (int) (pageWidth * dpi / 72.0f);
            int bmpH = (int) (pageHeight * dpi / 72.0f);
            if (bmpW <= 0 || bmpH <= 0) return null;

            // Reuse the scratch bitmap when dimensions match.
            MemorySegment bitmap = scratch.ensureBitmap(bmpW, bmpH);
            if (bitmap == null) return null;

            // Fill white background
            try {
                RenderBindings.FPDFBitmap_FillRect.invokeExact(
                        bitmap, 0, 0, bmpW, bmpH, 0xFFFFFFFFL);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFBitmap_FillRect failed", t);
            }

            // Render page
            int flags = RenderBindings.FPDF_ANNOT | RenderBindings.FPDF_PRINTING;
            try {
                RenderBindings.FPDF_RenderPageBitmap.invokeExact(
                        bitmap, rawPage, 0, 0, bmpW, bmpH, 0, flags);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDF_RenderPageBitmap failed", t);
            }

            // Get pixel buffer
            MemorySegment bufferPtr;
            try {
                bufferPtr = (MemorySegment) PageEditBindings.FPDFBitmap_GetBuffer.invokeExact(bitmap);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFBitmap_GetBuffer failed", t);
            }

            int stride;
            try {
                stride = (int) PageEditBindings.FPDFBitmap_GetStride.invokeExact(bitmap);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFBitmap_GetStride failed", t);
            }

            MemorySegment buffer = bufferPtr.reinterpret((long) stride * bmpH);
            int whiteVal = (int) (whiteThreshold * 255);
            int[] bounds = findContentBounds(
                    buffer, bmpW, bmpH, stride, whiteVal, scratch.row, scratch.whiteRow);
            if (bounds == null) return null;
            int minX = bounds[0];
            int minY = bounds[1];
            int maxX = bounds[2];
            int maxY = bounds[3];

            // Convert pixel coordinates back to PDF points
            float ptsPerPixel = 72.0f / dpi;
            float pdfLeft = minX * ptsPerPixel;
            // PDF y-axis is bottom-up, bitmap is top-down
            float pdfBottom = (bmpH - 1 - maxY) * ptsPerPixel;
            float pdfRight = (maxX + 1) * ptsPerPixel;
            float pdfTop = (bmpH - minY) * ptsPerPixel;

            // Apply margin
            pdfLeft = Math.max(0, pdfLeft - margin);
            pdfBottom = Math.max(0, pdfBottom - margin);
            pdfRight = Math.min(pageWidth, pdfRight + margin);
            pdfTop = Math.min(pageHeight, pdfTop + margin);

            return new Rect(pdfLeft, pdfBottom, pdfRight - pdfLeft, pdfTop - pdfBottom);
        }
    }

    static ObjectBoundsResult tryDetectObjectBounds(MemorySegment rawPage, int objCount,
                                                    float pageWidth, float pageHeight,
                                                    float whiteThreshold, float margin,
                                                    BitmapScratch scratch) {
        if (PageEditBindings.FPDFPageObj_GetClipPath == null
                || PageEditBindings.FPDFPath_GetDrawMode == null
                || PageEditBindings.FPDFTextObj_GetTextRenderMode == null) {
            return ObjectBoundsResult.bail();
        }
        int whiteVal = (int) (whiteThreshold * 255);
        try {
            if ((int) PageEditBindings.FPDFPage_GetRotation.invokeExact(rawPage) != 0) {
                return ObjectBoundsResult.bail();
            }
            Optional<Rect> effectiveBox = PdfPageBoxes.getCropBox(rawPage)
                    .or(() -> PdfPageBoxes.getMediaBox(rawPage));
            float originX = 0f;
            float originY = 0f;
            if (effectiveBox.isPresent()) {
                Rect box = effectiveBox.get();
                originX = Math.min(box.x(), box.x() + box.width());
                originY = Math.min(box.y(), box.y() + box.height());
            }

            MemorySegment bLeft = scratch.bLeft;
            MemorySegment bBottom = scratch.bBottom;
            MemorySegment bRight = scratch.bRight;
            MemorySegment bTop = scratch.bTop;
            MemorySegment cR = scratch.cR;
            MemorySegment cG = scratch.cG;
            MemorySegment cB = scratch.cB;
            MemorySegment cA = scratch.cA;
            MemorySegment fillModePtr = scratch.fillModePtr;
            MemorySegment strokePtr = scratch.strokePtr;

            float minLeft = Float.MAX_VALUE;
            float minBottom = Float.MAX_VALUE;
            float maxRight = -Float.MAX_VALUE;
            float maxTop = -Float.MAX_VALUE;
            boolean foundAny = false;

            for (int i = 0; i < objCount; i++) {
                MemorySegment obj = (MemorySegment) PageEditBindings.FPDFPage_GetObject
                        .invokeExact(rawPage, i);
                if (obj == null || obj.equals(MemorySegment.NULL)) {
                    return ObjectBoundsResult.bail();
                }
                int type = (int) PageEditBindings.FPDFPageObj_GetType.invokeExact(obj);
                if (type != 1 && type != 2) {
                    return ObjectBoundsResult.bail();
                }
                if ((int) PageEditBindings.FPDFPageObj_HasTransparency.invokeExact(obj) != 0) {
                    return ObjectBoundsResult.bail();
                }

                boolean doFill;
                boolean doStroke;
                if (type == 1) {
                    int renderMode = (int) PageEditBindings.FPDFTextObj_GetTextRenderMode
                            .invokeExact(obj);
                    if (renderMode < 0 || renderMode > 7) return ObjectBoundsResult.bail();
                    // Modes 4-7 add a text clip path that affects later objects.
                    if (renderMode >= 4) return ObjectBoundsResult.bail();
                    doFill = renderMode == 0 || renderMode == 2;
                    doStroke = renderMode == 1 || renderMode == 2;
                } else {
                    int ok = (int) PageEditBindings.FPDFPath_GetDrawMode.invokeExact(
                            obj, fillModePtr, strokePtr);
                    if (ok == 0) return ObjectBoundsResult.bail();
                    doFill = fillModePtr.get(ValueLayout.JAVA_INT, 0) != 0;
                    doStroke = strokePtr.get(ValueLayout.JAVA_INT, 0) != 0;
                }

                boolean visibleDark = false;
                if (doFill) {
                    int colorOk = (int) PageEditBindings.FPDFPageObj_GetFillColor.invokeExact(
                            obj, cR, cG, cB, cA);
                    if (colorOk == 0) return ObjectBoundsResult.bail();
                    int r = cR.get(ValueLayout.JAVA_INT, 0);
                    int g = cG.get(ValueLayout.JAVA_INT, 0);
                    int b = cB.get(ValueLayout.JAVA_INT, 0);
                    int a = cA.get(ValueLayout.JAVA_INT, 0);
                    if (a > 0) {
                        if (r >= whiteVal && g >= whiteVal && b >= whiteVal) {
                            return ObjectBoundsResult.bail();
                        }
                        visibleDark = true;
                    }
                }
                if (doStroke) {
                    int colorOk = (int) PageEditBindings.FPDFPageObj_GetStrokeColor.invokeExact(
                            obj, cR, cG, cB, cA);
                    if (colorOk == 0) return ObjectBoundsResult.bail();
                    int r = cR.get(ValueLayout.JAVA_INT, 0);
                    int g = cG.get(ValueLayout.JAVA_INT, 0);
                    int b = cB.get(ValueLayout.JAVA_INT, 0);
                    int a = cA.get(ValueLayout.JAVA_INT, 0);
                    if (a > 0) {
                        if (r >= whiteVal && g >= whiteVal && b >= whiteVal) {
                            return ObjectBoundsResult.bail();
                        }
                        visibleDark = true;
                    }
                }
                if (!visibleDark) continue;

                int boundsOk = (int) PageEditBindings.FPDFPageObj_GetBounds.invokeExact(
                        obj, bLeft, bBottom, bRight, bTop);
                if (boundsOk == 0) return ObjectBoundsResult.bail();
                float l = bLeft.get(ValueLayout.JAVA_FLOAT, 0);
                float b = bBottom.get(ValueLayout.JAVA_FLOAT, 0);
                float r = bRight.get(ValueLayout.JAVA_FLOAT, 0);
                float t = bTop.get(ValueLayout.JAVA_FLOAT, 0);
                if (!(l < r) || !(b < t)) {
                    // Empty/whitespace text runs have zero-area glyph bounds and paint no pixels;
                    // degenerate paths (e.g. a stroked hairline) are safer rasterized.
                    if (type == 1) continue;
                    return ObjectBoundsResult.bail();
                }
                MemorySegment clip = (MemorySegment) PageEditBindings.FPDFPageObj_GetClipPath
                        .invokeExact(obj);
                if (!clipIsNoOpOrContains(clip, l, b, r, t, scratch)) {
                    return ObjectBoundsResult.bail();
                }
                l -= originX;
                r -= originX;
                b -= originY;
                t -= originY;
                if (l < 0f) l = 0f;
                if (b < 0f) b = 0f;
                if (r > pageWidth) r = pageWidth;
                if (t > pageHeight) t = pageHeight;
                if (l >= r || b >= t) continue;

                if (l < minLeft) minLeft = l;
                if (b < minBottom) minBottom = b;
                if (r > maxRight) maxRight = r;
                if (t > maxTop) maxTop = t;
                foundAny = true;
            }

            if (!foundAny) return new ObjectBoundsResult(false, null);

            float pdfLeft = Math.max(0, minLeft - margin);
            float pdfBottom = Math.max(0, minBottom - margin);
            float pdfRight = Math.min(pageWidth, maxRight + margin);
            float pdfTop = Math.min(pageHeight, maxTop + margin);
            return new ObjectBoundsResult(false,
                    new Rect(pdfLeft, pdfBottom, pdfRight - pdfLeft, pdfTop - pdfBottom));
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return ObjectBoundsResult.bail();
        }
    }

    private static final int FPDF_ANNOT_LINK = AnnotationType.LINK.code();
    private static final int FPDF_ANNOT_FLAG_PRINT = 1 << 2;
    private static final int FPDF_SEGMENT_LINETO = 0;
    private static final int FPDF_SEGMENT_MOVETO = 2;

    static boolean hasPrintingAnnotations(MemorySegment rawPage, int annotCount) {
        if (AnnotationBindings.FPDFAnnot_GetSubtype == null
                || AnnotationBindings.FPDFAnnot_GetFlags == null) {
            return true;
        }
        try {
            for (int i = 0; i < annotCount; i++) {
                MemorySegment annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot
                        .invokeExact(rawPage, i);
                if (annot == null || annot.equals(MemorySegment.NULL)) return true;
                try {
                    int subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
                    if (subtype != FPDF_ANNOT_LINK) return true;
                    int flags = (int) AnnotationBindings.FPDFAnnot_GetFlags.invokeExact(annot);
                    if ((flags & FPDF_ANNOT_FLAG_PRINT) != 0) return true;
                } finally {
                    AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
                }
            }
            return false;
        } catch (Throwable t) {
            NativeRuntime.rethrowFatal(t);
            return true;
        }
    }

    static boolean clipIsNoOpOrContains(MemorySegment clip, float l, float b, float r, float t,
                                        BitmapScratch scratch) throws Throwable {
        if (clip == null || clip.equals(MemorySegment.NULL)) return true;
        if (PageEditBindings.FPDFClipPath_CountPaths == null) return false;
        int pathCount = (int) PageEditBindings.FPDFClipPath_CountPaths.invokeExact(clip);
        // PDFium returns -1 when m_ClipPath has no reference (no clip path on the object).
        // 0 means a non-empty clip path with zero vector paths (i.e. a text clip path) -> bail.
        if (pathCount < 0) return true;
        if (pathCount == 0 || pathCount > 8
                || PageEditBindings.FPDFClipPath_CountPathSegments == null
                || PageEditBindings.FPDFClipPath_GetPathSegment == null
                || PageEditBindings.FPDFPathSegment_GetPoint == null
                || PageEditBindings.FPDFPathSegment_GetType == null) {
            return false;
        }
        float[] xs = scratch.clipXs;
        float[] ys = scratch.clipYs;
        MemorySegment px = scratch.px;
        MemorySegment py = scratch.py;
        for (int p = 0; p < pathCount; p++) {
            int segCount = (int) PageEditBindings.FPDFClipPath_CountPathSegments
                    .invokeExact(clip, p);
            if (segCount < 4 || segCount > 5) return false;
            float minX = Float.MAX_VALUE;
            float minY = Float.MAX_VALUE;
            float maxX = -Float.MAX_VALUE;
            float maxY = -Float.MAX_VALUE;
            for (int s = 0; s < segCount; s++) {
                MemorySegment seg = (MemorySegment) PageEditBindings.FPDFClipPath_GetPathSegment
                        .invokeExact(clip, p, s);
                if (seg == null || seg.equals(MemorySegment.NULL)) return false;
                int segType = (int) PageEditBindings.FPDFPathSegment_GetType.invokeExact(seg);
                if (segType != FPDF_SEGMENT_LINETO && segType != FPDF_SEGMENT_MOVETO) return false;
                if ((int) PageEditBindings.FPDFPathSegment_GetPoint.invokeExact(seg, px, py) == 0) {
                    return false;
                }
                float x = px.get(ValueLayout.JAVA_FLOAT, 0);
                float y = py.get(ValueLayout.JAVA_FLOAT, 0);
                xs[s] = x;
                ys[s] = y;
                if (x < minX) minX = x;
                if (x > maxX) maxX = x;
                if (y < minY) minY = y;
                if (y > maxY) maxY = y;
            }
            for (int s = 0; s < segCount; s++) {
                if ((xs[s] != minX && xs[s] != maxX) || (ys[s] != minY && ys[s] != maxY)) {
                    return false;
                }
                if (s > 0 && xs[s] != xs[s - 1] && ys[s] != ys[s - 1]) return false;
            }
            if (l < minX || b < minY || r > maxX || t > maxY) return false;
        }
        return true;
    }

    static int[] findContentBounds(MemorySegment buffer, int bmpW, int bmpH, int stride,
                                   int whiteVal, int[] row, int[] whiteRow) {
        if (bmpW <= 0 || bmpH <= 0) return null;
        if (whiteVal <= 0) return null;
        if (whiteVal > 255) {
            return new int[] {0, 0, bmpW - 1, bmpH - 1};
        }

        int minX = bmpW;
        int minY = bmpH;
        int maxX = -1;
        int maxY = -1;
        boolean fullWidth = false;

        for (int y = 0; y < bmpH; y++) {
            long rowOffset = (long) y * stride;
            MemorySegment.copy(buffer, PIXEL_LAYOUT, rowOffset, row, 0, bmpW);
            if (Arrays.mismatch(row, 0, bmpW, whiteRow, 0, bmpW) < 0) continue;

            int first = -1;
            int last = -1;
            if (fullWidth) {
                for (int x = 0; x < bmpW; x++) {
                    if (isContentPixel(row[x], whiteVal)) {
                        first = x;
                        last = x;
                        break;
                    }
                }
            } else {
                for (int x = 0; x < bmpW; x++) {
                    if (isContentPixel(row[x], whiteVal)) {
                        first = x;
                        break;
                    }
                }
                if (first >= 0) {
                    if (maxX == bmpW - 1) {
                        last = bmpW - 1;
                    } else {
                        last = first;
                        for (int x = bmpW - 1; x > first; x--) {
                            if (isContentPixel(row[x], whiteVal)) {
                                last = x;
                                break;
                            }
                        }
                    }
                }
            }
            if (first < 0) continue;

            if (y < minY) minY = y;
            maxY = y;
            if (!fullWidth) {
                if (first < minX) minX = first;
                if (last > maxX) maxX = last;
                if (minX == 0 && maxX == bmpW - 1) fullWidth = true;
            }
        }

        if (maxX < 0) return null;
        return new int[] {minX, minY, maxX, maxY};
    }

    private static boolean isContentPixel(int pixel, int whiteVal) {
        int b = pixel & 0xFF;
        int g = (pixel >>> 8) & 0xFF;
        int r = (pixel >>> 16) & 0xFF;
        return r < whiteVal || g < whiteVal || b < whiteVal;
    }

    /**
     * Auto-crop all pages using text-based detection.
     *
     * @param doc    open PDF document
     * @param margin extra margin in PDF points around detected content
     * @return number of pages that were cropped
     */
    public static int cropAll(PdfDocument doc, float margin) {
        return cropAll(doc, margin, false);
    }

    /**
     * Auto-crop all pages.
     *
     * @param doc          open PDF document
     * @param margin       extra margin in PDF points around detected content
     * @param useBitmap    if true, use bitmap-based detection (slower but catches images);
     *                     if false, use text-based detection (fast)
     * @return number of pages that were cropped
     */
    public static int cropAll(PdfDocument doc, float margin, boolean useBitmap) {
        return cropAll(doc, margin, useBitmap, false);
    }

    /**
     * Auto-crop all pages with uniform option.
     *
     * @param doc       open PDF document
     * @param margin    extra margin in PDF points
     * @param useBitmap use bitmap-based detection
     * @param uniform   if true, compute the union of all content boxes and apply one crop to all pages
     * @return number of pages that were cropped
     */
    public static int cropAll(PdfDocument doc, float margin, boolean useBitmap, boolean uniform) {
        int count = doc.pageCount();
        if (count == 0) return 0;

        if (uniform) {
            // Compute the union of all content boxes
            float minLeft = Float.MAX_VALUE;
            float minBottom = Float.MAX_VALUE;
            float maxRight = -Float.MAX_VALUE;
            float maxTop = -Float.MAX_VALUE;
            boolean foundAny = false;

            if (useBitmap) {
                try (BitmapScratch scratch = new BitmapScratch()) {
                    for (int i = 0; i < count; i++) {
                        Rect bounds = detectContentBoundsBitmap(
                                doc, i, 72, 0.98f, margin, scratch);
                        if (bounds != null) {
                            float l = bounds.x();
                            float b = bounds.y();
                            float r = l + bounds.width();
                            float t = b + bounds.height();
                            if (l < minLeft) minLeft = l;
                            if (b < minBottom) minBottom = b;
                            if (r > maxRight) maxRight = r;
                            if (t > maxTop) maxTop = t;
                            foundAny = true;
                        }
                    }
                }
            } else {
                try (TextScratch scratch = new TextScratch()) {
                    for (int i = 0; i < count; i++) {
                        Rect bounds = detectContentBoundsText(doc, i, margin, scratch);
                        if (bounds != null) {
                            float l = bounds.x();
                            float b = bounds.y();
                            float r = l + bounds.width();
                            float t = b + bounds.height();
                            if (l < minLeft) minLeft = l;
                            if (b < minBottom) minBottom = b;
                            if (r > maxRight) maxRight = r;
                            if (t > maxTop) maxTop = t;
                            foundAny = true;
                        }
                    }
                }
            }

            if (!foundAny) return 0;

            Rect unionBox = new Rect(minLeft, minBottom, maxRight - minLeft, maxTop - minBottom);
            int cropped = 0;
            for (int i = 0; i < count; i++) {
                try (PdfPage page = doc.page(i)) {
                    PdfPageBoxes.setCropBox(page.rawHandle(), unionBox);
                    cropped++;
                }
            }
            return cropped;
        }

        // Per-page cropping
        int cropped = 0;
        if (useBitmap) {
            try (BitmapScratch scratch = new BitmapScratch()) {
                for (int i = 0; i < count; i++) {
                    Rect bounds = detectContentBoundsBitmap(
                            doc, i, 72, 0.98f, margin, scratch);
                    if (bounds != null) {
                        try (PdfPage page = doc.page(i)) {
                            PdfPageBoxes.setCropBox(page.rawHandle(), bounds);
                            cropped++;
                        }
                    }
                }
            }
        } else {
            try (TextScratch scratch = new TextScratch()) {
                for (int i = 0; i < count; i++) {
                    Rect bounds = detectContentBoundsText(doc, i, margin, scratch);
                    if (bounds != null) {
                        try (PdfPage page = doc.page(i)) {
                            PdfPageBoxes.setCropBox(page.rawHandle(), bounds);
                            cropped++;
                        }
                    }
                }
            }
        }
        return cropped;
    }

    static final class ObjectBoundsResult {
        final boolean bailed;
        final Rect bounds;

        private ObjectBoundsResult(boolean bailed, Rect bounds) {
            this.bailed = bailed;
            this.bounds = bounds;
        }

        static ObjectBoundsResult bail() {
            return new ObjectBoundsResult(true, null);
        }
    }

    @SuppressWarnings("MustBeClosedChecker") // arena field is closed by close()
    static final class TextScratch implements AutoCloseable {
        final Arena arena;
        final MemorySegment left;
        final MemorySegment right;
        final MemorySegment bottom;
        final MemorySegment top;

        TextScratch() {
            arena = Arena.ofConfined();
            left = arena.allocate(ValueLayout.JAVA_DOUBLE);
            right = arena.allocate(ValueLayout.JAVA_DOUBLE);
            bottom = arena.allocate(ValueLayout.JAVA_DOUBLE);
            top = arena.allocate(ValueLayout.JAVA_DOUBLE);
        }

        @Override
        public void close() {
            arena.close();
        }
    }

    @SuppressWarnings("MustBeClosedChecker") // arena field is closed by close()
    static final class BitmapScratch implements AutoCloseable {
        final Arena arena;
        final MemorySegment bLeft;
        final MemorySegment bBottom;
        final MemorySegment bRight;
        final MemorySegment bTop;
        final MemorySegment cR;
        final MemorySegment cG;
        final MemorySegment cB;
        final MemorySegment cA;
        final MemorySegment fillModePtr;
        final MemorySegment strokePtr;
        final MemorySegment px;
        final MemorySegment py;
        final float[] clipXs = new float[5];
        final float[] clipYs = new float[5];
        MemorySegment bitmap = MemorySegment.NULL;
        int bmpW;
        int bmpH;
        int[] row = new int[0];
        int[] whiteRow = new int[0];
        private boolean closed;

        BitmapScratch() {
            arena = Arena.ofConfined();
            bLeft = arena.allocate(ValueLayout.JAVA_FLOAT);
            bBottom = arena.allocate(ValueLayout.JAVA_FLOAT);
            bRight = arena.allocate(ValueLayout.JAVA_FLOAT);
            bTop = arena.allocate(ValueLayout.JAVA_FLOAT);
            cR = arena.allocate(ValueLayout.JAVA_INT);
            cG = arena.allocate(ValueLayout.JAVA_INT);
            cB = arena.allocate(ValueLayout.JAVA_INT);
            cA = arena.allocate(ValueLayout.JAVA_INT);
            fillModePtr = arena.allocate(ValueLayout.JAVA_INT);
            strokePtr = arena.allocate(ValueLayout.JAVA_INT);
            px = arena.allocate(ValueLayout.JAVA_FLOAT);
            py = arena.allocate(ValueLayout.JAVA_FLOAT);
        }

        MemorySegment ensureBitmap(int width, int height) {
            if (width == bmpW && height == bmpH) {
                return bitmap.equals(MemorySegment.NULL) ? null : bitmap;
            }
            destroyBitmap();
            bmpW = width;
            bmpH = height;
            row = new int[width];
            whiteRow = new int[width];
            Arrays.fill(whiteRow, 0xFFFFFFFF);
            try {
                bitmap = (MemorySegment) RenderBindings.FPDFBitmap_Create
                        .invokeExact(width, height, 0);
            } catch (Throwable t) {
                NativeRuntime.rethrowFatal(t);
                throw new JPDFiumException("FPDFBitmap_Create failed", t);
            }
            if (bitmap == null || bitmap.equals(MemorySegment.NULL)) {
                bitmap = MemorySegment.NULL;
                return null;
            }
            return bitmap;
        }

        private void destroyBitmap() {
            if (!bitmap.equals(MemorySegment.NULL)) {
                try {
                    PageEditBindings.FPDFBitmap_Destroy.invokeExact(bitmap);
                } catch (Throwable t) {
                    NativeRuntime.rethrowFatal(t);
                } finally {
                    bitmap = MemorySegment.NULL;
                }
            }
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try { // NOPMD - destroy bitmap before closing the scratch arena
                destroyBitmap();
            } finally {
                arena.close();
            }
        }
    }
}
