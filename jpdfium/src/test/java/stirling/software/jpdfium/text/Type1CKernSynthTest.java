package stirling.software.jpdfium.text;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Bare-CFF (Type1C) kern-pair spacing in extraction.
 *
 * <p>A bare CFF program carries no kern table and no GPOS, so the only
 * kerning channel is the content stream (TJ adjustments). The synth PDF
 * embeds a STIXGeneral subset whose source OTTO GPOS would tighten "AV"
 * by 83/1000em; extraction must place V by width only on the Tj line and
 * by width + TJ on the TJ line.
 */
class Type1CKernSynthTest {

    private record Placed(float aX, float vX) {}

    private static List<Placed> lines(PageText page) {
        return page.lines().stream()
                .map(line -> line.words().stream()
                        .flatMap(w -> w.chars().stream())
                        .filter(c -> c.unicode() == 'A' || c.unicode() == 'V')
                        .toList())
                .map(chars -> {
                    assertEquals(2, chars.size(), "each line holds exactly A then V");
                    return new Placed(chars.get(0).x(), chars.get(1).x());
                })
                .toList();
    }

    @Test
    void type1cBareCffExtractsWidthOnlyAndContentStreamKern() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "char boxes require the real native library");
        byte[] pdf;
        String expected;
        try (InputStream in = Type1CKernSynthTest.class.getResourceAsStream("/synth/type1c-kern/input.pdf")) {
            assertNotNull(in, "synth/type1c-kern/input.pdf missing from test resources");
            pdf = in.readAllBytes();
        }
        try (InputStream in = Type1CKernSynthTest.class.getResourceAsStream("/synth/type1c-kern/output.txt")) {
            assertNotNull(in, "synth/type1c-kern/output.txt missing from test resources");
            expected = new String(in.readAllBytes(), StandardCharsets.UTF_8).stripTrailing();
        }

        PageText page;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            page = PdfTextExtractor.extractPage(doc, 0);
        }
        assertEquals(expected.replace("\r\n", "\n"), page.plainText().replace("\r\n", "\n"));

        List<Placed> placed = lines(page);
        assertEquals(2, placed.size());
        Placed tj = placed.get(0);
        Placed tjKern = placed.get(1);

        // Line 1 (Tj): V follows A by the A advance (722 units at upm 1000,
        // 100pt font = 72.2pt) plus the lsb delta (V 16 - A 15 = 0.1pt).
        // The OTTO GPOS AV kern (-83 units = -8.3pt) must NOT be applied:
        // bare CFF has no GPOS and PDF placement never invents kerning.
        assertEquals(72.3f, tj.vX() - tj.aX(), 1.0f,
                "Tj line: V ink offset from A must be width-only (no GPOS kern)");

        // Line 2 (TJ -120): A is placed identically; V shifts right by
        // exactly the TJ adjustment (120/1000em at 100pt = 12pt).
        assertEquals(tj.aX(), tjKern.aX(), 0.5f, "A placement identical across lines");
        assertEquals(12.0f, tjKern.vX() - tj.vX(), 0.5f,
                "TJ line: V must shift by the content-stream adjustment only");
    }
}
