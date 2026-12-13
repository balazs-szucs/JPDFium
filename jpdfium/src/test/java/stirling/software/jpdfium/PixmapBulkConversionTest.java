package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferInt;
import java.io.ByteArrayOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.doc.PdfLongImage;
import stirling.software.jpdfium.model.ColorType;
import stirling.software.jpdfium.panama.NativeRuntime;

/**
 * Pixel-identity checks for the bulk pixmap-to-BufferedImage routes
 * ({@code renderImage(dpi, ColorType)} RGB/ARGB and {@link PdfLongImage})
 * against direct per-pixel references (the legacy {@code renderAt} + pack
 * route, and a manually composed long-image canvas). No wall-clock asserts.
 */
class PixmapBulkConversionTest {

    /** Two pages with odd point sizes so pixel widths and centering offsets are odd/even mixes. */
    private static byte[] synthPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            BufferedImage img = new BufferedImage(64, 48, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = img.createGraphics();
            for (int y = 0; y < 48; y++) {
                g.setColor(new Color((y * 5) & 0xFF, 128, 255 - ((y * 5) & 0xFF)));
                g.fillRect(0, y, 64, 1);
            }
            g.dispose();
            PDImageXObject pdImg = LosslessFactory.createFromImage(doc, img);

            PDPage p0 = new PDPage(new PDRectangle(555.5f, 777.7f));
            doc.addPage(p0);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p0)) {
                cs.setNonStrokingColor(0.85f, 0.1f, 0.1f);
                cs.addRect(20, 20, 300, 250);
                cs.fill();
                cs.setNonStrokingColor(0.1f, 0.2f, 0.7f);
                cs.addRect(200, 400, 250, 200);
                cs.fill();
                cs.drawImage(pdImg, 40, 500, 200, 150);
            }
            PDPage p1 = new PDPage(new PDRectangle(612f, 792f));
            doc.addPage(p1);
            try (PDPageContentStream cs = new PDPageContentStream(doc, p1)) {
                cs.setNonStrokingColor(0.1f, 0.6f, 0.2f);
                cs.addRect(50, 50, 400, 300);
                cs.fill();
                cs.drawImage(pdImg, 300, 450, 180, 135);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static void assertSamePixels(BufferedImage expected, BufferedImage actual, String label) {
        assertEquals(expected.getWidth(), actual.getWidth(), label + " width");
        assertEquals(expected.getHeight(), actual.getHeight(), label + " height");
        for (int y = 0; y < expected.getHeight(); y++) {
            for (int x = 0; x < expected.getWidth(); x++) {
                assertEquals(expected.getRGB(x, y), actual.getRGB(x, y), label + " @ " + x + "," + y);
            }
        }
    }

    @Test
    void colorTypeRgbArgbIdenticalToPackReference() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "bulk render route requires real PDFium natives");
        byte[] pdf = synthPdf();
        for (int dpi : new int[]{72, 150}) {
            try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
                BufferedImage rgbRef = page.renderAt(dpi, false).toBufferedImage(false);
                BufferedImage rgb = page.renderImage(dpi, ColorType.RGB);
                assertEquals(BufferedImage.TYPE_INT_RGB, rgb.getType());
                assertSamePixels(rgbRef, rgb, "RGB@" + dpi);

                BufferedImage argbRef = page.renderAt(dpi, true).toBufferedImage(true);
                BufferedImage argb = page.renderImage(dpi, ColorType.ARGB);
                assertEquals(BufferedImage.TYPE_INT_ARGB, argb.getType());
                assertSamePixels(argbRef, argb, "ARGB@" + dpi);
                // ARGB raster ints must also match verbatim (BGRA bytes == ARGB int on LE).
                assertArrayEquals(((DataBufferInt) argbRef.getRaster().getDataBuffer()).getData(),
                        ((DataBufferInt) argb.getRaster().getDataBuffer()).getData(), "ARGB raw@" + dpi);

                BufferedImage nullType = page.renderImage(dpi, (ColorType) null);
                assertSamePixels(rgbRef, nullType, "nullColorType@" + dpi);
            }
        }
    }

    @Test
    void grayBinaryControlsUnchanged() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "render controls require real PDFium natives");
        byte[] pdf = synthPdf();
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
            BufferedImage grayRef = page.renderAt(72, false).toBufferedImage(ColorType.GRAY);
            BufferedImage gray = page.renderImage(72, ColorType.GRAY);
            assertEquals(BufferedImage.TYPE_BYTE_GRAY, gray.getType());
            assertSamePixels(grayRef, gray, "GRAY");

            BufferedImage binRef = page.renderAt(72, false).toBufferedImage(ColorType.BINARY);
            BufferedImage bin = page.renderImage(72, ColorType.BINARY);
            assertEquals(BufferedImage.TYPE_BYTE_BINARY, bin.getType());
            assertArrayEquals(((DataBufferByte) binRef.getRaster().getDataBuffer()).getData(),
                    ((DataBufferByte) bin.getRaster().getDataBuffer()).getData(), "BINARY raw");
        }
    }

    @Test
    void longImageBulkIdenticalToComposedReference() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "long-image bulk route requires real PDFium natives");
        byte[] pdf = synthPdf();
        int dpi = 72;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            // Reference canvas composed with Graphics2D from per-page renders,
            // mirroring PdfLongImage geometry: float-truncated page sizes,
            // horizontal centering, 1px light-gray separator, white fill.
            int[] ws = new int[2];
            int[] hs = new int[2];
            BufferedImage[] pages = new BufferedImage[2];
            int maxW = 0, totalH = 1;
            try (PdfPage p0 = doc.page(0); PdfPage p1 = doc.page(1)) {
                ws[0] = (int) (p0.size().width() * dpi / 72.0f);
                hs[0] = (int) (p0.size().height() * dpi / 72.0f);
                ws[1] = (int) (p1.size().width() * dpi / 72.0f);
                hs[1] = (int) (p1.size().height() * dpi / 72.0f);
                pages[0] = p0.renderImage(dpi, false);
                pages[1] = p1.renderImage(dpi, false);
            }
            maxW = Math.max(ws[0], ws[1]);
            totalH = hs[0] + 1 + hs[1];
            BufferedImage expected = new BufferedImage(maxW, totalH, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = expected.createGraphics();
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, maxW, totalH);
            g.drawImage(pages[0], (maxW - ws[0]) / 2, 0, null);
            g.setColor(Color.LIGHT_GRAY);
            g.fillRect(0, hs[0], maxW, 1);
            g.drawImage(pages[1], (maxW - ws[1]) / 2, hs[0] + 1, null);
            g.dispose();

            BufferedImage actual = PdfLongImage.render(doc, dpi, true);
            assertEquals(BufferedImage.TYPE_INT_RGB, actual.getType());
            assertSamePixels(expected, actual, "longImage");
            // Legacy per-pixel setRGB on TYPE_INT_RGB stores alpha bits 0 in
            // the page rectangles; the bulk copy masks the BGRx pad byte off
            // to preserve exactly that (Graphics2D-composed reference raws
            // differ there, so compare against the legacy property instead).
            int[] raw = ((DataBufferInt) actual.getRaster().getDataBuffer()).getData();
            for (int pg = 0; pg < 2; pg++) {
                int x0 = (maxW - ws[pg]) / 2;
                int y0 = pg == 0 ? 0 : hs[0] + 1;
                for (int y = y0; y < y0 + hs[pg]; y++) {
                    for (int x = x0; x < x0 + ws[pg]; x++) {
                        int idx = y * maxW + x;
                        assertEquals(expected.getRGB(x, y) & 0xFFFFFF, raw[idx],
                                "longImage raw page-rect @ " + x + "," + y);
                    }
                }
            }
            assertTrue(actual.getWidth() == maxW && actual.getHeight() == totalH);
        }
    }
}
