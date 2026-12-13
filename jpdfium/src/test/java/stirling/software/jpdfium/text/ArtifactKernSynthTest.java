package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Stitching text runs split by artifact boundaries (headers, footers,
 * page numbers, stamp Form XObjects) in the char stream.
 * Integration case uses the synth trio under synth/artifact-kern/; unit cases
 * construct TextChar geometry mirroring the PDFium probe dumps (ink boxes,
 * real space glyphs, synthetic CR/LF chunk terminators with empty boxes).
 */
class ArtifactKernSynthTest {

    // ---------- integration: synth trio ----------

    @Test
    void synthArtifactKernPdfExtractsExpectedPlainText() throws Exception {
        byte[] pdf;
        String expected;
        try (InputStream in = ArtifactKernSynthTest.class.getResourceAsStream("/synth/artifact-kern/input.pdf")) {
            assertNotNull(in, "synth/artifact-kern/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = ArtifactKernSynthTest.class.getResourceAsStream("/synth/artifact-kern/output.txt")) {
            assertNotNull(in, "synth/artifact-kern/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }
        String actual;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            actual = PdfTextExtractor.extractPage(doc, 0).plainText();
        }
        assertEquals(expected.replace("\r\n", "\n"), actual.replace("\r\n", "\n"));
    }

    // ---------- unit: geometric stitching of sequential groups ----------

    @Test
    void artifactBetweenWordFragmentsStitchesWord() {
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "Hel", 72f, 660f);
        synthBreak(chars, end + 1.6f, 660f);
        glyphs(chars, "FooterXYZ", 72f, 40f);
        glyphs(chars, "lo", end + 1.6f, 660f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("Hello", "FooterXYZ"), lineTexts(lines));
        assertEquals(List.of("Hello"), wordTexts(lines.get(0)));
    }

    @Test
    void artifactBetweenLineFragmentsStitchesLineWithRealSpace() {
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "Hello", 72f, 700f);
        float afterSpace = realSpace(chars, end + 1.6f, 700f);
        synthBreak(chars, afterSpace, 700f);
        float headerEnd = glyphs(chars, "RunningHeader", 72f, 750f);
        synthBreak(chars, headerEnd + 1.6f, 750f);
        glyphs(chars, "World", afterSpace + 1.6f, 700f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("Hello World", "RunningHeader"), lineTexts(lines));
        assertEquals(List.of("Hello", "World"), wordTexts(lines.get(0)));
    }

    @Test
    void artifactJunctionWordGapWithoutSpaceGlyphStaysWordBreak() {
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "Hello", 72f, 440f);
        synthBreak(chars, end + 1.6f, 440f);
        float markEnd = glyphs(chars, "GapMark", 72f, 460f);
        synthBreak(chars, markEnd + 1.6f, 460f);
        // One space-width advance gap, but no space glyph: ink gap ~0.41em.
        glyphs(chars, "World", end + 1.6f + 3.34f, 440f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("Hello World", "GapMark"), lineTexts(lines));
        assertEquals(List.of("Hello", "World"), wordTexts(lines.get(0)));
    }

    @Test
    void nonAdjacentSameBaselineFragmentsStaySeparateLines() {
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "Hello", 72f, 700f);
        synthBreak(chars, end + 1.6f, 700f);
        float hdrEnd = glyphs(chars, "HDR", 72f, 750f);
        synthBreak(chars, hdrEnd + 1.6f, 750f);
        glyphs(chars, "World", 300f, 700f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("Hello", "HDR", "World"), lineTexts(lines));
    }

    @Test
    void artifactsAfterBodyKeepStreamOrder() {
        // No split run: different-baseline artifacts after the body are not
        // re-sorted into geometric reading order (documented residual).
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "BodyLineOne", 72f, 700f);
        synthBreak(chars, end + 1.6f, 700f);
        end = glyphs(chars, "BodyLineTwo", 72f, 660f);
        synthBreak(chars, end + 1.6f, 660f);
        end = glyphs(chars, "TopHeader", 72f, 750f);
        synthBreak(chars, end + 1.6f, 750f);
        glyphs(chars, "BottomFooter", 72f, 40f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("BodyLineOne", "BodyLineTwo", "TopHeader", "BottomFooter"), lineTexts(lines));
    }

    @Test
    void leadingSpaceContinuationStitches() {
        // Mirrors the probe: the continuation fragment starts with a real
        // space (height ~0), which also splits "W" from "orld" in the
        // sequential grouping; stitching must repair both splits.
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "Hello", 72f, 420f);
        synthBreak(chars, end + 1.6f, 420f);
        float hdrEnd = glyphs(chars, "HDR", 72f, 750f);
        synthBreak(chars, hdrEnd + 1.6f, 750f);
        float afterSpace = realSpace(chars, end + 1.6f, 420f);
        float wEnd = glyphs(chars, "W", afterSpace, 420f);
        glyphs(chars, "orld", wEnd + 1.6f, 419.84f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("Hello World", "HDR"), lineTexts(lines));
        assertEquals(List.of("Hello", "World"), wordTexts(lines.get(0)));
    }

    @Test
    void wordSplitIntoThreeFragmentsByTwoArtifactsStitches() {
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "Hel", 72f, 300f);
        synthBreak(chars, end + 1.6f, 300f);
        float topEnd = glyphs(chars, "TopHDR", 72f, 750f);
        synthBreak(chars, topEnd + 1.6f, 750f);
        float lEnd = glyphs(chars, "l", end + 1.6f, 300f);
        synthBreak(chars, lEnd + 1.6f, 300f);
        float botEnd = glyphs(chars, "BotFTR", 72f, 40f);
        synthBreak(chars, botEnd + 1.6f, 40f);
        glyphs(chars, "o", lEnd + 1.6f, 300f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("Hello", "TopHDR", "BotFTR"), lineTexts(lines));
        assertEquals(List.of("Hello"), wordTexts(lines.get(0)));
    }

    @Test
    void tightTjContinuationAcrossArtifactStitchesWord() {
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "A", 72f, 480f);
        synthBreak(chars, end + 1.6f, 480f);
        float markEnd = glyphs(chars, "KernMark", 72f, 500f);
        synthBreak(chars, markEnd + 1.6f, 500f);
        // TJ-tight continuation: next glyph starts 0.4pt past the prev ink box.
        glyphs(chars, "Va", end + 0.4f, 480f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("AVa", "KernMark"), lineTexts(lines));
        assertEquals(List.of("AVa"), wordTexts(lines.get(0)));
    }

    @Test
    void normalLinesWithSyntheticBreaksUnchanged() {
        List<TextChar> chars = new ArrayList<>();
        float end = glyphs(chars, "Hello", 72f, 700f);
        float afterSpace = realSpace(chars, end + 1.6f, 700f);
        end = glyphs(chars, "World", afterSpace + 1.6f, 700f);
        synthBreak(chars, end + 1.6f, 700f);
        end = glyphs(chars, "Second", 72f, 660f);
        float afterSecond = realSpace(chars, end + 1.6f, 660f);
        glyphs(chars, "Line", afterSecond + 1.6f, 660f);

        var lines = PdfTextExtractor.buildLines(chars);
        assertEquals(List.of("Hello World", "Second Line"), lineTexts(lines));
    }

    // ---------- helpers ----------

    /** Glyphs of fixed ink width (6pt, 1.6pt gaps) at 12pt; returns x past the last glyph. */
    private static float glyphs(List<TextChar> out, String s, float x, float y) {
        float cx = x;
        for (char c : s.toCharArray()) {
            out.add(new TextChar(0, c, cx, y, 6f, 9f, "Helvetica", 12f));
            cx += 7.6f;
        }
        return cx - 1.6f;
    }

    /** Real space glyph as PDFium reports it (advance width, near-zero height); returns x past it. */
    private static float realSpace(List<TextChar> out, float x, float y) {
        out.add(new TextChar(0, ' ', x, y, 3.34f, 0.01f, "Helvetica", 12f));
        return x + 3.34f;
    }

    /** PDFium synthetic CR/LF chunk terminators (empty box, size 1). */
    private static void synthBreak(List<TextChar> out, float x, float y) {
        out.add(new TextChar(0, '\r', x, y, 0f, 0f, "Helvetica", 1f));
        out.add(new TextChar(0, '\n', x, y, 0f, 0f, "Helvetica", 1f));
    }

    private static List<String> lineTexts(List<TextLine> lines) {
        return lines.stream().map(TextLine::text).toList();
    }

    private static List<String> wordTexts(TextLine line) {
        return line.words().stream().map(TextWord::text).toList();
    }
}
