package stirling.software.jpdfium;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBoolean;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSFloat;
import org.apache.pdfbox.cos.COSInteger;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.doc.Annotation;
import stirling.software.jpdfium.doc.AnnotationType;
import stirling.software.jpdfium.doc.PdfThreeDAnnotations;
import stirling.software.jpdfium.model.ColorType;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.model.RenderResult;
import stirling.software.jpdfium.text.PdfTextExtractor;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 3D annotations ({@code /3D} with a {@code /3DD} U3D/PRC model stream and
 * {@code /3DV} view dictionaries) through the Java render/extract paths.
 *
 * <p>PDFium never rasterises the model itself. With a fallback appearance
 * stream ({@code /AP}) that appearance is what renders; without one the raw
 * native render is blank and {@code PdfPage.renderImage} draws a labelled
 * placeholder instead. These tests synthesise minimal 3D annotation PDFs
 * with PDFBox (which has no 3D annotation class, so the dictionaries and
 * streams are built at COS level) and pin that behaviour down. Nothing here
 * may crash: open, annotate-list, render and text extraction all complete.
 */
class ThreeDAnnotationTest {

    // Annotation rectangle in unrotated PDF points: [100,400]-[300,600].
    private static final float ANN_X = 100;
    private static final float ANN_Y = 400;
    private static final float ANN_W = 200;
    private static final float ANN_H = 200;

    // ---- pure unit tests (no native required) ----

    @Test
    void annotationIsThreeD() {
        Annotation threeD = new Annotation(0, AnnotationType.THREE_D,
                new Rect(0, 0, 10, 10), 4, Optional.of("model"));
        assertTrue(threeD.isThreeD());
        Annotation text = new Annotation(1, AnnotationType.TEXT,
                new Rect(0, 0, 10, 10), 4, Optional.of("note"));
        assertFalse(text.isThreeD());
    }

    @Test
    void renderBehaviourIsNamedFromFallbackAppearance() {
        Rect rect = new Rect(ANN_X, ANN_Y, ANN_W, ANN_H);
        PdfThreeDAnnotations.ThreeDAnnotationInfo withAp =
                new PdfThreeDAnnotations.ThreeDAnnotationInfo(0, rect, 4, true, true, true);
        assertEquals(PdfThreeDAnnotations.RenderBehaviour.FALLBACK_APPEARANCE_RENDERED,
                withAp.renderBehaviour());
        assertTrue(withAp.isVisibleInRender());

        PdfThreeDAnnotations.ThreeDAnnotationInfo withoutAp =
                new PdfThreeDAnnotations.ThreeDAnnotationInfo(0, rect, 4, true, true, false);
        assertEquals(PdfThreeDAnnotations.RenderBehaviour.NO_FALLBACK_APPEARANCE_BLANK,
                withoutAp.renderBehaviour());
        assertTrue(withoutAp.isVisibleInRender());

        // Hidden (0x02), invisible (0x01) and no-view (0x20) annotations are
        // not shown by the on-screen view, printable (0x04) or not.
        assertFalse(new PdfThreeDAnnotations.ThreeDAnnotationInfo(0, rect, 0x02, true, true, false)
                .isVisibleInRender());
        assertFalse(new PdfThreeDAnnotations.ThreeDAnnotationInfo(0, rect, 0x01, true, true, false)
                .isVisibleInRender());
        assertFalse(new PdfThreeDAnnotations.ThreeDAnnotationInfo(0, rect, 0x20, true, true, false)
                .isVisibleInRender());
    }

    // ---- integration tests (real PDFium) ----

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void detectsU3dAndPrcWithAndWithoutFallbackAppearance() throws Exception {
        for (String subtype : List.of("U3D", "PRC")) {
            for (boolean withAp : List.of(true, false)) {
                String label = subtype + " withAp=" + withAp;
                try (PdfDocument doc = PdfDocument.open(threeDPdf(subtype, withAp, 0));
                     PdfPage page = doc.page(0)) {
                    assertTrue(page.annotations().stream().anyMatch(Annotation::isThreeD), label);
                    List<PdfThreeDAnnotations.ThreeDAnnotationInfo> infos = page.threeDAnnotations();
                    assertEquals(1, infos.size(), label);
                    PdfThreeDAnnotations.ThreeDAnnotationInfo info = infos.getFirst();
                    assertEquals(0, info.index(), label);
                    assertEquals(ANN_X, info.rect().x(), label);
                    assertEquals(ANN_Y, info.rect().y(), label);
                    assertEquals(ANN_W, info.rect().width(), label);
                    assertEquals(ANN_H, info.rect().height(), label);
                    assertTrue(info.hasModelStream(), label + ": /3DD must be detected");
                    assertTrue(info.hasViewDictionaries(), label + ": /3DV must be detected");
                    assertEquals(withAp, info.hasFallbackAppearance(), label);
                    assertEquals(withAp
                                    ? PdfThreeDAnnotations.RenderBehaviour.FALLBACK_APPEARANCE_RENDERED
                                    : PdfThreeDAnnotations.RenderBehaviour.NO_FALLBACK_APPEARANCE_BLANK,
                            info.renderBehaviour(), label);
                    if (subtype.equals("U3D") && withAp) {
                        List<PdfThreeDAnnotations.LocatedThreeDInfo> located =
                                PdfThreeDAnnotations.list(doc);
                        assertEquals(1, located.size(), label);
                        assertEquals(0, located.getFirst().pageIndex(), label);
                    }
                }
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void rendersFallbackAppearanceWhenPresent() throws Exception {
        // The /AP /N form fills the annotation rect solid red; that fallback
        // appearance (not the model) is what must come out of the render.
        try (PdfDocument doc = PdfDocument.open(threeDPdf("U3D", true, 0));
             PdfPage page = doc.page(0)) {
            BufferedImage image = page.renderImage(72);
            int centreY = image.getHeight() - 500;
            assertEquals(0xFF0000, image.getRGB(200, centreY) & 0xFFFFFF,
                    "fallback appearance must be rendered at the annot centre");

            BufferedImage viaRenderer = new PdfRenderer(doc).renderImageWithDPI(0, 72);
            assertEquals(0xFF0000, viaRenderer.getRGB(200, centreY) & 0xFFFFFF,
                    "PdfRenderer must render the fallback appearance too");
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void placeholderDrawnWhenNoFallbackAppearance() throws Exception {
        for (String subtype : List.of("U3D", "PRC")) {
            try (PdfDocument doc = PdfDocument.open(threeDPdf(subtype, false, 0));
                 PdfPage page = doc.page(0)) {
                BufferedImage image = page.renderImage(72);
                int centreY = image.getHeight() - 500;
                assertNotEquals(0xFFFFFF, image.getRGB(200, centreY) & 0xFFFFFF,
                        subtype + ": centre of a no-AP 3D annot must not be blank white");
                int nonWhite = 0;
                for (int y = image.getHeight() - 600; y < image.getHeight() - 400; y++) {
                    for (int x = 100; x < 300; x++) {
                        if ((image.getRGB(x, y) & 0xFFFFFF) != 0xFFFFFF) {
                            nonWhite++;
                        }
                    }
                }
                assertTrue(nonWhite > 1000,
                        subtype + ": placeholder must cover the annot rect, saw " + nonWhite);
                // Outside the annotation the page is untouched...
                assertEquals(0xFFFFFF, image.getRGB(20, image.getHeight() - 50) & 0xFFFFFF,
                        subtype + ": area outside the 3D annot must stay white");
                // ...and ordinary page content still rendered (blue rect).
                assertEquals(0x0000FF, image.getRGB(97, image.getHeight() - 110) & 0xFFFFFF,
                        subtype + ": page content outside the 3D annot must still render");

                BufferedImage gray = page.renderImage(72, ColorType.GRAY);
                assertNotNull(gray, subtype);
                assertNotEquals(0xFFFFFF, gray.getRGB(200, centreY) & 0xFFFFFF,
                        subtype + ": placeholder must also be visible in gray");
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void placeholderFollowsPageRotation() throws Exception {
        // 90 degrees: unrotated rect [100,400]-[300,600] displays at
        // x[400,600], y-from-top[100,300] in the 792x612 image.
        try (PdfDocument doc = PdfDocument.open(threeDPdf("U3D", false, 90));
             PdfPage page = doc.page(0)) {
            assertEquals(1, page.rotation());
            assertEquals(ANN_X, page.threeDAnnotations().getFirst().rect().x(),
                    "annot rects stay in unrotated page coordinates");
            BufferedImage image = page.renderImage(72);
            assertEquals(792, image.getWidth());
            assertEquals(612, image.getHeight());
            assertNotEquals(0xFFFFFF, image.getRGB(500, 200) & 0xFFFFFF,
                    "rot90: placeholder centre must be marked");
            assertEquals(0xFFFFFF, image.getRGB(200, 200) & 0xFFFFFF,
                    "rot90: the unrotated position must stay blank");
        }
        // 270 degrees: displays at x[192,392], y-from-top[312,512].
        try (PdfDocument doc = PdfDocument.open(threeDPdf("U3D", false, 270));
             PdfPage page = doc.page(0)) {
            assertEquals(3, page.rotation());
            BufferedImage image = page.renderImage(72);
            assertEquals(792, image.getWidth());
            assertEquals(612, image.getHeight());
            assertNotEquals(0xFFFFFF, image.getRGB(292, 412) & 0xFFFFFF,
                    "rot270: placeholder centre must be marked");
            assertEquals(0xFFFFFF, image.getRGB(500, 200) & 0xFFFFFF,
                    "rot270: outside the placeholder must stay blank");
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void rawRenderAtLeavesNoPlaceholder() throws Exception {
        // The documented asymmetry: raw native pixels stay PDFium-faithful
        // (blank), only the BufferedImage render paths draw the placeholder.
        try (PdfDocument doc = PdfDocument.open(threeDPdf("U3D", false, 0));
             PdfPage page = doc.page(0)) {
            RenderResult result = page.renderAt(72);
            int idx = ((result.height() - 500) * result.width() + 200) * 4;
            assertEquals(255, result.rgba()[idx] & 0xFF, "raw red channel stays white");
            assertEquals(255, result.rgba()[idx + 1] & 0xFF, "raw green channel stays white");
            assertEquals(255, result.rgba()[idx + 2] & 0xFF, "raw blue channel stays white");
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void textExtractionIgnoresThreeDModelAndContents() throws Exception {
        for (boolean withAp : List.of(true, false)) {
            try (PdfDocument doc = PdfDocument.open(threeDPdf("U3D", withAp, 0))) {
                String text = PdfTextExtractor.extractPage(doc, 0).plainText();
                assertEquals("VisibleText", text.trim(), "withAp=" + withAp);
                assertFalse(text.contains("ThreeDModelContents"),
                        "annot /Contents must not leak into page text, withAp=" + withAp);
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void flattenDoesNotCrashOnThreeD() throws Exception {
        for (boolean withAp : List.of(true, false)) {
            try (PdfDocument doc = PdfDocument.open(threeDPdf("PRC", withAp, 0))) {
                assertDoesNotThrow(() -> doc.flatten(), "withAp=" + withAp);
                try (PdfPage page = doc.page(0)) {
                    assertTrue(page.annotations().isEmpty(),
                            "flatten must consume the 3D annot, withAp=" + withAp);
                }
            }
        }
    }

    // ---- synth helpers (PDFBox, COS level) ----

    /**
     * Minimal one-page PDF: ordinary page content (text + blue rect) plus one
     * {@code /3D} annotation at [100,400]-[300,600] whose {@code /3DD} stream
     * has the given model subtype ({@code U3D} or {@code PRC}) and one
     * {@code /3DV} view dictionary. With {@code withAp} the annotation also
     * carries an {@code /AP} / {@code N} form filling its rect solid red.
     */
    private static byte[] threeDPdf(String subtype, boolean withAp, int rotation) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            page.setRotation(rotation);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(72, 700);
                cs.showText("VisibleText");
                cs.endText();
                cs.setNonStrokingColor(Color.BLUE);
                cs.addRect(72, 100, 50, 20);
                cs.fill();
            }

            COSStream model = new COSStream();
            model.setItem(COSName.TYPE, COSName.getPDFName("3D"));
            model.setItem(COSName.SUBTYPE, COSName.getPDFName(subtype));
            byte[] magic = subtype.equals("PRC")
                    ? "PRC fake model bytes".getBytes(StandardCharsets.US_ASCII)
                    : new byte[]{'U', '3', 'D', 0, 1, 2, 3, 4};
            try (OutputStream out = model.createOutputStream()) {
                out.write(magic);
            }

            COSDictionary view = new COSDictionary();
            view.setItem(COSName.TYPE, COSName.getPDFName("3DView"));
            view.setString(COSName.getPDFName("XN"), "Default");
            view.setItem(COSName.getPDFName("IN"), COSName.getPDFName("CAD"));
            view.setItem(COSName.getPDFName("ON"), COSBoolean.TRUE);
            COSDictionary projection = new COSDictionary();
            projection.setItem(COSName.TYPE, COSName.getPDFName("3DProjection"));
            projection.setName(COSName.getPDFName("Subtype"), "O");
            view.setItem(COSName.getPDFName("VP"), projection);
            view.setItem(COSName.getPDFName("P"), new COSArray(List.of(
                    new COSFloat(0), new COSFloat(0), new COSFloat(0))));

            COSDictionary annot = new COSDictionary();
            annot.setItem(COSName.TYPE, COSName.ANNOT);
            annot.setItem(COSName.SUBTYPE, COSName.getPDFName("3D"));
            annot.setItem(COSName.RECT, new COSArray(List.of(
                    new COSFloat(ANN_X), new COSFloat(ANN_Y),
                    new COSFloat(ANN_X + ANN_W), new COSFloat(ANN_Y + ANN_H))));
            annot.setString(COSName.CONTENTS, "ThreeDModelContents");
            annot.setItem(COSName.getPDFName("3DD"), model);
            COSArray views = new COSArray();
            views.add(view);
            annot.setItem(COSName.getPDFName("3DV"), views);
            annot.setItem(COSName.F, COSInteger.get(4));
            if (withAp) {
                COSStream apForm = new COSStream();
                apForm.setItem(COSName.TYPE, COSName.XOBJECT);
                apForm.setItem(COSName.SUBTYPE, COSName.FORM);
                apForm.setItem(COSName.BBOX, new COSArray(List.of(
                        COSInteger.get(0), COSInteger.get(0),
                        COSInteger.get(200), COSInteger.get(200))));
                try (OutputStream out = apForm.createOutputStream(COSName.FLATE_DECODE)) {
                    out.write("1 0 0 rg 0 0 200 200 re f".getBytes(StandardCharsets.US_ASCII));
                }
                COSDictionary ap = new COSDictionary();
                ap.setItem(COSName.N, apForm);
                annot.setItem(COSName.AP, ap);
            }
            COSArray annots = new COSArray();
            annots.add(annot);
            page.getCOSObject().setItem(COSName.ANNOTS, annots);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
