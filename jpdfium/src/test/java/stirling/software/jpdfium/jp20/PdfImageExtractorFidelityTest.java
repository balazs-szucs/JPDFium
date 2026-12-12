package stirling.software.jpdfium.jp20;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.ExtractedImage;
import stirling.software.jpdfium.doc.PdfImageDpiReport;
import stirling.software.jpdfium.doc.PdfImageExtractor;
import stirling.software.jpdfium.model.ColorSpaceType;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfImageExtractorFidelityTest {

    static Path zooDir() {
        Path cur = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        while (cur != null) {
            Path cand = cur.resolve("subagents/jp20-imgapi/zoo");
            if (Files.isDirectory(cand)) return cand;
            cur = cur.getParent();
        }
        return null;
    }

    static List<ExtractedImage> extract(String caseName, int pageIndex) throws Exception {
        Path zoo = zooDir();
        assumeTrue(zoo != null, "image zoo not found (subagents/jp20-imgapi/zoo)");
        Path pdf = zoo.resolve(caseName + ".pdf");
        assumeTrue(Files.exists(pdf), "missing zoo case " + caseName);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            try (PdfPage page = doc.page(pageIndex)) {
                return PdfImageExtractor.extract(doc.rawHandle(), page.rawHandle(), pageIndex);
            }
        }
    }

    static ExtractedImage only(String caseName) throws Exception {
        List<ExtractedImage> imgs = extract(caseName, 0);
        assertEquals(1, imgs.size(), caseName + " image count");
        return imgs.get(0);
    }

    static int px(ExtractedImage img, int x, int y) {
        BufferedImage bi = img.toBufferedImage();
        return bi.getRGB(x, y);
    }

    static void assertClose(int actualArgb, int expectedRgb, int tol, String what) {
        for (int sh : new int[]{16, 8, 0}) {
            int a = (actualArgb >> sh) & 0xFF;
            int e = (expectedRgb >> sh) & 0xFF;
            assertTrue(Math.abs(a - e) <= tol,
                    what + ": channel@" + sh + " actual=" + a + " expected=" + e);
        }
    }

    @Test
    void flateRgbReportsStoredMetadataAndRaw() throws Exception {
        ExtractedImage img = only("01-flate-rgb8");
        assertEquals(16, img.width());
        assertEquals(16, img.height());
        assertEquals(ColorSpaceType.DEVICE_RGB, img.colorSpace(), "01 colorspace");
        assertEquals(24, img.bitsPerPixel(), "01 bpp must be stored bpp, not rendered 32");
        assertNotNull(img.rawBytes(), "01 raw (encoded) bytes must be present");
        assertEquals("FlateDecode", img.filter());
        assertEquals(0xFF000000, px(img, 0, 0), "01 TL");
        assertEquals(0xFFFF007F, px(img, 15, 0), "01 TR");
        assertEquals(0xFFFFFFFF, px(img, 15, 15), "01 BR");
    }

    @Test
    void grayAndOneBitReportTrueColorSpaceAndBpp() throws Exception {
        ExtractedImage gray = only("02-flate-gray8");
        assertEquals(ColorSpaceType.DEVICE_GRAY, gray.colorSpace());
        assertEquals(8, gray.bitsPerPixel());
        assertNotNull(gray.rawBytes());
        assertEquals(0xFF2D2D2D, px(gray, 0, 15), "gray8 BL stored sample 45");
        assertEquals(0xFF646464, px(gray, 5, 5), "gray8 (5,5) stored sample 100");

        ExtractedImage one = only("04-flate-gray1");
        assertEquals(ColorSpaceType.DEVICE_GRAY, one.colorSpace());
        assertEquals(1, one.bitsPerPixel(), "1-bit bpp");
        assertEquals(0xFF000000, px(one, 0, 0));
    }

    @Test
    void cmykReportsCmykNotRgb() throws Exception {
        ExtractedImage img = only("03-flate-cmyk8");
        assertEquals(ColorSpaceType.DEVICE_CMYK, img.colorSpace(), "CMYK must not be reported as RGB");
        assertEquals(32, img.bitsPerPixel(), "CMYK8 derived bpp (native metadata says 24)");
        assertNotNull(img.rawBytes());
        assertClose(px(img, 0, 0), 0xCBC37A, 16, "03 TL");
    }

    @Test
    void dctSaveWritesTheEmbeddedJpegBytes() throws Exception {
        ExtractedImage img = only("06-dct-rgb");
        assertNotNull(img.rawBytes(), "DCT raw bytes");
        assertEquals(0xFF, img.rawBytes()[0] & 0xFF);
        assertEquals(0xD8, img.rawBytes()[1] & 0xFF);
        Path tmp = Files.createTempFile("jp20-", ".bin");
        try {
            img.save(tmp);
            assertArrayEquals(img.rawBytes(), Files.readAllBytes(tmp),
                    "save() of a DCT image must write the embedded JPEG, not a PNG re-encode");
        } finally { Files.deleteIfExists(tmp); }

        ExtractedImage cmyk = only("07-dct-cmyk");
        assertEquals(ColorSpaceType.DEVICE_CMYK, cmyk.colorSpace());
        assertNotNull(cmyk.rawBytes());
        assertEquals(0xD8, cmyk.rawBytes()[1] & 0xFF, "Adobe CMYK JPEG SOI");
    }

    @Test
    void jpxRawPreservedAndSavedAsJp2() throws Exception {
        ExtractedImage img = only("08-jpx-rgb");
        assertEquals("JPXDecode", img.filter());
        assertNotNull(img.rawBytes(), "JPX raw codestream");
        assertEquals(0x0C, img.rawBytes()[3] & 0xFF);
        assertEquals('j', img.rawBytes()[4] & 0xFF);
        Path tmp = Files.createTempFile("jp20-", ".bin");
        try {
            img.save(tmp);
            assertArrayEquals(img.rawBytes(), Files.readAllBytes(tmp), "JPX save must write raw codestream");
        } finally { Files.deleteIfExists(tmp); }
    }

    @Test
    void ccittAndJbig2DecodeToBilevelPixels() throws Exception {
        for (String c : new String[]{"05-ccitt-g4", "09-jbig2"}) {
            ExtractedImage img = only(c);
            assertEquals(100, img.width(), c);
            assertEquals(ColorSpaceType.DEVICE_GRAY, img.colorSpace(), c + " cs");
            assertNotNull(img.rawBytes(), c + " raw");
            assertEquals(0xFFFFFFFF, px(img, 0, 0), c + " TL white (MuPDF render)");
            assertEquals(0xFF000000, px(img, 99, 0), c + " TR black (MuPDF render)");
            assertEquals(0xFFFFFFFF, px(img, 0, 99), c + " BL white (MuPDF render)");
        }
    }

    @Test
    void ascii85FlateAndPredictorGiveStoredPixels() throws Exception {
        ExtractedImage ref = only("01-flate-rgb8");
        for (String c : new String[]{"10-ascii85-flate-rgb", "22-flate-predictor-rgb"}) {
            ExtractedImage img = only(c);
            assertArrayEquals(ref.decodedBytes(), img.decodedBytes(), c + " decoded == 01 decoded");
            assertNotNull(img.rawBytes(), c + " raw");
        }
    }

    @Test
    void smaskBaseColoursSurviveInTransparentRegion() throws Exception {
        ExtractedImage img = only("12-smask-rgb");
        assertEquals(0xFFFF0000, px(img, 15, 0), "SMask TR must stay red in stored pixels");
        assertEquals(0xFFFF0000, px(img, 0, 0), "SMask TL red");
        assertEquals(768, img.decodedBytes().length, "SMask decoded = RGB bitmap (3bpp), not BGRA");
    }

    @Test
    void imageMaskIsStencilNotColouredShape() throws Exception {
        ExtractedImage img = only("13-imagemask");
        assertEquals(0xFFFFFFFF, px(img, 0, 0), "mask TL stencil 255");
        assertEquals(0xFF000000, px(img, 1, 0), "mask x=1 stencil 0");
    }

    @Test
    void inlineImageIsVisibleToExtractor() throws Exception {
        ExtractedImage img = only("14-inline-rgb");
        assertEquals("none", img.filter());
        assertEquals(768, img.rawBytes().length, "inline raw = stored sample bytes");
        assertEquals(0xFFFF007F, px(img, 15, 0));
    }

    @Test
    void formNestedImageIsFound() throws Exception {
        ExtractedImage img = only("15-form-nested");
        assertEquals(16, img.width());
        assertEquals(0xFFFF0000, px(img, 15, 0), "form TR red quadrant");
        assertEquals(0xFF0000FF, px(img, 0, 15), "form BL blue quadrant");
    }

    @Test
    void duplicatePlacementsAreReportedPerPlacement() throws Exception {
        List<ExtractedImage> p0 = extract("16-duplicate", 0);
        List<ExtractedImage> p1 = extract("16-duplicate", 1);
        assertEquals(2, p0.size(), "page0 two placements");
        assertEquals(1, p1.size(), "page1 one placement");
        assertArrayEquals(p0.get(0).decodedBytes(), p0.get(1).decodedBytes(), "same XObject, same pixels");
        assertArrayEquals(p0.get(0).rawBytes(), p0.get(1).rawBytes(), "same XObject, same raw");
    }

    @Test
    void flippedAndRotatedGiveStoredOrientationPixels() throws Exception {
        ExtractedImage ref = only("01-flate-rgb8");
        for (String c : new String[]{"17-flipped-rgb", "18-rotated90-rgb"}) {
            ExtractedImage img = only(c);
            assertArrayEquals(ref.decodedBytes(), img.decodedBytes(),
                    c + " decoded must be stored orientation, not placement-transformed");
            assertEquals(0xFF000000, px(img, 0, 0), c + " TL stored");
        }
    }

    @Test
    void invertedDecodeIndexAndGray16() throws Exception {
        ExtractedImage inv = only("19-decode-inverted-gray");
        assertEquals(ColorSpaceType.DEVICE_GRAY, inv.colorSpace());
        assertEquals(0xFFFFFFFF, px(inv, 0, 0), "Decode [1 0] inverts: stored 0 renders white");

        ExtractedImage idx = only("20-indexed-rgb");
        assertEquals(ColorSpaceType.INDEXED, idx.colorSpace(), "Indexed must not be reported as RGB");
        assertEquals(0xFF00C800, px(idx, 0, 0), "indexed TL palette green");

        ExtractedImage g16 = only("21-gray16-flate");
        assertEquals(ColorSpaceType.DEVICE_GRAY, g16.colorSpace());
        assertEquals(16, g16.bitsPerPixel(), "gray16 derived bpp (native metadata says 24)");
        assertClose(px(g16, 15, 0), 0xF0F0F0, 2, "gray16 TR (MuPDF 240, PDFium truncates >>8)");
    }

    @Test
    void transparencyFlagFiltersAndRenderedBitmap() throws Exception {
        ExtractedImage plain = only("01-flate-rgb8");
        assertFalse(plain.hasTransparency());
        assertEquals(List.of("FlateDecode"), plain.filters());
        assertTrue(plain.decodedIsNormalizedBitmap());
        assertEquals(768, plain.decodedBytes().length, "normalised RGB bitmap is 3bpp BGR");
        assertNotNull(plain.renderedBytes());
        assertEquals(1024, plain.renderedBytes().length, "rendered bitmap is BGRA w*h*4");

        ExtractedImage smask = only("12-smask-rgb");
        assertTrue(smask.hasTransparency(), "SMask image must report transparency");
        int tr = 15 * 4;
        assertEquals(0, smask.renderedBytes()[tr + 3] & 0xFF, "SMask rendered TR alpha");
        assertEquals(0xFF, smask.renderedBytes()[3] & 0xFF, "SMask rendered TL alpha");
        assertEquals(0xFF, smask.renderedBytes()[2] & 0xFF, "SMask rendered TL red (BGRA)");

        assertEquals(List.of("FlateDecode"), only("10-ascii85-flate-rgb").filters());
    }

    @Test
    void renderedBitmapKeepsPlacementTransformDecodedDoesNot() throws Exception {
        ExtractedImage flipped = only("17-flipped-rgb");
        assertEquals(127, flipped.renderedBytes()[0] & 0xFF, "flipped rendered TL blue");
        assertEquals(255, flipped.renderedBytes()[2] & 0xFF, "flipped rendered TL red");
        assertEquals(0, flipped.decodedBytes()[0] & 0xFF, "flipped decoded TL blue");
        assertEquals(0, flipped.decodedBytes()[2] & 0xFF, "flipped decoded TL red");
    }

    @Test
    void dpiReportFindsFormNestedImage() throws Exception {
        Path zoo = zooDir();
        assumeTrue(zoo != null);
        try (PdfDocument doc = PdfDocument.open(zoo.resolve("15-form-nested.pdf"))) {
            var report = PdfImageDpiReport.analyze(doc);
            assertEquals(1, report.totalImages(), "DPI report must recurse into forms");
            assertEquals(16, report.images().get(0).pixelWidth());
        }
    }

    @Test
    void runLengthAndStatsAgreeWithExtract() throws Exception {
        ExtractedImage img = only("11-runlength-gray8");
        assertEquals(ColorSpaceType.DEVICE_GRAY, img.colorSpace());
        assertEquals("RunLengthDecode", img.filter());
        assertNotNull(img.rawBytes());

        Path zoo = zooDir();
        assumeTrue(zoo != null);
        try (PdfDocument doc = PdfDocument.open(zoo.resolve("15-form-nested.pdf"));
             PdfPage page = doc.page(0)) {
            var stats = PdfImageExtractor.stats(page.rawHandle());
            assertEquals(1, stats.totalImages(), "stats must recurse into forms like extract");
        }
    }
}
