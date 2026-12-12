package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.model.RenderResult;

/**
 * Text rendering modes (Tr 0-7): paint, clip and extraction matrix.
 *
 * <p>Oracle: PDF 32000-1 Table 105 (0 fill, 1 stroke, 2 fill+stroke,
 * 3 neither, 4 fill+clip, 5 stroke+clip, 6 fill+stroke+clip, 7 clip) and
 * pdf.js {@code CanvasGraphics.paintChar/showText} ({@code fillStrokeMode =
 * Tr & 3}, clip set decided when glyphs are shown). Invisible (3) and
 * clip-only (7) text must still extract.
 *
 * <p>Fixtures are generated in-test as raw content streams (the same
 * builders the pd05 probe used); three documents: the paint matrix, the
 * clip-effect pages, and a Type3 page set.
 *
 * <p>Integration-gated: requires the real PDFium native.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class TextRenderModeTest {

    private static final int PAGE_W = 612;
    private static final int PAGE_H = 792;

    // ---------- fixture generation (raw PDF writer) ----------

    /** One content stream per page; optional Type3 font /F2 drawing a filled rectangle for 'A'. */
    private static byte[] pdf(java.util.List<String> pageContents, boolean type3) {
        java.util.List<String> bodies = new java.util.ArrayList<>();
        int nPages = pageContents.size();
        java.util.List<Integer> pageIds = new java.util.ArrayList<>();
        java.util.List<Integer> contentIds = new java.util.ArrayList<>();
        int next = 4;
        for (int i = 0; i < nPages; i++) {
            pageIds.add(next++);
            contentIds.add(next++);
        }
        int type3FontId = -1;
        int charProcId = -1;
        int encodingId = -1;
        if (type3) {
            type3FontId = next++;
            charProcId = next++;
            encodingId = next++;
        }
        int total = next - 1;
        StringBuilder kids = new StringBuilder();
        for (int id : pageIds) {
            kids.append(id).append(" 0 R ");
        }
        bodies.add("<< /Type /Catalog /Pages 2 0 R >>");
        bodies.add("<< /Type /Pages /Kids [" + kids + "] /Count " + nPages + " >>");
        bodies.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        for (int i = 0; i < nPages; i++) {
            String res = type3
                ? "<< /Font << /F1 3 0 R /F2 " + type3FontId + " 0 R >> >>"
                : "<< /Font << /F1 3 0 R >> >>";
            bodies.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources " + res
                + " /Contents " + contentIds.get(i) + " 0 R >>");
            String c = pageContents.get(i);
            bodies.add("<< /Length " + c.getBytes(StandardCharsets.US_ASCII).length
                + " >>\nstream\n" + c + "\nendstream");
        }
        if (type3) {
            bodies.add("<< /Type /Font /Subtype /Type3 /Name /F2 /FontBBox [0 0 600 700] "
                + "/FontMatrix [0.001 0 0 0.001 0 0] /CharProcs << /A " + charProcId + " 0 R >> "
                + "/Encoding " + encodingId + " 0 R /FirstChar 65 /LastChar 65 /Widths [600] "
                + "/Resources << >> >>");
            String cp = "600 0 0 0 600 700 d1 0 0 600 700 re f";
            bodies.add("<< /Length " + cp.length() + " >>\nstream\n" + cp + "\nendstream");
            bodies.add("<< /Type /Encoding /Differences [65 /A] >>");
        }
        StringBuilder out = new StringBuilder("%PDF-1.4\n");
        java.util.List<Integer> offsets = new java.util.ArrayList<>();
        offsets.add(0);
        for (int i = 0; i < bodies.size(); i++) {
            offsets.add(out.toString().getBytes(StandardCharsets.US_ASCII).length);
            out.append(i + 1).append(" 0 obj\n").append(bodies.get(i)).append("\nendobj\n");
        }
        int xref = out.toString().getBytes(StandardCharsets.US_ASCII).length;
        out.append("xref\n0 ").append(total + 1).append("\n0000000000 65535 f \n");
        for (int i = 1; i <= total; i++) {
            out.append(String.format("%010d 00000 n \n", offsets.get(i)));
        }
        out.append("trailer\n<< /Size ").append(total + 1)
            .append(" /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        return out.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private static Path writeTemp(byte[] data, String prefix) throws Exception {
        Path p = Files.createTempFile(prefix, ".pdf");
        Files.write(p, data);
        p.toFile().deleteOnExit();
        return p;
    }

    // ---------- pixel counting (72dpi render: 1pt == 1px) ----------

    private record Ink(int any, int red, int black) {}

    /** Counts painted pixels in the PDF-space rectangle x[x0,x1) y[yBottom,yTop). */
    private static Ink inkIn(RenderResult r, int yTop, int yBottom, int x0, int x1) {
        int any = 0, red = 0, black = 0;
        for (int y = yBottom; y < yTop; y++) {
            int row = r.height() - 1 - y;
            if (row < 0 || row >= r.height()) continue;
            for (int x = x0; x < x1; x++) {
                int o = (row * r.width() + x) * 4;
                int rr = r.rgba()[o] & 0xFF;
                int gg = r.rgba()[o + 1] & 0xFF;
                int bb = r.rgba()[o + 2] & 0xFF;
                if (rr > 150 && gg < 120 && bb < 120) red++;
                else if (rr < 120 && gg < 120 && bb < 120) black++;
                if (!(rr > 245 && gg > 245 && bb > 245)) any++;
            }
        }
        return new Ink(any, red, black);
    }

    // ---------- fixtures ----------

    /** Page 0: Tr0..Tr7 rows (q/Q-isolated), fill black, stroke red 3pt, 40pt HHH. */
    private static byte[] paintMatrixPdf() {
        StringBuilder c = new StringBuilder();
        for (int tr = 0; tr <= 7; tr++) {
            int y = 720 - 60 * tr;
            c.append("q BT /F1 40 Tf 1 0 0 RG 0 0 0 rg 3 w ").append(tr)
                .append(" Tr 72 ").append(y).append(" Td (HHH) Tj ET Q\n");
        }
        return pdf(java.util.List.of(c.toString()), false);
    }

    private static byte[] clipPdf() {
        return pdf(java.util.List.of(
            // 0: Tr7 glyphs clip, glyphs themselves unpainted, rect confined to glyphs
            "BT /F1 48 Tf 7 Tr 72 600 Td (HHH) Tj ET\n1 0 0 rg 0 0 612 792 re f\n",
            // 1: Tr4 fills (black, then overpainted by confined rect)
            "BT /F1 48 Tf 4 Tr 72 600 Td (HHH) Tj ET\n1 0 0 rg 0 0 612 792 re f\n",
            // 2: DISCRIMINATING (pd05): Tr reset to 0 before ET must not lose the clip
            "BT /F1 48 Tf 7 Tr 72 600 Td (HHH) Tj 0 Tr ET\n1 0 0 rg 0 0 612 792 re f\n",
            // 3: control - Tr3 establishes no clip, rect paints everywhere
            "BT /F1 48 Tf 3 Tr 72 600 Td (HHH) Tj ET\n1 0 0 rg 0 0 612 792 re f\n",
            // 4: control - Tr2 establishes no clip
            "BT /F1 48 Tf 2 Tr 72 600 Td (HHH) Tj ET\n1 0 0 rg 0 0 612 792 re f\n"),
            false);
    }

    private static byte[] type3Pdf() {
        return pdf(java.util.List.of(
            "BT /F2 20 Tf 0 Tr 100 600 Td (A) Tj ET\n",
            "BT /F2 20 Tf 3 Tr 100 600 Td (A) Tj ET\n"),
            true);
    }

    // ---------- tests ----------

    @Test
    void paintMatrixMatchesSpec() throws Exception {
        try (PdfDocument doc = PdfDocument.open(writeTemp(paintMatrixPdf(), "tr-matrix"))) {
            try (PdfPage page = doc.page(0)) {
                RenderResult r = page.renderAt(72);
                // fill black 830px / stroke red 1311px at 40pt HHH (probe-measured);
                // assert the mode shape, not exact counts.
                for (int tr = 0; tr <= 7; tr++) {
                    int y = 720 - 60 * tr;
                    Ink ink = inkIn(r, y + 45, y - 15, 60, 300);
                    boolean fill = tr % 4 == 0 || tr % 4 == 2;                 // 0,2,4,6 (not 3,7)
                    boolean stroke = tr % 4 == 1 || tr % 4 == 2;               // 1,2,5,6 (not 3,7)
                    if (tr == 3 || tr == 7) {
                        assertEquals(0, ink.any(), "Tr" + tr + " must paint nothing");
                    } else {
                        assertTrue(ink.any() > 300, "Tr" + tr + " must paint, got " + ink);
                    }
                    if (stroke) {
                        assertTrue(ink.red() > 300, "Tr" + tr + " stroke colour missing: " + ink);
                    }
                    if (fill && !stroke) {
                        assertTrue(ink.black() > 300 && ink.red() == 0,
                            "Tr" + tr + " fill-only shape wrong: " + ink);
                    }
                    if (stroke && !fill) {
                        assertTrue(ink.red() > 300 && ink.black() == 0,
                            "Tr" + tr + " stroke-only shape wrong: " + ink);
                    }
                }
                // Invisible and clip-only text still extracts (pdf.js text layer agrees).
                String text = page.extractText();
                assertEquals(8, text.split("HHH", -1).length - 1,
                    "all Tr0-7 rows must extract: " + text.replace('\n', '|'));
            }
        }
    }

    @Test
    void clipModesConfineLaterPainting() throws Exception {
        String[] names = {"Tr7", "Tr4", "Tr7-reset-before-ET (pd05)", "Tr3 control", "Tr2 control"};
        boolean[] expectClip = {true, true, true, false, false};
        try (PdfDocument doc = PdfDocument.open(writeTemp(clipPdf(), "tr-clip"))) {
            for (int i = 0; i < names.length; i++) {
                try (PdfPage page = doc.page(i)) {
                    RenderResult r = page.renderAt(72);
                    Ink glyph = inkIn(r, 645, 585, 60, 300);
                    Ink far = inkIn(r, 300, 200, 400, 600);
                    if (expectClip[i]) {
                        assertTrue(glyph.red() > 500,
                            names[i] + ": confined rect must paint inside glyphs: " + glyph);
                        assertEquals(0, far.any(),
                            names[i] + ": rect escaped the glyph clip (far ink " + far.any() + ")");
                    } else {
                        assertTrue(far.red() > 5000,
                            names[i] + ": control rect must paint page-wide: " + far);
                    }
                }
            }
        }
    }

    @Test
    void type3InvisibleStaysInvisibleAndExtracts() throws Exception {
        try (PdfDocument doc = PdfDocument.open(writeTemp(type3Pdf(), "tr-type3"))) {
            try (PdfPage page = doc.page(0)) {
                assertTrue(inkIn(page.renderAt(72), 620, 580, 90, 130).any() > 50,
                    "Type3 Tr0 glyph must paint");
            }
            try (PdfPage page = doc.page(1)) {
                assertEquals(0, inkIn(page.renderAt(72), 620, 580, 90, 130).any(),
                    "Type3 Tr3 glyph must not paint");
                assertTrue(page.extractText().contains("A"),
                    "Type3 Tr3 glyph must still extract");
            }
        }
    }
}
