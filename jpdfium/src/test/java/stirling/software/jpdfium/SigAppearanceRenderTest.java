package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Calendar;
import java.util.GregorianCalendar;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationWidget;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceDictionary;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAppearanceStream;
import org.apache.pdfbox.pdmodel.interactive.digitalsignature.PDSignature;
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm;
import org.apache.pdfbox.pdmodel.interactive.form.PDSignatureField;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.PdfFormRenderer;
import stirling.software.jpdfium.model.RenderResult;

/**
 * Signature-widget appearance rendering through the form-aware renderer.
 *
 * <p>JP has no signing API (PDFium cannot create signatures), so the fixtures
 * are PDFBox-constructed "signed-ish" PDFs: a /Sig field whose /V dictionary
 * carries the signer name and /M date, with or without a widget /AP stating
 * that name/date. Verified against the MuPDF oracle (`mutool draw`):
 * signed-with-AP renders the AP, signed-without-AP renders nothing extra.
 *
 * <p>The regression pinned here is the form renderer's background: it used to
 * return a transparent (zeroed) bitmap, so a signed page rendered to an image
 * showed a transparent-black page around the signature box instead of the
 * opaque white background {@code PdfPage.renderAt} and MuPDF produce.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class SigAppearanceRenderTest {

    @TempDir Path tempDir;

    // Widget rect in PDF points; page is LETTER (612x792), rendered at 72 DPI,
    // so pixels map 1:1 and the widget occupies y in [792-122, 792-72).
    private static final int PAGE_W = 612;
    private static final int PAGE_H = 792;
    private static final int WX0 = 72;
    private static final int WX1 = 272;
    private static final int WY0 = PAGE_H - 122;
    private static final int WY1 = PAGE_H - 72;

    private byte[] signaturePdf(boolean withAppearance) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            PDAcroForm acro = new PDAcroForm(doc);
            doc.getDocumentCatalog().setAcroForm(acro);
            PDSignatureField field = new PDSignatureField(acro);
            field.setPartialName("Signature1");
            acro.getFields().add(field);
            PDAnnotationWidget widget = field.getWidgets().get(0);
            widget.setRectangle(new PDRectangle(72, 72, 200, 50));
            widget.setPage(page);
            page.getAnnotations().add(widget);

            Calendar signDate = new GregorianCalendar(2024, Calendar.JANUARY, 2, 3, 4, 5);
            PDSignature sig = new PDSignature();
            sig.setFilter(PDSignature.FILTER_ADOBE_PPKLITE);
            sig.setSubFilter(PDSignature.SUBFILTER_ADBE_PKCS7_DETACHED);
            sig.setType(COSName.SIG);
            sig.setName("Alice Signer");
            sig.setReason("Approved");
            sig.setSignDate(signDate);
            sig.setByteRange(new int[] {0, 100, 200, 100});
            sig.setContents(new byte[32]);
            field.setValue(sig);

            if (withAppearance) {
                PDResources resources = new PDResources();
                resources.put(COSName.getPDFName("Helv"),
                        new PDType1Font(Standard14Fonts.FontName.HELVETICA));
                PDAppearanceStream ap = new PDAppearanceStream(doc);
                ap.setBBox(new PDRectangle(0, 0, 200, 50));
                ap.setResources(resources);
                String content = "0 0 1 rg 0 0 200 50 re f\n"
                        + "0 g\nBT /Helv 12 Tf 4 32 Td (Alice Signer) Tj ET\n"
                        + "BT /Helv 10 Tf 4 14 Td (2024-01-02) Tj ET\n";
                try (var out = ap.getContentStream().createOutputStream()) {
                    out.write(content.getBytes(StandardCharsets.US_ASCII));
                }
                PDAppearanceDictionary appearance = new PDAppearanceDictionary();
                appearance.setNormalAppearance(ap);
                widget.setAppearance(appearance);
            }

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static int channel(RenderResult r, int x, int y, int c) {
        return r.rgba()[(y * r.width() + x) * 4 + c] & 0xFF;
    }

    private static void assertOpaqueWhite(RenderResult r, int x, int y, String where) {
        assertEquals(255, channel(r, x, y, 3), where + " alpha must be opaque");
        assertEquals(255, channel(r, x, y, 0), where + " red must be white");
        assertEquals(255, channel(r, x, y, 1), where + " green must be white");
        assertEquals(255, channel(r, x, y, 2), where + " blue must be white");
    }

    private static int bluePixelsInWidget(RenderResult r) {
        int blue = 0;
        for (int y = WY0; y < WY1; y++) {
            for (int x = WX0; x < WX1; x++) {
                if (channel(r, x, y, 3) == 255
                        && channel(r, x, y, 2) > 150
                        && channel(r, x, y, 0) < 100
                        && channel(r, x, y, 1) < 100) {
                    blue++;
                }
            }
        }
        return blue;
    }

    private static int opaqueWhitePixelsInWidget(RenderResult r) {
        int white = 0;
        for (int y = WY0; y < WY1; y++) {
            for (int x = WX0; x < WX1; x++) {
                if (channel(r, x, y, 3) == 255
                        && channel(r, x, y, 0) == 255
                        && channel(r, x, y, 1) == 255
                        && channel(r, x, y, 2) == 255) {
                    white++;
                }
            }
        }
        return white;
    }

    @Test
    void signedAppearanceRendersOverOpaqueWhite() throws Exception {
        Path pdf = tempDir.resolve("signed-ap.pdf");
        Files.write(pdf, signaturePdf(true));
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            RenderResult r = PdfFormRenderer.renderPage(doc, 0, 72);
            assertEquals(PAGE_W, r.width());
            assertEquals(PAGE_H, r.height());
            // Page background far from any content: opaque white, like
            // PdfPage.renderAt and the MuPDF oracle. Regression: this used
            // to be (0,0,0,0) transparent.
            assertOpaqueWhite(r, 5, 5, "page background");
            // The signed widget's AP (blue field with signer/date text) paints.
            assertTrue(bluePixelsInWidget(r) > 5000,
                    "signed /AP must render, blue=" + bluePixelsInWidget(r));
        }
    }

    @Test
    void unsignedAppearanceSignatureFieldStaysInvisibleOverWhite() throws Exception {
        // Signed signature dictionary but no widget /AP (the state before a
        // signer writes an appearance, and after an external signer that
        // leaves the widget appearance to the viewer): MuPDF draws nothing
        // extra, and the JP form render must not paint a filled box either.
        Path pdf = tempDir.resolve("signed-nap.pdf");
        Files.write(pdf, signaturePdf(false));
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            RenderResult r = PdfFormRenderer.renderPage(doc, 0, 72);
            assertOpaqueWhite(r, 5, 5, "page background");
            int widgetArea = (WX1 - WX0) * (WY1 - WY0);
            assertEquals(widgetArea, opaqueWhitePixelsInWidget(r),
                    "AP-less signature widget must stay opaque white, not painted");
        }
    }

    @Test
    void flattenBakesSignedAppearanceIntoPageContent() throws Exception {
        // Sign-then-render flow that does not need a form environment:
        // flattening bakes the signed /AP (signer name + /M date text) into
        // the page content, where plain rendering and text extraction see it.
        Path pdf = tempDir.resolve("signed-ap.pdf");
        Files.write(pdf, signaturePdf(true));
        byte[] flattened;
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
            page.flatten();
            flattened = doc.saveBytes();
        }
        try (PdfDocument doc = PdfDocument.open(flattened); PdfPage page = doc.page(0)) {
            String text = page.extractText();
            assertTrue(text.contains("Alice Signer"), "signer name baked: " + text);
            assertTrue(text.contains("2024-01-02"), "/M date text baked: " + text);
            RenderResult r = page.renderAt(72);
            assertTrue(bluePixelsInWidget(r) > 5000,
                    "flattened AP must render in plain page render, blue="
                            + bluePixelsInWidget(r));
        }
    }
}
