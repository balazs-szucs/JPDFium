package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Border rendering for builder-created annotations: {@code /BS} dashed
 * patterns, {@code /BE} cloudy effects, and border ({@code /C}) vs interior
 * ({@code /IC}) colors.
 *
 * <p>Assertions mirror the MuPDF oracle on equivalent synthetic
 * annotations: a {@code [6 3]} dash breaks the top edge into many runs, a
 * dashed border with no pattern falls back to the default {@code [3 3]}
 * dash (more, shorter runs), and a cloudy {@code /BE} border draws bumps
 * outside {@code /Rect} (which is why appearance generation grows the
 * rect). The generated appearance carries all three properties, so a
 * second viewer renders the same shape MuPDF renders statically.
 */
class PdfAnnotationBorderTest {

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    @Test
    void dashedCloudyAndInteriorBordersRenderAndReadBack() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = copyMinimal();
        Path output = Files.createTempFile("annotborder-", ".pdf");
        try {
            try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
                int dashed = PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.SQUARE)
                        .rect(100, 620, 200, 60).borderColor(0, 0, 255).borderWidth(3)
                        .borderStyle(EmbedPdfAnnotations.BORDER_STYLE_DASHED)
                        .borderDashPattern(6, 3).generateAppearance().build();
                int cloudy = PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.SQUARE)
                        .rect(100, 470, 200, 60).borderColor(255, 0, 0).borderWidth(3)
                        .borderStyle(EmbedPdfAnnotations.BORDER_STYLE_SOLID)
                        .borderEffect(2.0f).generateAppearance().build();
                int interior = PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.SQUARE)
                        .rect(100, 320, 200, 60).borderColor(0, 200, 200).interiorColor(255, 255, 0)
                        .borderWidth(3).borderStyle(EmbedPdfAnnotations.BORDER_STYLE_SOLID)
                        .generateAppearance().build();
                int solid = PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.SQUARE)
                        .rect(100, 170, 200, 60).borderColor(255, 0, 0).borderWidth(3)
                        .borderStyle(EmbedPdfAnnotations.BORDER_STYLE_SOLID)
                        .generateAppearance().build();
                int dashDefault = PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.SQUARE)
                        .rect(100, 20, 200, 60).borderColor(0, 178, 0).borderWidth(3)
                        .borderStyle(EmbedPdfAnnotations.BORDER_STYLE_DASHED)
                        .generateAppearance().build();

                // Read-back through the EmbedPDF wrappers.
                var dashedStyle = EmbedPdfAnnotations.getBorderStyle(page.rawHandle(), dashed);
                assertEquals(EmbedPdfAnnotations.BORDER_STYLE_DASHED, dashedStyle.style());
                assertEquals(3.0f, dashedStyle.width(), 0.01f);
                assertArrayEquals(new float[]{6.0f, 3.0f},
                        EmbedPdfAnnotations.getBorderDashPattern(page.rawHandle(), dashed), 0.01f);
                assertEquals(2.0f, EmbedPdfAnnotations.getBorderEffect(page.rawHandle(), cloudy).orElseThrow());
                assertTrue(EmbedPdfAnnotations.getBorderEffect(page.rawHandle(), dashed).isEmpty());
                assertArrayEquals(new int[]{0, 200, 200},
                        EmbedPdfAnnotations.getColor(page.rawHandle(), interior, 0).orElseThrow());
                assertArrayEquals(new int[]{255, 255, 0},
                        EmbedPdfAnnotations.getColor(page.rawHandle(), interior, 1).orElseThrow());
                // A dashed border with no pattern stores none (viewer default [3 3]).
                assertEquals(EmbedPdfAnnotations.BORDER_STYLE_DASHED,
                        EmbedPdfAnnotations.getBorderStyle(page.rawHandle(), dashDefault).style());
                assertEquals(0, EmbedPdfAnnotations.getBorderDashPattern(page.rawHandle(), dashDefault).length);
                assertEquals(EmbedPdfAnnotations.BORDER_STYLE_SOLID,
                        EmbedPdfAnnotations.getBorderStyle(page.rawHandle(), solid).style());

                doc.save(output);
            }

            // Re-open and render: dashed top edge is broken, cloudy bumps
            // reach past /Rect, interior fill is yellow inside a cyan border.
            try (PdfDocument doc = PdfDocument.open(output); PdfPage page = doc.page(0)) {
                BufferedImage img = page.renderAt(72).toBufferedImage();
                int dashedRuns = topRuns(img, 100, 620, 200, 60);
                int solidRuns = topRuns(img, 100, 170, 200, 60);
                int defaultRuns = topRuns(img, 100, 20, 200, 60);
                assertTrue(dashedRuns >= 8, "dashed border should break the top edge, runs=" + dashedRuns);
                assertTrue(solidRuns <= 2,
                        "solid control top edge should be (near-)continuous, runs=" + solidRuns);
                assertTrue(defaultRuns > dashedRuns,
                        "default [3 3] dash should have more runs than [6 3]: " + defaultRuns + " vs " + dashedRuns);

                int outsideCloudy = nonWhiteInRect(img, 100, 470 + 60 + 1, 200, 12);
                int outsideSolid = nonWhiteInRect(img, 100, 170 + 60 + 1, 200, 12);
                assertTrue(outsideCloudy > 50, "cloudy bumps should draw above /Rect, got " + outsideCloudy);
                assertTrue(outsideSolid == 0, "solid control should draw nothing above /Rect, got " + outsideSolid);

                int center = pixel(img, 200, 320 + 30);
                assertTrue(red(center) > 200 && green(center) > 200 && blue(center) < 50,
                        "interior should be filled yellow, got " + center);
                int top = pixel(img, 200, 320 + 60 - 2);
                assertTrue(red(top) < 80 && green(top) > 150 && blue(top) > 150,
                        "border should be cyan, got " + top);
            }
        } finally {
            Files.deleteIfExists(input);
            Files.deleteIfExists(output);
        }
    }

    @Test
    void embedPdfDirectBorderSettersApplyAndClear() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = copyMinimal();
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            int idx = PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.SQUARE)
                    .rect(100, 400, 200, 60).borderColor(255, 0, 0).interiorColor(255, 255, 0)
                    .borderWidth(2).generateAppearance().build();

            EmbedPdfAnnotations.setBorderStyle(page.rawHandle(), idx,
                    EmbedPdfAnnotations.BORDER_STYLE_DASHED, 2.0f);
            EmbedPdfAnnotations.setBorderDashPattern(page.rawHandle(), idx, 4.0f, 1.5f);
            EmbedPdfAnnotations.setBorderEffect(page.rawHandle(), idx, 1.0f);
            EmbedPdfAnnotations.generateAppearance(page.rawHandle(), idx);

            assertEquals(EmbedPdfAnnotations.BORDER_STYLE_DASHED,
                    EmbedPdfAnnotations.getBorderStyle(page.rawHandle(), idx).style());
            assertArrayEquals(new float[]{4.0f, 1.5f},
                    EmbedPdfAnnotations.getBorderDashPattern(page.rawHandle(), idx), 0.01f);
            assertEquals(1.0f, EmbedPdfAnnotations.getBorderEffect(page.rawHandle(), idx).orElseThrow());

            EmbedPdfAnnotations.clearBorderEffect(page.rawHandle(), idx);
            assertTrue(EmbedPdfAnnotations.getBorderEffect(page.rawHandle(), idx).isEmpty());
            EmbedPdfAnnotations.clearColor(page.rawHandle(), idx, 1);
            assertTrue(EmbedPdfAnnotations.getColor(page.rawHandle(), idx, 1).isEmpty(),
                    "clearColor(1) should remove the interior color");

            // An empty pattern removes /D (a dashed border then draws [3 3]).
            EmbedPdfAnnotations.setBorderDashPattern(page.rawHandle(), idx);
            assertEquals(0, EmbedPdfAnnotations.getBorderDashPattern(page.rawHandle(), idx).length);
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void borderEffectRejectsUnsupportedSubtype() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = copyMinimal();
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            int highlight = PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.HIGHLIGHT)
                    .rect(100, 400, 200, 20).color(255, 255, 0).generateAppearance().build();
            assertThrows(JPDFiumException.class,
                    () -> EmbedPdfAnnotations.setBorderEffect(page.rawHandle(), highlight, 2.0f),
                    "cloudy /BE is only supported for Square/Circle/Polygon/FreeText");
            assertThrows(JPDFiumException.class,
                    () -> EmbedPdfAnnotations.clearBorderEffect(page.rawHandle(), highlight));
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void invalidDashAndEffectValuesAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfAnnotationBuilder.on(java.lang.foreign.MemorySegment.NULL).borderDashPattern(-1, 3));
        assertThrows(IllegalArgumentException.class,
                () -> PdfAnnotationBuilder.on(java.lang.foreign.MemorySegment.NULL).borderDashPattern(Float.NaN));
        assertThrows(IllegalArgumentException.class,
                () -> PdfAnnotationBuilder.on(java.lang.foreign.MemorySegment.NULL).borderEffect(-0.5f));
        assertThrows(IllegalArgumentException.class,
                () -> EmbedPdfAnnotations.setBorderDashPattern(java.lang.foreign.MemorySegment.NULL, 0, -1));
        assertThrows(IllegalArgumentException.class,
                () -> EmbedPdfAnnotations.setBorderEffect(java.lang.foreign.MemorySegment.NULL, 0, Float.POSITIVE_INFINITY));
        assertThrows(IllegalArgumentException.class,
                () -> PdfAnnotationBuilder.on(java.lang.foreign.MemorySegment.NULL)
                        .type(AnnotationType.HIGHLIGHT).rect(0, 0, 10, 10).borderEffect(2.0f).build(),
                "builder should reject cloudy /BE for Highlight before creating it");
    }

    private static Path copyMinimal() throws Exception {
        try (InputStream is = PdfAnnotationBorderTest.class.getResourceAsStream("/pdfs/general/minimal.pdf")) {
            assertTrue(is != null, "minimal.pdf not found in test resources");
            Path input = Files.createTempFile("annotborder-in-", ".pdf");
            Files.write(input, is.readAllBytes());
            return input;
        }
    }

    /** Max non-white runs along rows just inside the rect's top edge (PDF coords). */
    private static int topRuns(BufferedImage img, int x, int y, int w, int h) {
        int best = 0;
        for (int dy = -3; dy <= 1; dy++) {
            int row = img.getHeight() - (y + h + dy);
            if (row < 0 || row >= img.getHeight()) continue;
            int runs = 0;
            boolean prev = false;
            for (int xx = x; xx < x + w; xx++) {
                boolean nonWhite = isNonWhite(img.getRGB(xx, row));
                if (nonWhite && !prev) runs++;
                prev = nonWhite;
            }
            best = Math.max(best, runs);
        }
        return best;
    }

    private static int nonWhiteInRect(BufferedImage img, int x, int yBottom, int w, int h) {
        int count = 0;
        for (int yy = yBottom; yy < yBottom + h; yy++) {
            int row = img.getHeight() - yy;
            if (row < 0 || row >= img.getHeight()) continue;
            for (int xx = x; xx < x + w; xx++) {
                if (isNonWhite(img.getRGB(xx, row))) count++;
            }
        }
        return count;
    }

    private static int pixel(BufferedImage img, int x, int yPdf) {
        return img.getRGB(x, img.getHeight() - yPdf);
    }

    private static boolean isNonWhite(int rgb) {
        return red(rgb) < 250 || green(rgb) < 250 || blue(rgb) < 250;
    }

    private static int red(int rgb) { return (rgb >> 16) & 0xFF; }
    private static int green(int rgb) { return (rgb >> 8) & 0xFF; }
    private static int blue(int rgb) { return rgb & 0xFF; }
}
