package stirling.software.jpdfium.doc;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotation;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings;
import stirling.software.jpdfium.panama.EmbedPdfFontBindings;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Kerning in generated FreeText appearances.
 *
 * <p>The synth trio under {@code synth/annotft-kern/} is an AP-less
 * FreeText box sized so the text fits on one line only with kerned
 * advances. With typographic features off (default) the generated AP
 * wraps at the plain advance widths and shows no TJ adjustments; with
 * them on, wrap uses kerned widths and the AP carries TJ kern
 * adjustments. See the trio's README.txt for the measured widths.
 */
class FreeTextKernSynthTest {

    private static final Pattern TD = Pattern.compile("(-?[\\d.]+)\\s+(-?[\\d.]+)\\s+Td");
    private static final Pattern TJ_ARRAY = Pattern.compile("\\[([^\\]]*)\\]\\s*TJ");
    private static final Pattern NUMBER = Pattern.compile("-?[\\d.]+");

    private static void assumeTypographicAvailable() {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        assumeTrue(EmbedPdfFontBindings.EPDFFont_RegisterMemFont64 != null,
                "needs font registration symbol");
        assumeTrue(EmbedPdfAnnotationBindings.EPDFDoc_SetTypographicFeatures != null
                        && EmbedPdfAnnotationBindings.EPDFDoc_GetTypographicFeatures != null,
                "needs EPDFDoc_Set/GetTypographicFeatures in this native build");
    }

    // ---------- integration: synth trio ----------

    @Test
    void typographicOffWrapsAtUnkernedWidths() throws Exception {
        GeneratedAp ap = generateWithTypographic(false);
        Map<String, List<ExpectedLine>> expected = readExpected();
        assertMatches(ap, expected.get("off"), "typographic OFF");
        // No kern: every TJ number is a small space-advance rounding
        // residual (-0.871), never a positive kern adjustment.
        assertTrue(ap.adjustments().stream().allMatch(a -> a < 1.0),
                "OFF appearance must carry no kern adjustments: " + ap.adjustments());
        assertEquals(0.0, ap.tjAdjustmentSum(), 3.0,
                "OFF TJ sum is rounding residuals only: " + ap.content());
    }

    @Test
    void typographicOnKernsWrapAndAppearance() throws Exception {
        GeneratedAp ap = generateWithTypographic(true);
        Map<String, List<ExpectedLine>> expected = readExpected();
        assertMatches(ap, expected.get("on"), "typographic ON");
        ExpectedLine line = expected.get("on").get(0);
        assertEquals(line.tjSum(), ap.tjAdjustmentSum(), 6.0,
                "ON appearance TJ adjustments must sum to the kern pairs: " + ap.content());
        // 9 kerned adjacencies per word x 3 words, all positive.
        long positive = ap.adjustments().stream().filter(a -> a > 1.0).count();
        assertEquals(27, positive,
                "ON appearance must carry 27 kern adjustments: " + ap.adjustments());
        double max = ap.adjustments().stream().mapToDouble(Double::doubleValue).max().orElse(0);
        assertTrue(max > 65.0 && max < 70.0,
                "largest adjustment is the VA kern pair (~67.7): " + ap.adjustments());
    }

    @Test
    void typographicToggleRoundTrips() throws Exception {
        assumeTypographicAvailable();
        byte[] pdf = readResource("/synth/annotft-kern/input.pdf");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertFalse(EmbedPdfAnnotations.getTypographicFeatures(doc.rawHandle()),
                    "typographic features default to off");
            EmbedPdfAnnotations.setTypographicFeatures(doc.rawHandle(), true);
            assertTrue(EmbedPdfAnnotations.getTypographicFeatures(doc.rawHandle()));
            EmbedPdfAnnotations.setTypographicFeatures(doc.rawHandle(), false);
            assertFalse(EmbedPdfAnnotations.getTypographicFeatures(doc.rawHandle()));
        }
    }

    // ---------- generation ----------

    private record GeneratedAp(String content, List<Integer> piecesPerLine,
                               List<Double> adjustments, double tjAdjustmentSum) {}

    private GeneratedAp generateWithTypographic(boolean typographic) throws Exception {
        assumeTypographicAvailable();
        byte[] pdf = readResource("/synth/annotft-kern/input.pdf");
        byte[] fontBytes;
        try (InputStream in = FreeTextKernSynthTest.class.getResourceAsStream("/fonts/DejaVuSerif.ttf")) {
            assertNotNull(in, "bundled DejaVuSerif.ttf missing from test resources");
            fontBytes = in.readAllBytes();
        }

        byte[] out;
        try (PdfDocument doc = PdfDocument.open(pdf);
             PdfPage page = doc.page(0)) {
            int fontId = EmbedPdfFonts.registerMemFont(null, 0, -1, fontBytes);
            try {
                assertTrue(fontId != 0, "font registration must return an id");
                int index = freeTextIndex(page);
                EmbedPdfAnnotations.setTypographicFeatures(doc.rawHandle(), typographic);
                EmbedPdfAnnotations.setFreeTextFont(page.rawHandle(), index, fontId, 12f, 0, 0, 0);
                EmbedPdfAnnotations.generateAppearance(page.rawHandle(), index);
                assertTrue(EmbedPdfAnnotations.hasAppearanceStream(page.rawHandle(), index, 0),
                        "FreeText must have a generated appearance");
                out = doc.saveBytes();
            } finally {
                EmbedPdfFonts.clearRegisteredFonts();
            }
        }
        return parseAppearance(out);
    }

    private static int freeTextIndex(PdfPage page) {
        for (Annotation a : PdfAnnotations.list(page.rawHandle())) {
            if (a.type() == AnnotationType.FREETEXT) return a.index();
        }
        throw new JPDFiumException("synth input has no FreeText annotation");
    }

    private GeneratedAp parseAppearance(byte[] pdf) throws Exception {
        String content;
        try (PDDocument pd = Loader.loadPDF(pdf)) {
            PDAnnotation annot = null;
            for (PDAnnotation candidate : pd.getPage(0).getAnnotations()) {
                if (candidate.getNormalAppearanceStream() != null) {
                    annot = candidate;
                    break;
                }
            }
            assertNotNull(annot, "saved PDF must carry the FreeText annotation with an AP");
            content = new String(annot.getNormalAppearanceStream().getContentStream().toByteArray(),
                    StandardCharsets.ISO_8859_1);
        }

        // One Td per word piece. dy < -1 starts a new line; dy ~ 0 keeps it.
        List<Integer> piecesPerLine = new ArrayList<>();
        Matcher td = TD.matcher(content);
        boolean first = true;
        while (td.find()) {
            double dy = Double.parseDouble(td.group(2));
            if (first || dy < -1.0) {
                piecesPerLine.add(1);
                first = false;
            } else {
                piecesPerLine.set(piecesPerLine.size() - 1, piecesPerLine.get(piecesPerLine.size() - 1) + 1);
            }
        }

        List<Double> adjustments = new ArrayList<>();
        double tjSum = 0.0;
        Matcher tj = TJ_ARRAY.matcher(content);
        while (tj.find()) {
            String array = tj.group(1)
                    .replaceAll("<[^>]*>", " ")
                    .replaceAll("\\((?:\\\\.|[^\\\\()])*\\)", " ");
            Matcher num = NUMBER.matcher(array);
            while (num.find()) {
                double value = Double.parseDouble(num.group());
                adjustments.add(value);
                tjSum += value;
            }
        }
        return new GeneratedAp(content, piecesPerLine, adjustments, tjSum);
    }

    // ---------- expected output.txt ----------

    private record ExpectedLine(int pieces, double tjSum) {}

    private Map<String, List<ExpectedLine>> readExpected() throws Exception {
        String text = new String(readResource("/synth/annotft-kern/output.txt"), StandardCharsets.UTF_8);
        Map<String, List<ExpectedLine>> byMode = new TreeMap<>();
        for (String raw : text.split("\\R")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split(",");
            assertEquals(4, parts.length, "output.txt row shape: " + line);
            String mode = parts[0].trim().toLowerCase(Locale.ROOT);
            int lineNo = Integer.parseInt(parts[1].trim());
            int pieces = Integer.parseInt(parts[2].trim());
            double tjSum = Double.parseDouble(parts[3].trim());
            List<ExpectedLine> lines = byMode.computeIfAbsent(mode, k -> new ArrayList<>());
            while (lines.size() < lineNo) lines.add(null);
            lines.set(lineNo - 1, new ExpectedLine(pieces, tjSum));
        }
        return byMode;
    }

    private void assertMatches(GeneratedAp ap, List<ExpectedLine> expected, String modeLabel) {
        assertNotNull(expected, "output.txt must describe mode for " + modeLabel);
        assertEquals(expected.size(), ap.piecesPerLine().size(),
                modeLabel + " line count; AP content:\n" + ap.content());
        for (int i = 0; i < expected.size(); i++) {
            assertEquals(expected.get(i).pieces(), ap.piecesPerLine().get(i),
                    modeLabel + " line " + (i + 1) + " word pieces; AP content:\n" + ap.content());
        }
    }

    private static byte[] readResource(String path) throws Exception {
        try (InputStream in = FreeTextKernSynthTest.class.getResourceAsStream(path)) {
            assertNotNull(in, path + " missing from test resources");
            return in.readAllBytes();
        }
    }
}
