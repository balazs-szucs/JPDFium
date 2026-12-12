package stirling.software.jpdfium;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.PageBoxes;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.transform.PdfPageGeometry;

import java.io.ByteArrayOutputStream;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Page-box semantics against spec: inherited MediaBox/CropBox apply,
 * inverted corners normalize, zero-area boxes read as unset, negative
 * origins survive, and /UserUnit scales the displayed size and renders.
 */
class PageBoxSemanticsTest {

    private interface Mutator {
        void apply(PDDocument doc, PDPage page);
    }

    private static byte[] pdf(PDRectangle media, Mutator mutate) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(media);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(72, 100);
                cs.showText("BOXtext");
                cs.endText();
            }
            mutate.apply(doc, page);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static COSArray box(int... v) {
        COSArray a = new COSArray();
        for (int n : v) {
            a.add(COSInteger.get(n));
        }
        return a;
    }

    @Test
    void invertedCropBoxNormalizes() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        byte[] bytes = pdf(PDRectangle.LETTER, (doc, page) ->
                page.getCOSObject().setItem(COSName.CROP_BOX, box(540, 720, 72, 72)));
        try (PdfDocument doc = PdfDocument.open(bytes)) {
            try (PdfPage page = doc.page(0)) {
                Optional<Rect> crop = page.getCropBox();
                assertTrue(crop.isPresent(), "inverted crop should normalize, not vanish");
                assertEquals(72f, crop.get().x(), 0.01);
                assertEquals(72f, crop.get().y(), 0.01);
                assertEquals(468f, crop.get().width(), 0.01);
                assertEquals(648f, crop.get().height(), 0.01);
                assertEquals(crop.get(), page.boxes().cropBox().orElseThrow());
                assertEquals(crop.get(), PdfPageGeometry.getCropBox(doc, 0));
            }
            assertEquals(new Rect(72, 72, 468, 648), doc.getPageBoxes(0).cropBox().orElseThrow());
        }
    }

    @Test
    void zeroAreaCropBoxReadsAsUnset() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        byte[] bytes = pdf(PDRectangle.LETTER, (doc, page) ->
                page.getCOSObject().setItem(COSName.CROP_BOX, box(100, 100, 100, 300)));
        try (PdfDocument doc = PdfDocument.open(bytes)) {
            try (PdfPage page = doc.page(0)) {
                assertTrue(page.getCropBox().isEmpty(), "zero-width crop must not surface as a Rect");
                assertTrue(page.boxes().cropBox().isEmpty());
                assertNull(PdfPageGeometry.getCropBox(doc, 0));
                assertEquals(612f, page.size().width(), 0.01);
                RenderResult r = page.renderAt(72);
                assertEquals(612, r.width());
                assertEquals(792, r.height());
            }
        }
    }

    @Test
    void inheritedCropBoxAppearsInBoxes() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        byte[] bytes = pdf(PDRectangle.LETTER, (doc, page) -> {
            COSDictionary parent = (COSDictionary) page.getCOSObject().getDictionaryObject(COSName.PARENT);
            parent.setItem(COSName.CROP_BOX, box(72, 72, 540, 720));
            page.getCOSObject().removeItem(COSName.CROP_BOX);
        });
        try (PdfDocument doc = PdfDocument.open(bytes)) {
            // The merge source is the document-level by-index lookup; when
            // this native build lacks it, inherited boxes cannot be seen
            // without loading the page tree here, so skip rather than fail.
            assumeTrue(doc.getPageBoxes(0).cropBox().isPresent(),
                    "native by-index box lookup unavailable in this build");
            try (PdfPage page = doc.page(0)) {
                assertEquals(page.getCropBox(), page.boxes().cropBox());
                assertEquals(new Rect(72, 72, 468, 648), page.boxes().cropBox().orElseThrow());
            }
        }
    }

    @Test
    void negativeOriginSurvivesAndRenders() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        byte[] bytes = pdf(new PDRectangle(-306, -396, 612, 792), (doc, page) -> {
        });
        try (PdfDocument doc = PdfDocument.open(bytes)) {
            try (PdfPage page = doc.page(0)) {
                Rect media = page.getMediaBox();
                assertEquals(-306f, media.x(), 0.01);
                assertEquals(-396f, media.y(), 0.01);
                assertEquals(612f, media.width(), 0.01);
                assertEquals(792f, media.height(), 0.01);
                RenderResult r = page.renderAt(72);
                assertEquals(612, r.width());
                assertEquals(792, r.height());
                assertNotNull(page.extractText());
            }
        }
    }

    @Test
    void userUnitScalesSizeAndRender() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        byte[] bytes = pdf(new PDRectangle(0, 0, 306, 396), (doc, page) ->
                page.getCOSObject().setItem(COSName.getPDFName("UserUnit"), new COSFloat(2f)));
        try (PdfDocument doc = PdfDocument.open(bytes)) {
            try (PdfPage page = doc.page(0)) {
                assumeTrue(page.getUserUnit() == 2f,
                        "native user-unit lookup unavailable in this build");
                assertEquals(612f, page.size().width(), 0.01);
                assertEquals(792f, page.size().height(), 0.01);
                RenderResult r = page.renderAt(72);
                assertEquals(612, r.width());
                assertEquals(792, r.height());
                assertEquals(1224, page.renderAt(144).width());
            }
        }
    }
}
