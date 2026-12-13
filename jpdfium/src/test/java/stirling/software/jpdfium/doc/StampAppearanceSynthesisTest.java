package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * AP-less Stamp annotations ({@code /Name}-only, no {@code /AP}) render as
 * nothing in PDFium (0 ink) even though viewers draw them from their name.
 * JPDFium synthesises a bordered-word appearance in Java before the native
 * render/flatten. Fixture: {@code pdfs/apless-stamp/input.pdf} (8 stamps,
 * 7 AP-less + 1 with a real AP as control), all rects on a 400x400 page.
 */
class StampAppearanceSynthesisTest {

    // Rects in PDF points {x0, y0, x1, y1}, matching annotation order 0..7.
    private static final int[][] RECTS = {
            {50, 300, 250, 350},   // 0 Approved      /C[1 0 0]
            {50, 210, 250, 260},   // 1 Draft         /C[0 0 1]
            {50, 120, 250, 170},   // 2 Received      (no /C)
            {50, 30, 250, 80},     // 3 (no /Name)    /C[0 0.6 0]
            {280, 300, 380, 350},  // 4 Final         control WITH /AP
            {280, 210, 380, 260},  // 5 Confidential  /C[0.5]
            {280, 120, 380, 170},  // 6 TopSecret     /C[0 1 1 0]
            {280, 30, 380, 80}};   // 7 Expired       /C[0 0 0] /CA 0.5

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    private static Path freshFixture() throws Exception {
        Path input;
        try (InputStream is = StampAppearanceSynthesisTest.class
                .getResourceAsStream("/pdfs/apless-stamp/input.pdf")) {
            assertNotNull(is, "apless-stamp/input.pdf not found in test resources");
            input = Files.createTempFile("apless-stamp-", ".pdf");
            Files.write(input, is.readAllBytes());
        }
        return input;
    }

    @Test
    void stampWordingMapping() {
        assertEquals("APPROVED", PdfStampAppearances.stampText("Approved"));
        assertEquals("AS IS", PdfStampAppearances.stampText("AsIs"));
        assertEquals("FOR PUBLIC RELEASE", PdfStampAppearances.stampText("ForPublicRelease"));
        assertEquals("TOP SECRET", PdfStampAppearances.stampText("TopSecret"));
        assertEquals("Received", PdfStampAppearances.stampText("Received"));
        assertEquals("Draft", PdfStampAppearances.stampText(null));
        assertEquals("Draft", PdfStampAppearances.stampText("  "));
    }

    @Test
    void aplessStampsRenderAfterRenderTriggeredSynthesis() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = freshFixture();

        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            assertEquals(8, PdfAnnotations.count(page.rawHandleForRead()));
            for (int i = 0; i < 8; i++) {
                if (i == 4) continue;
                assertTrue(!EmbedPdfAnnotations.hasAppearanceStream(page.rawHandleForRead(), i, 0),
                        "fixture stamp " + i + " must start AP-less");
            }

            // No explicit synthesis call: the render itself must synthesise.
            BufferedImage img = page.renderImage(72);

            for (int i = 0; i < 8; i++) {
                assertTrue(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandleForRead(), i, 0),
                        "stamp " + i + " must have an appearance after render");
            }
            assertInk(img, 0, 100, "Approved (red)");
            assertInk(img, 1, 100, "Draft (blue)");
            assertInk(img, 2, 100, "Received (custom name, black)");
            assertInk(img, 3, 100, "no-/Name stamp (green)");
            assertInk(img, 4, 500, "control stamp with real AP (unchanged)");
            assertInk(img, 5, 50, "Confidential (gray /C)");
            assertInk(img, 6, 50, "TopSecret (CMYK /C)");
            assertInk(img, 7, 50, "Expired (/CA 0.5)");

            // Colours come from /C (gray/CMYK expanded), opacity from /CA.
            assertTrue(countInRect(img, 0, (r, g, b) -> r > 150 && g < 100 && b < 100) > 100,
                    "Approved stamp must be red");
            assertTrue(countInRect(img, 1, (r, g, b) -> b > 150 && r < 100 && g < 100) > 100,
                    "Draft stamp must be blue");
            assertTrue(countInRect(img, 5, (r, g, b) -> Math.abs(r - g) < 12 && Math.abs(g - b) < 12
                    && r > 80 && r < 180) > 50, "Confidential stamp must be mid-gray");
            assertTrue(countInRect(img, 6, (r, g, b) -> r > 150 && g < 100 && b < 100) > 50,
                    "TopSecret CMYK [0 1 1 0] must render red");
            assertTrue(countInRect(img, 7, (r, g, b) -> r > 90 && r < 180
                    && Math.abs(r - g) < 12 && Math.abs(g - b) < 12) > 50,
                    "Expired black stamp at /CA 0.5 must render half-strength gray over white");
        }
    }

    @Test
    void explicitSynthesisIsIdempotent() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = freshFixture();

        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            int made = PdfStampAppearances.synthesizeMissingAppearances(
                    page.rawDocHandle(), page.rawHandle());
            assertEquals(7, made, "seven AP-less stamps must be synthesised");
            int again = PdfStampAppearances.synthesizeMissingAppearances(
                    page.rawDocHandle(), page.rawHandle());
            assertEquals(0, again, "second pass must find nothing left to synthesise");
            assertEquals(1, doc.pageCount(), "scratch pages must be removed");

            BufferedImage img = page.renderImage(72);
            assertInk(img, 0, 100, "Approved after explicit synthesis");
            assertInk(img, 4, 500, "control after explicit synthesis");
        }
    }

    @Test
    void synthesizedAppearancesPersistThroughSave() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = freshFixture();
        Path output = Files.createTempFile("apless-stamp-out-", ".pdf");

        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            page.renderImage(72); // triggers synthesis
            doc.save(output);
        }

        try (PdfDocument doc = PdfDocument.open(output); PdfPage page = doc.page(0)) {
            assertEquals(1, doc.pageCount(), "no scratch page may leak into the saved file");
            assertEquals(8, PdfAnnotations.count(page.rawHandleForRead()));
            BufferedImage img = page.renderImage(72);
            assertInk(img, 0, 100, "Approved after save/reopen");
            assertInk(img, 1, 100, "Draft after save/reopen");
            assertInk(img, 6, 50, "TopSecret after save/reopen");
            assertInk(img, 4, 500, "control after save/reopen");
        }
    }

    @Test
    void pageFlattenBakesAplessStamps() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = freshFixture();

        Path output = Files.createTempFile("apless-stamp-pageflatten-", ".pdf");
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            page.flatten();
            assertEquals(0, PdfAnnotations.count(page.rawHandleForRead()),
                    "flatten must consume every annotation");
            doc.save(output);
        }
        // Reopen before rendering: rendering the still-open page instance right
        // after flattening is stale in the bridge (even for a pre-existing AP),
        // while the saved file contains the baked appearances.
        try (PdfDocument doc = PdfDocument.open(output); PdfPage page = doc.page(0)) {
            BufferedImage img = page.renderImage(72);
            assertInk(img, 0, 100, "Approved baked by PdfPage.flatten()");
            assertInk(img, 1, 100, "Draft baked by PdfPage.flatten()");
            assertInk(img, 4, 500, "control baked by PdfPage.flatten()");
        }
    }

    @Test
    void documentFlattenPageBakesAplessStamps() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        Path input = freshFixture();

        try (PdfDocument doc = PdfDocument.open(input)) {
            doc.flattenPage(0);
            try (PdfPage page = doc.page(0)) {
                assertEquals(0, PdfAnnotations.count(page.rawHandleForRead()),
                        "doc flattenPage must consume every annotation");
                BufferedImage img = page.renderImage(72);
                assertInk(img, 0, 100, "Approved baked by PdfDocument.flattenPage()");
                assertInk(img, 5, 50, "Confidential baked by PdfDocument.flattenPage()");
            }
        }
    }

    private interface RgbPredicate {
        boolean test(int r, int g, int b);
    }

    private static int countInRect(BufferedImage img, int idx, RgbPredicate p) {
        int[] rect = RECTS[idx];
        int h = img.getHeight();
        int count = 0;
        for (int y = h - rect[3]; y < h - rect[1]; y++) {
            for (int x = rect[0]; x < rect[2]; x++) {
                int rgb = img.getRGB(x, y);
                if (p.test((rgb >> 16) & 0xFF, (rgb >> 8) & 0xFF, rgb & 0xFF)) {
                    count++;
                }
            }
        }
        return count;
    }

    private static void assertInk(BufferedImage img, int idx, int min, String label) {
        int ink = countInRect(img, idx, (r, g, b) -> (r << 16 | g << 8 | b) != 0xFFFFFF);
        assertTrue(ink > min, label + ": expected >" + min + " ink pixels, got " + ink);
    }
}
