package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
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

    // ------------------------------------------------------------------ fonts

    /**
     * A renamed subset of DejaVu Serif (family {@code Embedded}, glyphs
     * {@code AgQ} only) that no system font directory provides, so a render
     * using it can only come from the SVG's own embedded font data.
     */
    private static String embeddedFontBase64() throws Exception {
        try (InputStream in = SvgConverterTest.class.getResourceAsStream("/fonts/fd630-embedded.ttf")) {
            assertTrue(in != null, "fd630-embedded.ttf test resource");
            return Base64.getEncoder().encodeToString(in.readAllBytes());
        }
    }

    private static String textSvg(String fontFamily, String fontFaceCss) {
        String style = fontFaceCss == null ? "" : "<style>" + fontFaceCss + "</style>";
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"200\" height=\"80\">"
                + "<rect width=\"200\" height=\"80\" fill=\"#ffffff\"/>"
                + style
                + "<text x=\"10\" y=\"55\" font-size=\"48\" fill=\"#000000\" font-family=\""
                + fontFamily + "\">AgQ</text></svg>";
    }

    private static int inkPixels(RenderResult result) {
        int ink = 0;
        byte[] pixels = result.rgba();
        for (int i = 0; i + 2 < pixels.length; i += 4) {
            if ((pixels[i] & 0xFF) < 200) {
                ink++;
            }
        }
        return ink;
    }

    private static int differingPixels(RenderResult a, RenderResult b) {
        assertEquals(a.rgba().length, b.rgba().length, "same raster size");
        int diff = 0;
        byte[] x = a.rgba();
        byte[] y = b.rgba();
        for (int i = 0; i + 2 < x.length; i += 4) {
            for (int c = 0; c < 3; c++) {
                if (Math.abs((x[i + c] & 0xFF) - (y[i + c] & 0xFF)) > 16) {
                    diff++;
                    break;
                }
            }
        }
        return diff;
    }

    @Test
    void honoursFontEmbeddedAsDataUri() throws Exception {
        String css = "@font-face{font-family:'FD630 Embedded';"
                + "src:url(data:font/ttf;base64," + embeddedFontBase64() + ") format('truetype');}";
        RenderResult embedded = SvgConverter.toRgba(
                textSvg("FD630 Embedded", css).getBytes(StandardCharsets.UTF_8));
        RenderResult plain = SvgConverter.toRgba(
                textSvg("FD630 Embedded", null).getBytes(StandardCharsets.UTF_8));
        assertTrue(inkPixels(embedded) > 0, "embedded font renders text");
        int diff = differingPixels(embedded, plain);
        assertTrue(diff > 100,
                "data-URI font must change the render vs the fallback (diff=" + diff + ")");
    }

    @Test
    void externalFontReferencesStayUnfetched() throws Exception {
        RenderResult plain = SvgConverter.toRgba(
                textSvg("FD630 Embedded", null).getBytes(StandardCharsets.UTF_8));
        String external = "@font-face{font-family:'FD630 Embedded';src:url(fd630-embedded.ttf);}";
        RenderResult viaFile = SvgConverter.toRgba(
                textSvg("FD630 Embedded", external).getBytes(StandardCharsets.UTF_8));
        assertEquals(0, differingPixels(viaFile, plain),
                "relative external font refs must not be fetched from disk");
    }

    @Test
    void malformedFontFaceDataFallsBackCleanly() throws Exception {
        RenderResult plain = SvgConverter.toRgba(
                textSvg("FD630 Embedded", null).getBytes(StandardCharsets.UTF_8));
        String bad = "@font-face{font-family:'FD630 Embedded';"
                + "src:url(data:font/ttf;base64,!!!not-base64!!!);}";
        RenderResult viaBad = SvgConverter.toRgba(
                textSvg("FD630 Embedded", bad).getBytes(StandardCharsets.UTF_8));
        assertEquals(0, differingPixels(viaBad, plain),
                "malformed embedded font data is ignored, not fatal");
        assertTrue(inkPixels(viaBad) > 0, "fallback still renders text");
    }
}
