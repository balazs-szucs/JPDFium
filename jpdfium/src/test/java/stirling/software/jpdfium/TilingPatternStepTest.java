package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import stirling.software.jpdfium.model.RenderResult;

/* pc16 probe: a tiling pattern whose effective step is tiny makes CPDF_RenderTiling::Draw iterate (clipWidth / XStep) x (clipHeight / YStep) cells with no budget - a 48 KB page fill at XStep=YStep=0.02 took ~16 s locally (612x792 pt at 72 dpi) and grows quadratically as the step shrinks, while the output bitmap stays one page. The render pixel ceilings (fix/dos-render-ceilings) bound allocation, not this loop. <p>Expected post-fix behaviour (upstream EmbedPDF PDFium cell budget in CPDF_RenderTiling::Draw, pattern left out past the budget, same as the existing zero/non-finite step refusal): the tiny-step fill is skipped and the page renders in well under a second; a normal step still paints. Pre-fix these assertions fail on duration (no hang: step 0.02 completes). */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class TilingPatternStepTest {

    @Test
    void tinyStepTilingFillIsBounded() throws Exception {
        byte[] pdf = tilingPdf("0.02", "0.02", "[0 0 1 1]", "1 0 0 rg 0 0 1 1 re f");
        long t0 = System.nanoTime();
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
            RenderResult r = page.renderAt(72);
            assertTrue(r.width() > 0 && r.rgba().length == r.width() * r.height() * 4);
        }
        double secs = (System.nanoTime() - t0) / 1e9;
        assertTrue(secs < 8.0, "tiny-step tiling render took " + secs + "s (expected bounded)");
    }

    @Test
    void normalStepTilingStillPaints() throws Exception {
        byte[] pdf = tilingPdf("20", "20", "[0 0 20 20]", "1 0 0 rg 0 0 20 20 re f");
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
            RenderResult r = page.renderAt(72);
            boolean red = false;
            byte[] px = r.rgba();
            for (int i = 0; i + 2 < px.length && !red; i += 401) {
                red = (px[i] & 0xff) > 200 && (px[i + 2] & 0xff) < 80;
            }
            assertTrue(red, "normal-step tiling pattern must still paint");
        }
    }

    /** Minimal one-page PDF filling the page with a PaintType=1 tiling pattern. */
    private static byte[] tilingPdf(String xStep, String yStep, String bbox, String patternContent) {
        byte[] patContent = patternContent.getBytes(StandardCharsets.US_ASCII);
        String pattern = "<< /Type /Pattern /PatternType 1 /PaintType 1 /TilingType 1 /BBox " + bbox
                + " /XStep " + xStep + " /YStep " + yStep + " /Resources << >> /Matrix [1 0 0 1 0 0]"
                + " /Length " + patContent.length + " >>\nstream\n"
                + patternContent + "\nendstream";
        String content = "/Pattern cs /P1 scn 0 0 612 792 re f";
        String[] bodies = {
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792]"
                    + " /Resources << /ProcSet [/PDF] /Pattern << /P1 5 0 R >> >> /Contents 4 0 R >>",
            "<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream",
            pattern,
        };
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("%PDF-1.4\n".getBytes(StandardCharsets.US_ASCII));
        int[] offsets = new int[bodies.length + 1];
        for (int i = 0; i < bodies.length; i++) {
            offsets[i + 1] = out.size();
            out.writeBytes(((i + 1) + " 0 obj\n" + bodies[i] + "\nendobj\n")
                    .getBytes(StandardCharsets.US_ASCII));
        }
        int xref = out.size();
        StringBuilder tail = new StringBuilder("xref\n0 " + (bodies.length + 1) + "\n0000000000 65535 f \n");
        for (int i = 1; i <= bodies.length; i++) {
            tail.append(String.format("%010d 00000 n \n", offsets[i]));
        }
        tail.append("trailer\n<< /Size ").append(bodies.length + 1)
                .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.writeBytes(tail.toString().getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }
}
