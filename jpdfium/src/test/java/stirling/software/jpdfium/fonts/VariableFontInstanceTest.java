package stirling.software.jpdfium.fonts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.doc.PdfFontEmbedder;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.NativeRuntime;

/**
 * {@code fvar} named-instance exposure: the synth variable CJK font
 * ({@code fonts/SynthVarCJK.ttf}, generated with fontTools varLib - axis {@code wght}
 * 100..900 default 400, named instances Regular=400/Medium=500/Bold=700, CJK glyphs
 * U+6F22/U+5B57/U+3042/U+AC00) whose name table only carries the default face, so
 * Medium and Bold are reachable solely through {@code fvar}.
 */
class VariableFontInstanceTest {

    private static final Path SYNTH_FONT = Path.of("src/test/resources/fonts/SynthVarCJK.ttf");

    private static byte[] synthFont() throws Exception {
        return Files.readAllBytes(SYNTH_FONT);
    }

    @Test
    void parsesAxesAndNamedInstances() throws Exception {
        FontNormalizer.VariableFontInfo info = FontNormalizer.variableFontInfo(synthFont());

        assertTrue(info.isVariable());
        assertEquals(1, info.axes().size());
        FontNormalizer.VariationAxis axis = info.axes().get(0);
        assertEquals("wght", axis.tag());
        assertEquals(100f, axis.minimum());
        assertEquals(400f, axis.defaultValue());
        assertEquals(900f, axis.maximum());
        assertEquals("Weight", axis.name());

        assertEquals(List.of("Regular", "Medium", "Bold"),
                info.instances().stream().map(FontNormalizer.NamedInstance::name).toList());
        assertEquals(400f, info.instances().get(0).coordinates().get("wght"));
        assertEquals(500f, info.instances().get(1).coordinates().get("wght"));
        assertEquals(700f, info.instances().get(2).coordinates().get("wght"));

        assertTrue(info.instanceNamed("bold").isPresent());
        assertEquals("Bold", info.instanceNamed("BOLD").orElseThrow().name());
        assertTrue(info.instanceNamed("Light").isEmpty());
        assertTrue(info.instanceNamed("").isEmpty());
        assertEquals("Regular", info.defaultInstance().orElseThrow().name());
        assertTrue(info.isDefaultInstance(info.instances().get(0)));
        assertFalse(info.isDefaultInstance(info.instances().get(2)));
    }

    @Test
    void nonVariableTruncatedAndGarbageFontsYieldEmptyInfo() throws Exception {
        FontNormalizer.VariableFontInfo staticInfo = FontNormalizer.variableFontInfo(
                Files.readAllBytes(Path.of("src/test/resources/fonts/DejaVuSerif.ttf")));
        assertFalse(staticInfo.isVariable());
        assertTrue(staticInfo.instances().isEmpty());

        byte[] synth = synthFont();
        assertFalse(FontNormalizer.variableFontInfo(new byte[] {1, 2, 3}).isVariable());
        byte[] truncated = new byte[synth.length / 2];
        System.arraycopy(synth, 0, truncated, 0, truncated.length);
        assertFalse(FontNormalizer.variableFontInfo(truncated).isVariable());
        assertThrows(IllegalArgumentException.class, () -> FontNormalizer.variableFontInfo(null));
        assertThrows(IllegalArgumentException.class, () -> FontNormalizer.variableFontInfo(new byte[0]));
    }

    @Test
    void subsetRejectsNonDefaultInstanceInsteadOfEmbeddingDefaultOutlines() throws Exception {
        byte[] synth = synthFont();
        JPDFiumException refused = assertThrows(JPDFiumException.class,
                () -> FontNormalizer.subset(synth, new int[] {0x6F22}, true, "Bold"));
        assertTrue(refused.getMessage().contains("Bold"), refused.getMessage());
        assertTrue(refused.getMessage().contains("700.0"), refused.getMessage());

        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(synth, new int[] {0x6F22}, true, "Light"));
    }

    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void subsetDefaultInstanceDelegatesToNativeSubsetter() throws Exception {
        boolean full;
        try {
            full = NativeRuntime.isFull();
        } catch (RuntimeException noNativeLibrary) {
            full = false;
        }
        assumeTrue(full, "native subset requires the integration library");
        assertTrue(FontNormalizer.subset(synthFont(), new int[] {0x6F22}, true, "Regular").length > 0);
    }

    @Test
    void embedderDiagnoseResolvesDefaultInstanceAndNamesNonDefaultOnes(@TempDir Path temp)
            throws Exception {
        Path dir = Files.createDirectories(temp.resolve("fonts"));
        Files.copy(SYNTH_FONT, dir.resolve("SynthVarCJK.ttf"));

        assertTrue(PdfFontEmbedder.diagnose("SynthVarCJK", dir).resolved());
        assertTrue(PdfFontEmbedder.diagnose("SynthVarCJK-Regular", dir).resolved());

        PdfFontEmbedder.FontStatus bold = PdfFontEmbedder.diagnose("SynthVarCJK-Bold", dir);
        assertFalse(bold.resolved());
        assertTrue(bold.source().endsWith("SynthVarCJK.ttf"), bold.toString());
        assertTrue(bold.reason().contains("Bold"), bold.reason());
        assertTrue(bold.reason().contains("700.0"), bold.reason());

        PdfFontEmbedder.FontStatus medium = PdfFontEmbedder.diagnose("SynthVarCJK-Medium", dir);
        assertFalse(medium.resolved());
        assertTrue(medium.reason().contains("Medium"), medium.reason());
        assertTrue(medium.reason().contains("500.0"), medium.reason());

        PdfFontEmbedder.FontStatus light = PdfFontEmbedder.diagnose("SynthVarCJK-Light", dir);
        assertFalse(light.resolved());
        assertEquals("no matching font", light.reason());
    }
}
