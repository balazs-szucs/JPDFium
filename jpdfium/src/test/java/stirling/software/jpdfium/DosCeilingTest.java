package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.doc.ExtractedImage;
import stirling.software.jpdfium.doc.PdfImageExtractor;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * DoS ceilings measured with pathological PDFs: a stitched render past the hard pixel
 * ceiling must refuse with a clear exception instead of overflowing the canvas
 * allocation, and an image that declares huge dimensions with a tiny stream must be
 * refused before native decode allocates it.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class DosCeilingTest {

    @AfterEach
    void restore() {
        System.clearProperty("jpdfium.maxRenderPixels");
    }

    @Test
    void stitchedRenderAboveHardCeilingIsRefusedNotOverflow() throws Exception {
        // 40 pages of 2000x2000 pt at 300 dpi stitch to ~2.8e9 pixels: past the hard
        // ceiling, and past int range for the canvas raster (previously
        // NegativeArraySizeException). No page is rendered before the refusal.
        byte[] pdf;
        try (PDDocument doc = new PDDocument()) {
            for (int i = 0; i < 40; i++) {
                doc.addPage(new PDPage(new PDRectangle(2000, 2000)));
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            pdf = out.toByteArray();
        }
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PdfRenderer renderer = new PdfRenderer(doc);
            JPDFiumException e = assertThrows(JPDFiumException.class,
                    () -> renderer.renderCombinedImage(300));
            assertTrue(e.getMessage().contains("ceiling"), e.getMessage());
        }
    }

    @Test
    void dimensionLieImageIsRefusedOnRenderAndLeftOutOfExtraction() throws Exception {
        byte[] pdf = imagePdf(20000, 20000, 100_000);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            try (PdfPage page = doc.page(0)) {
                JPDFiumException e = assertThrows(JPDFiumException.class, () -> page.renderAt(72));
                assertTrue(e.getMessage().contains("20000x20000"), e.getMessage());
            }
            try (PdfPage page = doc.page(0)) {
                List<ExtractedImage> images = PdfImageExtractor.extract(
                        doc.rawHandleForRead(), page.rawHandleForRead(), 0);
                assertTrue(images.isEmpty(), "oversized declared image must be left out: " + images);
            }
        }
    }

    @Test
    void smallRealImageStillRenders() throws Exception {
        byte[] pdf = imagePdf(10, 10, 300);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            try (PdfPage page = doc.page(0)) {
                assertDoesNotThrow(() -> page.renderAt(72));
            }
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
}
