package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import stirling.software.jpdfium.model.ImageFormat;
import stirling.software.jpdfium.model.ImageToPdfOptions;
import stirling.software.jpdfium.model.RenderResult;

/**
 * SVG conversion via the Rust resvg rasterizer: natural size, aspect-preserving
 * scaling, ImageIO encoding and PDF embedding.
 *
 * <p>Integration-gated: requires the real natives (the Rust renderer is not in
 * the stub).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class SvgConverterTest {

    private static final String SVG =
            "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"40\" height=\"20\">"
                    + "<rect width=\"40\" height=\"20\" fill=\"#ff0000\"/></svg>";

    @Test
    void rasterizesAtNaturalSize() {
        RenderResult result = SvgConverter.toRgba(SVG.getBytes(StandardCharsets.UTF_8));
        assertEquals(40, result.width());
        assertEquals(20, result.height());
        byte[] pixels = result.rgba();
        assertEquals((byte) 0xFF, pixels[0], "red channel");
        assertEquals((byte) 0x00, pixels[1], "green channel");
        assertEquals((byte) 0x00, pixels[2], "blue channel");
        assertEquals((byte) 0xFF, pixels[3], "alpha channel");
    }

    @Test
    void scalesPreservingAspectRatio() {
        RenderResult result = SvgConverter.toRgba(SVG.getBytes(StandardCharsets.UTF_8), 80, 80);
        assertEquals(80, result.width());
        assertEquals(40, result.height(), "aspect ratio must be preserved");
    }

    @Test
    void encodesWithImageIoAndEmbedsAsPdf() throws Exception {
        byte[] png = SvgConverter.toImage(SVG.getBytes(StandardCharsets.UTF_8), 40, 20, ImageFormat.PNG);
        assertTrue(png.length > 8, "PNG encode produced no bytes");
        assertEquals((byte) 0x89, png[0]);
        assertEquals('P', png[1]);

        try (PdfDocument doc = SvgConverter.toPdf(
                SVG.getBytes(StandardCharsets.UTF_8), 0, 0, ImageToPdfOptions.builder().build())) {
            assertEquals(1, doc.pageCount());
        }
    }

    private static byte[] renderText(String family, String text) {
        String svg =
                "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"400\" height=\"100\">"
                        + "<text x=\"10\" y=\"64\" font-size=\"48\" font-family=\""
                        + family
                        + "\">"
                        + text
                        + "</text></svg>";
        return SvgConverter.toRgba(svg.getBytes(StandardCharsets.UTF_8)).rgba();
    }

    /** True when some known emoji family renders U+1F600 differently from an unassigned codepoint. */
    private static boolean hasEmojiFont() {
        String emoji = "\uD83D\uDE00";
        for (String family : new String[] {"Apple Color Emoji", "Noto Color Emoji", "Segoe UI Emoji"}) {
            if (!Arrays.equals(renderText(family, emoji), renderText(family, "\uE000"))) {
                return true;
            }
        }
        return false;
    }

    /**
     * Mixed-coverage text: an emoji between Latin letters in a Latin-only
     * primary font must fall back per character to a real emoji glyph, not
     * collapse the whole run to placeholder boxes (the macOS last-resort
     * face). Calibrated on an explicit emoji family so font-less hosts skip
     * instead of failing.
     */
    @Test
    void mixedEmojiTextFallsBackPerCharacter() {
        Assumptions.assumeTrue(hasEmojiFont(), "no emoji-capable font on this host; skipping");
        byte[] mixed = renderText("Arial", "A\uD83D\uDE00A");
        byte[] unassigned = renderText("Arial", "A\uE000A");
        assertFalse(
                Arrays.equals(mixed, unassigned),
                "mixed emoji run collapsed to placeholder glyphs");
    }
}
