package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;

/**
 * Korean font-name substitution in {@link PdfFontEmbedder}: the bundled pack's only
 * Hangul-capable face is Droid Sans Fallback Full (its cmap covers all 11,172 Hangul
 * syllables; Liberation/DejaVu/Noto Sans Arabic cover none), so Korean sans and serif
 * (myeongjo/batang) names must resolve to it, exactly as the existing Chinese names
 * (SimSun, PMingLiu, ...) do. A real installed Korean face with the exact name still
 * beats the bundled alias, and styled requests (Bold/Light/Black) stay unresolved
 * against the bundled-only index because the pack carries no CJK bold or weight face,
 * matching the SimSun-Bold precedent.
 *
 * <p>Synth trio in {@code synth/kr-fonts/}: Identity-H CID PDFs with no embedded program
 * and a ToUnicode map from CID 1 to one Hangul syllable per font (MalgunGothic/Dotum,
 * Batang/NanumGothic/NanumMyeongjo, AppleSDGothicNeo/NotoSansKR/NotoSerifKR), plus a
 * MalgunGothic-Bold line that must stay unresolved.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class KoreanFontSubstitutionTest {

    private static final String DROID = "DroidSansFallbackFull.ttf.xz";

    private static byte[] synth(String name) throws Exception {
        URL url = KoreanFontSubstitutionTest.class.getResource("/synth/kr-fonts/" + name);
        assertNotNull(url, "synth fixture missing: " + name);
        return Files.readAllBytes(Path.of(url.toURI()));
    }

    private static void assertResolvesToDroid(String name, Path empty) {
        PdfFontEmbedder.FontStatus status = PdfFontEmbedder.diagnose(name, empty);
        assertTrue(status.resolved(), name + ": " + status);
        assertTrue(status.source().endsWith(DROID), name + ": " + status.source());
        assertEquals(8, status.fsType(), name + ": Droid manifest fsType");
    }

    @Test
    void koreanSansNamesResolveToBundledHangulFace(@TempDir Path empty) {
        for (String name : List.of(
                "MalgunGothic", "Malgun Gothic", "ABCDEF+MalgunGothic",
                "Dotum", "DotumChe", "Gulim", "GulimChe",
                "AppleSDGothicNeo", "AppleSDGothicNeo-Regular", "Apple SD Gothic Neo",
                "NotoSansKR", "NotoSansKR-Regular", "Noto Sans KR", "NotoSansCJKkr-Regular",
                "NanumGothic", "NanumGothic-Regular", "NanumBarunGothic",
                "NanumSquare", "NanumSquareR", "NanumSquareRound", "NanumSquareRoundR")) {
            assertResolvesToDroid(name, empty);
        }
    }

    @Test
    void koreanSerifNamesResolveToBundledHangulFace(@TempDir Path empty) {
        for (String name : List.of(
                "Batang", "BatangChe", "Gungsuh", "GungsuhChe", "AppleMyungjo",
                "NotoSerifKR", "NotoSerifKR-Regular", "Noto Serif KR", "NotoSerifCJKkr-Regular",
                "NanumMyeongjo")) {
            assertResolvesToDroid(name, empty);
        }
    }

    @Test
    void koreanStyledRequestsStayUnresolvedWithoutSystemFace(@TempDir Path empty) {
        // The bundled pack has a single regular CJK face; a Bold/weight request must not
        // silently take the regular outlines (same rule as Verdana-Bold and SimSun-Bold).
        // An installed face with that exact name is still found by exact lookup first.
        for (String name : List.of(
                "MalgunGothic-Bold", "Dotum-Bold", "Batang-Bold",
                "AppleSDGothicNeo-Bold", "AppleSDGothicNeo-Light", "AppleSDGothicNeo-Medium",
                "NotoSansKR-Bold", "NotoSansKR-Black", "NotoSerifKR-Bold",
                "NanumGothic-Bold", "NanumSquareB", "SimSun-Bold")) {
            PdfFontEmbedder.FontStatus status = PdfFontEmbedder.diagnose(name, empty);
            assertFalse(status.resolved(), name + ": " + status);
            assertEquals("no matching font", status.reason(), name);
        }
    }

    @Test
    void malgunDotumSynthEmbedsHangul(@TempDir Path empty) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(synth("malgun-dotum.pdf"), empty);
        assertEmbedded(result, Set.of("MalgunGothic", "Dotum"), Set.of("MalgunGothic-Bold"));
        assertEquals(Set.of("MalgunGothic-Bold"), Set.copyOf(result.unresolved()), result.toString());
        assertTextContains(result, "한", "국");
    }

    @Test
    void batangNanumSynthEmbedsHangul(@TempDir Path empty) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(synth("batang-nanum.pdf"), empty);
        assertEmbedded(
                result, Set.of("Batang", "NanumGothic", "NanumMyeongjo"), Set.of());
        assertTrue(result.unresolved().isEmpty(), result.toString());
        assertTextContains(result, "테", "스", "트");
    }

    @Test
    void appleNotoSynthEmbedsHangul(@TempDir Path empty) throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font replacement unavailable");
        PdfFontEmbedder.Result result = PdfFontEmbedder.embedMissing(synth("apple-noto.pdf"), empty);
        assertEmbedded(
                result,
                Set.of("AppleSDGothicNeo-Regular", "NotoSansKR-Regular", "NotoSerifKR-Regular"),
                Set.of());
        assertTrue(result.unresolved().isEmpty(), result.toString());
        assertTextContains(result, "안", "녕", "하");
    }

    private static void assertEmbedded(
            PdfFontEmbedder.Result result, Set<String> embedded, Set<String> notEmbedded)
            throws Exception {
        assertEquals(embedded, Set.copyOf(result.embedded()), result.statuses().toString());
        for (PdfFontEmbedder.FontStatus status : result.statuses()) {
            if (embedded.contains(status.baseName())) {
                assertTrue(status.resolved(), status.toString());
            } else if (notEmbedded.contains(status.baseName())) {
                assertFalse(status.resolved(), status.toString());
            }
        }
        try (PdfDocument doc = PdfDocument.open(result.pdf())) {
            Map<String, PdfFontAuditor.FontResource> fonts = PdfFontAuditor.inventory(doc).stream()
                    .collect(Collectors.toMap(
                            PdfFontAuditor.FontResource::baseName, font -> font, (a, b) -> a));
            for (String name : embedded) {
                assertNotNull(fonts.get(name), "inventoried: " + name);
                assertTrue(fonts.get(name).embedded(), name + " must carry a program after embedding");
            }
            for (String name : notEmbedded) {
                assertNotNull(fonts.get(name), "inventoried: " + name);
                assertFalse(fonts.get(name).embedded(), name + " must stay programless");
            }
        }
    }

    private static void assertTextContains(PdfFontEmbedder.Result result, String... syllables)
            throws Exception {
        try (PdfDocument doc = PdfDocument.open(result.pdf())) {
            String text = doc.page(0).extractText();
            for (String syllable : syllables) {
                assertTrue(text.contains(syllable),
                        "extracted text must keep " + syllable + " via ToUnicode, got: " + text);
            }
        }
    }
}
