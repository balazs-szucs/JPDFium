package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Metric-compatible clone mapping audit (bundled faces only).
 *
 * <p>Calibri/Cambria/Arial are pinned in {@code PdfFontEmbedderTest}; this table
 * pins the remaining families from the audit: Times New Roman and Courier New
 * (Liberation clones), Verdana (DejaVu Sans), and the two families with no
 * bundled clone, Georgia (Gelasio is not bundled) and Consolas (no
 * metric-compatible clone exists; Liberation Mono carries Courier metrics and
 * must not be aliased to it).
 */
class Fd596MetricCloneTest {

    private static void assertBundled(Path empty, String request, String suffix) {
        PdfFontEmbedder.FontStatus status = PdfFontEmbedder.diagnose(request, empty);
        assertTrue(status.resolved(), request + ": " + status.reason());
        assertTrue(status.source().endsWith(suffix), request + " -> " + status.source());
        assertEquals(0, status.fsType(), request);
    }

    @Test
    void bundledClonesResolveTimesCourierAndVerdana(@TempDir Path empty) {
        assertBundled(empty, "TimesNewRoman", "LiberationSerif-Regular.ttf.xz");
        assertBundled(empty, "TimesNewRoman-BoldItalic", "LiberationSerif-BoldItalic.ttf.xz");
        assertBundled(empty, "CourierNew", "LiberationMono-Regular.ttf.xz");
        assertBundled(empty, "CourierNew-Bold", "LiberationMono-Bold.ttf.xz");
        assertBundled(empty, "Verdana", "DejaVuSans.ttf.xz");
        // DejaVu Sans is bundled in regular only, so a styled Verdana stays unresolved.
        assertFalse(PdfFontEmbedder.diagnose("Verdana-Bold", empty).resolved());
    }

    @Test
    void georgiaAndConsolasStayUnresolvedWithoutABundledClone(@TempDir Path empty) {
        // Gelasio (the Georgia clone) is not bundled and Consolas has no
        // metric-compatible clone at all; neither may silently use another face.
        for (String request : new String[] {"Georgia", "Georgia-Bold", "Consolas", "Consolas-Bold"}) {
            PdfFontEmbedder.FontStatus status = PdfFontEmbedder.diagnose(request, empty);
            assertFalse(status.resolved(), request + " -> " + status.source());
        }
    }

    @Test
    void installedGelasioResolvesGeorgia(@TempDir Path temp) throws IOException {
        byte[] data = Files.readAllBytes(Path.of("src/test/resources/fonts/DejaVuSerif.ttf"));
        data = replacePadded(data, "DejaVuSerif".getBytes(StandardCharsets.US_ASCII),
                "Gelasio".getBytes(StandardCharsets.US_ASCII));
        data = replacePadded(data, "DejaVuSerif".getBytes(StandardCharsets.UTF_16BE),
                "Gelasio".getBytes(StandardCharsets.UTF_16BE));
        Path gelasio = Files.write(temp.resolve("Gelasio.ttf"), data);

        PdfFontEmbedder.FontStatus status = PdfFontEmbedder.diagnose("Georgia", temp);
        assertTrue(status.resolved(), status.reason());
        assertEquals(gelasio.toString(), status.source());
        // The patched face is regular only; a styled Georgia request stays unresolved.
        assertFalse(PdfFontEmbedder.diagnose("Georgia-Bold", temp).resolved());
    }

    /** Replace every {@code needle} with {@code replacement} NUL-padded to the same length. */
    private static byte[] replacePadded(byte[] data, byte[] needle, byte[] replacement) {
        byte[] padded = Arrays.copyOf(replacement, needle.length);
        byte[] out = data.clone();
        for (int i = 0; i + needle.length <= out.length; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (out[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                System.arraycopy(padded, 0, out, i, padded.length);
                i += needle.length - 1;
            }
        }
        return out;
    }
}
