package stirling.software.jpdfium.doc;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.crop.CropTestPdfGenerator;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PageEditBindings;
import stirling.software.jpdfium.panama.TextPageBindings;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Fast-bounds tests for {@link PdfAutoCrop}: packed text parity, object and
 * bitmap detection fallbacks, scratch reuse, and pure-Java row scanner parity.
 */
class PdfAutoCropFastBoundsTest {

    private static final ValueLayout.OfInt PIXEL_LAYOUT =
            ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    @Test
    void findContentBoundsMatchesNaiveScalarScanner() {
        Random random = new Random(20261229L);
        for (int iteration = 0; iteration < 80; iteration++) {
            int width = 1 + random.nextInt(48);
            int height = 1 + random.nextInt(32);
            int stride = width * 4 + random.nextInt(4) * 4;
            int whiteVal = switch (iteration % 5) {
                case 0 -> -3;
                case 1 -> 0;
                case 2 -> 256 + random.nextInt(40);
                case 3 -> 1 + random.nextInt(255);
                default -> 249;
            };
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment buffer = arena.allocate((long) stride * height);
                buffer.fill((byte) 0x5A);
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) {
                        int pixel = randomPixel(random, iteration);
                        buffer.set(PIXEL_LAYOUT,
                                (long) y * stride + (long) x * 4, pixel);
                    }
                }
                int[] row = new int[width];
                int[] whiteRow = new int[width];
                Arrays.fill(whiteRow, 0xFFFFFFFF);
                int[] expected = naiveBounds(buffer, width, height, stride, whiteVal);
                int[] actual = PdfAutoCrop.findContentBounds(
                        buffer, width, height, stride, whiteVal, row, whiteRow);
                assertArrayEquals(expected, actual, "iteration " + iteration);
            }
        }
    }

    @Test
    void findContentBoundsHandlesBlankWhiteAndExtremePixels() {
        try (Arena arena = Arena.ofConfined()) {
            int width = 7;
            int height = 5;
            int stride = width * 4 + 12;
            MemorySegment buffer = arena.allocate((long) stride * height);
            buffer.fill((byte) 0xFF);
            int[] row = new int[width];
            int[] whiteRow = new int[width];
            Arrays.fill(whiteRow, 0xFFFFFFFF);

            assertNull(PdfAutoCrop.findContentBounds(
                    buffer, width, height, stride, 249, row, whiteRow));
            assertNull(PdfAutoCrop.findContentBounds(
                    buffer, width, height, stride, 0, row, whiteRow));
            assertNull(PdfAutoCrop.findContentBounds(
                    buffer, 0, height, stride, 249, row, whiteRow));
            assertNull(PdfAutoCrop.findContentBounds(
                    buffer, width, 0, stride, 249, row, whiteRow));
            assertArrayEquals(new int[] {0, 0, width - 1, height - 1},
                    PdfAutoCrop.findContentBounds(
                            buffer, width, height, stride, 300, row, whiteRow));

            buffer.set(PIXEL_LAYOUT, 2L * stride + 5L * 4, 0xFFFEFEFE);
            assertNull(PdfAutoCrop.findContentBounds(
                    buffer, width, height, stride, 249, row, whiteRow));
            assertArrayEquals(new int[] {5, 2, 5, 2},
                    PdfAutoCrop.findContentBounds(
                            buffer, width, height, stride, 255, row, whiteRow));
        }
    }

    @Test
    void findContentBoundsEarlyExitStillFindsFullWidthRowRange() {
        try (Arena arena = Arena.ofConfined()) {
            int width = 9;
            int height = 6;
            int stride = width * 4;
            MemorySegment buffer = arena.allocate((long) stride * height);
            buffer.fill((byte) 0xFF);
            int[] row = new int[width];
            int[] whiteRow = new int[width];
            Arrays.fill(whiteRow, 0xFFFFFFFF);

            buffer.set(PIXEL_LAYOUT, 1L * stride, 0xFF000000);
            buffer.set(PIXEL_LAYOUT, 1L * stride + (long) (width - 1) * 4, 0xFF000000);
            buffer.set(PIXEL_LAYOUT, 4L * stride + 4L * 4, 0xFF000000);
            int[] expected = naiveBounds(buffer, width, height, stride, 249);
            int[] actual = PdfAutoCrop.findContentBounds(
                    buffer, width, height, stride, 249, row, whiteRow);
            assertArrayEquals(expected, actual);
        }
    }

    @Test
    void textFastPathMatchesLegacyCharBoxesOnMultiPagePdf() throws Throwable {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf = CropTestPdfGenerator.multiPagePdf();
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            for (int page = 0; page < doc.pageCount(); page++) {
                for (float margin : new float[] {0f, 10f}) {
                    Rect expected = legacyTextBounds(doc, page, margin);
                    Rect actual = PdfAutoCrop.detectContentBoundsText(doc, page, margin);
                    assertNotNull(actual, "page " + page + " should have text");
                    assertEquals(expected.x(), actual.x(), 0.01f, "x page " + page);
                    assertEquals(expected.y(), actual.y(), 0.01f, "y page " + page);
                    assertEquals(expected.width(), actual.width(), 0.01f,
                            "width page " + page);
                    assertEquals(expected.height(), actual.height(), 0.01f,
                            "height page " + page);
                }
            }
        }
    }

    @Test
    void blankPageShortCircuitsToNull() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        try (PdfDocument doc = PdfDocument.open(CropTestPdfGenerator.plainLetterPdf())) {
            assertNull(PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f));
            assertNull(PdfAutoCrop.detectContentBoundsText(doc, 0));
        }
    }

    @Test
    void objectFastPathMatchesKnownFilledRectAndFallsBackForImage() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pathPdf = filledRectPdf(100f, 200f, 100f, 50f);
        try (PdfDocument doc = PdfDocument.open(pathPdf)) {
            Rect bounds = PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 0f);
            assertNotNull(bounds);
            assertRectNear(new Rect(100f, 200f, 100f, 50f), bounds, 1.5f);
        }

        try (PdfDocument doc = PdfDocument.open(CropTestPdfGenerator.twoToneImagePdf())) {
            Rect bounds = PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 0f);
            assertNotNull(bounds);
            assertRectNear(new Rect(100f, 100f, 200f, 200f), bounds, 2f);
        }
    }

    @Test
    void whiteCoverRectForcesBitmapFallbackAndHidesDarkContent() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf = whiteCoverPdf();
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertNull(PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 0f));
        }
    }

    @Test
    void clippedPathFallsBackWhenClippingAndFastPathsWhenContaining() throws Throwable {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        // Clip rect [50, 50, 150, 150] fully contains object [80, 80, 130, 130] -> fast path hits.
        byte[] containedPdf = clippedRectPdf(50f, 50f, 100f, 100f, 80f, 80f, 50f, 50f);
        try (PdfDocument doc = PdfDocument.open(containedPdf);
             PdfPage page = doc.page(0);
             PdfAutoCrop.BitmapScratch scratch = new PdfAutoCrop.BitmapScratch()) {
            int objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(page.rawHandle());
            PdfAutoCrop.ObjectBoundsResult fast = PdfAutoCrop.tryDetectObjectBounds(
                    page.rawHandle(), objCount, page.size().width(), page.size().height(),
                    0.98f, 0f, scratch);
            assertFalse(fast.bailed, "containing rectangular clip should hit fast path");
            assertNotNull(fast.bounds);
            assertRectNear(new Rect(80f, 80f, 50f, 50f), fast.bounds, 1.5f);
        }

        // Clip rect [90, 90, 120, 120] actively clips object [80, 80, 130, 130] -> must bail to raster.
        byte[] activeClipPdf = clippedRectPdf(90f, 90f, 30f, 30f, 80f, 80f, 50f, 50f);
        try (PdfDocument doc = PdfDocument.open(activeClipPdf);
             PdfPage page = doc.page(0);
             PdfAutoCrop.BitmapScratch scratch = new PdfAutoCrop.BitmapScratch()) {
            int objCount = (int) PageEditBindings.FPDFPage_CountObjects.invokeExact(page.rawHandle());
            PdfAutoCrop.ObjectBoundsResult fast = PdfAutoCrop.tryDetectObjectBounds(
                    page.rawHandle(), objCount, page.size().width(), page.size().height(),
                    0.98f, 0f, scratch);
            assertTrue(fast.bailed, "active clip intersecting object must bail to bitmap");
            Rect bounds = PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 0f);
            assertNotNull(bounds);
            assertRectNear(new Rect(90f, 90f, 30f, 30f), bounds, 2f);
        }
    }

    @Test
    void parsedPdfWithNonPrintingLinkHitsFastPathAndDegenerateType3Bails() throws Throwable {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf;
        try (PDDocument pd = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            PDAnnotationLink link = new PDAnnotationLink();
            link.setRectangle(new PDRectangle(70f, 680f, 120f, 20f));
            link.setPrinted(false);
            page.getAnnotations().add(link);
            pd.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(pd, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12f);
                cs.newLineAtOffset(100f, 650f);
                cs.showText("Hello AutoCrop");
                cs.endText();
            }
            pdf = save(pd);
        }
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0);
             PdfAutoCrop.BitmapScratch scratch = new PdfAutoCrop.BitmapScratch()) {
            int annotCount = (int) AnnotationBindings.FPDFPage_GetAnnotCount
                    .invokeExact(page.rawHandle());
            assertEquals(1, annotCount);
            assertFalse(PdfAutoCrop.hasPrintingAnnotations(page.rawHandle(), annotCount),
                    "non-printing link annotation should not force rasterization");
            int objCount = (int) PageEditBindings.FPDFPage_CountObjects
                    .invokeExact(page.rawHandle());
            PdfAutoCrop.ObjectBoundsResult fast = PdfAutoCrop.tryDetectObjectBounds(
                    page.rawHandle(), objCount, page.size().width(), page.size().height(),
                    0.98f, 0f, scratch);
            assertFalse(fast.bailed,
                    "parsed PDF with empty clip path and non-printing link should hit fast path");
            assertNotNull(fast.bounds);
            assertTrue(fast.bounds.x() >= 95f && fast.bounds.x() <= 105f);
            assertTrue(fast.bounds.y() >= 645f && fast.bounds.y() <= 655f);
        }

        // Type3 font with /FontBBox [0 0 0 0] reports zero-height text bounds yet renders visible
        // ink: tryDetectObjectBounds must bail to raster instead of returning null (false blank).
        byte[] type3Pdf;
        try (InputStream in = PdfAutoCropFastBoundsTest.class.getResourceAsStream(
                "/pdfs/general/type3-object-streams.pdf")) {
            assertNotNull(in, "missing type3-object-streams.pdf");
            type3Pdf = in.readAllBytes();
        }
        try (PdfDocument doc = PdfDocument.open(type3Pdf)) {
            Rect bounds = PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 0f);
            assertNotNull(bounds, "Type3 page must not return false blank");
        }
    }

    @Test
    void invertedMediaBoxNormalizesOriginForObjectBounds() throws Throwable {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf;
        try (PDDocument pd = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(0f, 792f, 612f, -792f));
            pd.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(pd, page)) {
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.addRect(100f, 200f, 120f, 60f);
                cs.fill();
            }
            pdf = save(pd);
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            Rect bounds = PdfAutoCrop.detectContentBoundsBitmap(doc, 0, 72, 0.98f, 0f);
            assertNotNull(bounds, "inverted MediaBox must not return false blank");
            assertRectNear(new Rect(100f, 200f, 120f, 60f), bounds, 2f);
        }
    }

    @Test
    void cropAllReusesScratchAcrossPages() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        byte[] pdf = CropTestPdfGenerator.multiPagePdf();
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            int cropped = PdfAutoCrop.cropAll(doc, 0f, true, false);
            assertEquals(3, cropped);
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            int cropped = PdfAutoCrop.cropAll(doc, 0f, false, true);
            assertEquals(3, cropped);
        }
    }

    @Test
    void textBoundsPreservesUnmappedType3Glyphs() throws Throwable {
        assumeTrue(NativeRuntime.isFull(), "needs real PDFium native library");
        String[] resources = {
            "/pdfs/general/incremental-xref-update.pdf",
            "/pdfs/general/type3-object-streams.pdf"
        };
        for (String resource : resources) {
            byte[] pdf;
            try (InputStream in = PdfAutoCropFastBoundsTest.class.getResourceAsStream(resource)) {
                assertNotNull(in, "missing resource " + resource);
                pdf = in.readAllBytes();
            }
            try (PdfDocument doc = PdfDocument.open(pdf)) {
                Rect expected = legacyTextBounds(doc, 0, 0f);
                Rect actual = PdfAutoCrop.detectContentBoundsText(doc, 0, 0f);
                assertNotNull(expected, resource);
                assertNotNull(actual, resource);
                assertEquals(expected.x(), actual.x(), 0.01f, "x " + resource);
                assertEquals(expected.y(), actual.y(), 0.01f, "y " + resource);
                assertEquals(expected.width(), actual.width(), 0.01f, "width " + resource);
                assertEquals(expected.height(), actual.height(), 0.01f, "height " + resource);
            }
        }
    }

    private static int randomPixel(Random random, int iteration) {
        int kind = random.nextInt(8);
        if (kind == 0) return 0xFFFFFFFF;
        if (kind < 4) {
            int shade = 235 + random.nextInt(21);
            return 0xFF000000 | (shade << 16) | (shade << 8) | shade;
        }
        int r = random.nextInt(256);
        int g = random.nextInt(256);
        int b = random.nextInt(256);
        int alpha = random.nextInt(256);
        if (iteration % 7 == 0) alpha = 0;
        return (alpha << 24) | (r << 16) | (g << 8) | b;
    }

    private static int[] naiveBounds(MemorySegment buffer, int width, int height,
                                     int stride, int whiteVal) {
        if (width <= 0 || height <= 0) return null;
        int minX = width;
        int minY = height;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int pixel = buffer.get(PIXEL_LAYOUT, (long) y * stride + (long) x * 4);
                int b = pixel & 0xFF;
                int g = (pixel >>> 8) & 0xFF;
                int r = (pixel >>> 16) & 0xFF;
                if (r < whiteVal || g < whiteVal || b < whiteVal) {
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                }
            }
        }
        if (maxX < 0) return null;
        return new int[] {minX, minY, maxX, maxY};
    }

    private static Rect legacyTextBounds(PdfDocument doc, int pageIndex, float margin)
            throws Throwable {
        try (PdfPage page = doc.page(pageIndex)) {
            MemorySegment textPage = (MemorySegment) TextPageBindings.FPDFText_LoadPage
                    .invokeExact(page.rawHandle());
            assertNotNull(textPage);
            try {
                int charCount = (int) TextPageBindings.FPDFText_CountChars.invokeExact(textPage);
                try (Arena arena = Arena.ofConfined()) {
                    MemorySegment left = arena.allocate(ValueLayout.JAVA_DOUBLE);
                    MemorySegment right = arena.allocate(ValueLayout.JAVA_DOUBLE);
                    MemorySegment bottom = arena.allocate(ValueLayout.JAVA_DOUBLE);
                    MemorySegment top = arena.allocate(ValueLayout.JAVA_DOUBLE);
                    float minLeft = Float.MAX_VALUE;
                    float minBottom = Float.MAX_VALUE;
                    float maxRight = -Float.MAX_VALUE;
                    float maxTop = -Float.MAX_VALUE;
                    boolean foundAny = false;
                    for (int i = 0; i < charCount; i++) {
                        int ok = (int) TextPageBindings.FPDFText_GetCharBox.invokeExact(
                                textPage, i, left, right, bottom, top);
                        if (ok == 0) continue;
                        float l = (float) left.get(ValueLayout.JAVA_DOUBLE, 0);
                        float r = (float) right.get(ValueLayout.JAVA_DOUBLE, 0);
                        float b = (float) bottom.get(ValueLayout.JAVA_DOUBLE, 0);
                        float t2 = (float) top.get(ValueLayout.JAVA_DOUBLE, 0);
                        if (l == r && b == t2) continue;
                        if (l < minLeft) minLeft = l;
                        if (r > maxRight) maxRight = r;
                        if (b < minBottom) minBottom = b;
                        if (t2 > maxTop) maxTop = t2;
                        foundAny = true;
                    }
                    if (!foundAny) return null;
                    minLeft = Math.max(0, minLeft - margin);
                    minBottom = Math.max(0, minBottom - margin);
                    maxRight += margin;
                    maxTop += margin;
                    return new Rect(minLeft, minBottom, maxRight - minLeft, maxTop - minBottom);
                }
            } finally {
                TextPageBindings.FPDFText_ClosePage.invokeExact(textPage);
            }
        }
    }

    private static void assertRectNear(Rect expected, Rect actual, float delta) {
        assertEquals(expected.x(), actual.x(), delta, "x");
        assertEquals(expected.y(), actual.y(), delta, "y");
        assertEquals(expected.width(), actual.width(), delta, "width");
        assertEquals(expected.height(), actual.height(), delta, "height");
    }

    private static byte[] filledRectPdf(float x, float y, float w, float h) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.addRect(x, y, w, h);
                cs.fill();
            }
            return save(doc);
        }
    }

    private static byte[] whiteCoverPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.addRect(100f, 100f, 100f, 100f);
                cs.fill();
                cs.setNonStrokingColor(1f, 1f, 1f);
                cs.addRect(50f, 50f, 200f, 200f);
                cs.fill();
            }
            return save(doc);
        }
    }

    private static byte[] clippedRectPdf(float cx, float cy, float cw, float ch,
                                         float rx, float ry, float rw, float rh) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.saveGraphicsState();
                cs.addRect(cx, cy, cw, ch);
                cs.clip();
                cs.setNonStrokingColor(0f, 0f, 0f);
                cs.addRect(rx, ry, rw, rh);
                cs.fill();
                cs.restoreGraphicsState();
            }
            return save(doc);
        }
    }

    private static byte[] save(PDDocument doc) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        doc.save(out);
        return out.toByteArray();
    }
}
