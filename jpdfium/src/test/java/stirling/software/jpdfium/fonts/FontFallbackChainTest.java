package stirling.software.jpdfium.fonts;

import java.io.InputStream;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.tukaani.xz.XZInputStream;

import stirling.software.jpdfium.exception.MissingGlyphException;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Fallback-chain resolution and the missing-glyph subset policy.
 *
 * <p>Liberation Sans has no Arabic; the bundled Noto Sans Arabic does. That
 * split is deterministic from the shipped font pack, unlike system fonts.
 */
class FontFallbackChainTest {

    private static byte[] bundled(String resource) throws Exception {
        try (InputStream raw = FontFallbackChainTest.class.getResourceAsStream("/fonts/" + resource)) {
            assumeTrue(raw != null, "bundled font pack not on test classpath: " + resource);
            try (XZInputStream xz = new XZInputStream(raw, 32 * 1024)) {
                return xz.readAllBytes();
            }
        }
    }

    private static byte[] latin() throws Exception {
        return bundled("LiberationSans-Regular.ttf.xz");
    }

    private static byte[] arabic() throws Exception {
        return bundled("NotoSansArabic-Regular.ttf.xz");
    }

    @Test
    void firstCoveringFontWinsAndSegmentsFollowOwnershipRuns() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        // 'A', Arabic letter alef U+0627, 'B', emoji U+1F600 (covered by neither).
        int[] codepoints = {0x41, 0x0627, 0x42, 0x1F600};

        var resolution = FontFallbackChain.resolve(
                List.of(latin(), arabic()), codepoints,
                FontFallbackChain.UncoveredPolicy.NOTDEF);

        assertArrayEquals(new int[] {0, 1, 0, -1}, resolution.fontIndexPerCodepoint());
        assertArrayEquals(new int[] {0x1F600}, resolution.uncoveredCodepoints());
        assertFalse(resolution.allCovered());
        assertEquals(
                List.of(
                        new FontFallbackChain.Segment(0, 0, 1),
                        new FontFallbackChain.Segment(1, 1, 2),
                        new FontFallbackChain.Segment(0, 2, 3),
                        new FontFallbackChain.Segment(-1, 3, 4)),
                resolution.segments());
    }

    @Test
    void failPolicyListsEveryUncoveredCodepoint() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        int[] codepoints = {0x41, 0x1F600, 0x10FFFF};

        MissingGlyphException thrown = assertThrows(MissingGlyphException.class, () ->
                FontFallbackChain.resolve(
                        List.of(latin(), arabic()), codepoints,
                        FontFallbackChain.UncoveredPolicy.FAIL));
        assertTrue(thrown.getMessage().contains("U+1F600"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("U+10FFFF"), thrown.getMessage());
    }

    @Test
    void subsetFailPolicyRefusesWhereLegacySubsetSilentlyMapsToNotdef() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] latin = latin();
        int[] codepoints = {0x41, 0x42, 0x1F600};

        // Positive control: the legacy path subsets the same request without complaint.
        assertTrue(FontNormalizer.subset(latin, codepoints, false).length > 0);

        MissingGlyphException thrown = assertThrows(MissingGlyphException.class, () ->
                FontNormalizer.subset(latin, codepoints, false,
                        FontFallbackChain.UncoveredPolicy.FAIL));
        assertTrue(thrown.getMessage().contains("U+1F600"), thrown.getMessage());
    }

    @Test
    void subsetFailPolicyAcceptsFullyCoveredText() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");

        byte[] subset = FontNormalizer.subset(latin(), new int[] {0x41, 0x42}, false,
                FontFallbackChain.UncoveredPolicy.FAIL);
        assertTrue(subset.length > 0);
        boolean[] covered = FontLib.coversText(subset, new int[] {0x41, 0x42});
        assertTrue(covered[0] && covered[1], "subset must retain the requested glyphs");
    }

    @Test
    void invalidInputsRejected() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real native library");
        byte[] latin = latin();

        assertThrows(IllegalArgumentException.class, () ->
                FontFallbackChain.resolve(List.of(), new int[] {0x41},
                        FontFallbackChain.UncoveredPolicy.NOTDEF));
        assertThrows(IllegalArgumentException.class, () ->
                FontFallbackChain.resolve(List.of(latin), new int[0],
                        FontFallbackChain.UncoveredPolicy.NOTDEF));
        assertThrows(IllegalArgumentException.class, () ->
                FontFallbackChain.resolve(List.of(latin), new int[] {0x41}, null));
        assertThrows(IllegalArgumentException.class, () ->
                FontNormalizer.subset(latin, new int[] {0x41}, false, null));
    }
}
