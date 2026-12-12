package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.DeflaterOutputStream;

import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.doc.PdfFormRenderer;
import stirling.software.jpdfium.doc.PdfLongImage;
import stirling.software.jpdfium.doc.RenderOptions;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.ImageFormat;
import stirling.software.jpdfium.model.PdfToImageOptions;

/** Legacy raw render paths and the converter stitch must enforce render ceilings. */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class RenderCeilingBypassTest {

    @AfterEach
    void restore() {
        System.clearProperty("jpdfium.maxRenderPixels");
    }

    @Test
    void longImageRefusesDeclaredOversizeImage() throws Exception {
        System.setProperty("jpdfium.maxRenderPixels", "1000000");
        try (PdfDocument doc = PdfDocument.open(imagePdf(4000, 4000, 100_000))) {
            JPDFiumException e = assertThrows(JPDFiumException.class,
                    () -> PdfLongImage.render(doc, 72, false));
            assertTrue(e.getMessage().contains("4000x4000"), e.getMessage());
        }
    }

    @Test
    void renderOptionsRefusesDeclaredOversizeImage() throws Exception {
        System.setProperty("jpdfium.maxRenderPixels", "1000000");
        try (PdfDocument doc = PdfDocument.open(imagePdf(4000, 4000, 100_000));
             PdfPage page = doc.page(0)) {
            JPDFiumException e = assertThrows(JPDFiumException.class,
                    () -> RenderOptions.builder().dpi(72).build()
                            .render(page.rawHandleForRead(), 612f, 792f));
            assertTrue(e.getMessage().contains("4000x4000"), e.getMessage());
        }
    }

    @Test
    void formRenderRefusesDeclaredOversizeImage() throws Exception {
        System.setProperty("jpdfium.maxRenderPixels", "1000000");
        try (PdfDocument doc = PdfDocument.open(imagePdf(4000, 4000, 100_000))) {
            JPDFiumException e = assertThrows(JPDFiumException.class,
                    () -> PdfFormRenderer.renderPage(doc, 0, 72));
            assertTrue(e.getMessage().contains("4000x4000"), e.getMessage());
        }
    }

    @Test
    void longImageHonoursConfiguredCap() throws Exception {
        System.setProperty("jpdfium.maxRenderPixels", "1000000");
        // 20 letter pages at 150 dpi stitch to 42M pixels, over the configured 1M bound.
        try (PdfDocument doc = PdfDocument.open(manyPagesPdf(20, 612f, 792f))) {
            JPDFiumException e = assertThrows(JPDFiumException.class,
                    () -> PdfLongImage.render(doc, 150, false));
            assertTrue(e.getMessage().contains("ceiling"), e.getMessage());
        }
    }

    @Test
    void converterCombinedRefusesAboveHardCeiling() throws Exception {
        // 16 pages of 1000x1000pt at 300 dpi stitch to ~278M pixels, over the hard ceiling.
        Path dir = Files.createTempDirectory("render-ceiling-refuse");
        try (PdfDocument doc = PdfDocument.open(manyPagesPdf(16, 1000f, 1000f))) {
            JPDFiumException e = assertThrows(JPDFiumException.class,
                    () -> PdfImageConverter.pdfToImages(doc,
                            PdfToImageOptions.builder().format(ImageFormat.PNG).dpi(300)
                                    .singleImage(true).build(),
                            dir));
            assertTrue(e.getMessage().contains("ceiling"), e.getMessage());
        }
    }

    @Test
    void legacyPathsStillRenderSmallDeclaredImage() throws Exception {
        System.setProperty("jpdfium.maxRenderPixels", "1000000");
        try (PdfDocument doc = PdfDocument.open(imagePdf(10, 10, 300))) {
            BufferedImage img = assertDoesNotThrow(() -> PdfLongImage.render(doc, 72, false));
            assertEquals(612, img.getWidth());
            assertEquals(792, img.getHeight());
            try (PdfPage page = doc.page(0)) {
                BufferedImage viaOpts = assertDoesNotThrow(() -> RenderOptions.builder().dpi(72).build()
                        .render(page.rawHandleForRead(), 612f, 792f));
                assertEquals(612, viaOpts.getWidth());
            }
            assertDoesNotThrow(() -> PdfFormRenderer.renderPage(doc, 0, 72));
        }
    }

    @Test
    void converterCombinedStillRendersNormalDocument() throws Exception {
        Path dir = Files.createTempDirectory("render-ceiling-ok");
        try (PdfDocument doc = PdfDocument.open(manyPagesPdf(3, 612f, 792f))) {
            List<Path> files = PdfImageConverter.pdfToImages(doc,
                    PdfToImageOptions.builder().format(ImageFormat.PNG).dpi(72)
                            .singleImage(true).build(),
                    dir);
            assertEquals(1, files.size());
            assertTrue(Files.size(files.get(0)) > 0);
        }
    }

    /** One letter page drawing a declared {@code w}x{@code h} RGB image with a tiny flate stream. */
    private static byte[] imagePdf(int w, int h, int decodedBytes) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            ByteArrayOutputStream packed = new ByteArrayOutputStream();
            try (DeflaterOutputStream deflate = new DeflaterOutputStream(packed)) {
                deflate.write(new byte[decodedBytes]);
            }
            COSStream image = doc.getDocument().createCOSStream();
            image.setItem(COSName.TYPE, COSName.XOBJECT);
            image.setItem(COSName.SUBTYPE, COSName.IMAGE);
            image.setItem(COSName.WIDTH, COSInteger.get(w));
            image.setItem(COSName.HEIGHT, COSInteger.get(h));
            image.setItem(COSName.BITS_PER_COMPONENT, COSInteger.get(8));
            image.setItem(COSName.COLORSPACE, COSName.DEVICERGB);
            image.setItem(COSName.FILTER, COSName.FLATE_DECODE);
            try (var out = image.createRawOutputStream()) {
                packed.writeTo(out);
            }
            COSDictionary xobjects = new COSDictionary();
            xobjects.setItem(COSName.getPDFName("Im1"), image);
            PDResources resources = new PDResources();
            resources.getCOSObject().setItem(COSName.XOBJECT, xobjects);
            page.setResources(resources);
            org.apache.pdfbox.pdmodel.common.PDStream content =
                    new org.apache.pdfbox.pdmodel.common.PDStream(doc);
            try (var out = content.getCOSObject().createRawOutputStream()) {
                out.write("q 612 0 0 792 0 0 cm /Im1 Do Q\n".getBytes(StandardCharsets.US_ASCII));
            }
            page.setContents(content);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] manyPagesPdf(int pages, float wPt, float hPt) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage(new PDRectangle(wPt, hPt));
                doc.addPage(page);
                try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                    cs.beginText();
                    cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    cs.newLineAtOffset(72, hPt - 72);
                    cs.showText("page " + i);
                    cs.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
