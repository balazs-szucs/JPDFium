package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeLoader;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ef16: a 16pt wrapped paragraph must not be promoted to a heading
 * (bookmark outline / TOC / structure heading), while true short
 * large-font headings are still detected. Fixture trio:
 * ef16-heading-promotion.pdf + ef16-heading-promotion-expected.txt + this test.
 */
class PdfHeadingPromotionEf16Test {

    private static final String PARA_MARKER = "EF16PARA";

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    private Path loadFixture() throws Exception {
        try (InputStream is = getClass().getResourceAsStream("/pdfs/general/ef16-heading-promotion.pdf")) {
            assertNotNull(is, "ef16 fixture PDF not found in test resources");
            Path tmp = Files.createTempFile("ef16-heading-promotion-", ".pdf");
            Files.write(tmp, is.readAllBytes());
            return tmp;
        }
    }

    private List<String> expectedHeadings() throws Exception {
        try (InputStream is = getClass().getResourceAsStream("/pdfs/general/ef16-heading-promotion-expected.txt")) {
            assertNotNull(is, "ef16 expected-headings fixture not found");
            try (var reader = new java.io.BufferedReader(new java.io.InputStreamReader(is, java.nio.charset.StandardCharsets.UTF_8))) {
                return reader.lines().map(String::strip).filter(s -> !s.isEmpty()).toList();
            }
        }
    }

    @Test
    void bookmarkOutlineExcludes16ptParagraphKeepsTrueHeadings() throws Exception {
        Path input = loadFixture();
        try (PdfDocument doc = PdfDocument.open(input)) {
            List<String> titles = PdfBookmarkEditor.fromHeadings(doc).entries().stream()
                    .map(PdfBookmarkEditor.BookmarkEntry::title).toList();
            assertEquals(expectedHeadings(), titles);
            assertTrue(titles.stream().noneMatch(t -> t.contains(PARA_MARKER)), titles.toString());
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void tocDetectionExcludes16ptParagraphKeepsTrueHeadings() throws Exception {
        Path input = loadFixture();
        try (PdfDocument doc = PdfDocument.open(input)) {
            List<String> titles = PdfTocGenerator.detectHeadings(doc, 14.0f).stream()
                    .map(PdfTocGenerator.TocEntry::text).toList();
            assertEquals(expectedHeadings(), titles);
            assertTrue(titles.stream().noneMatch(t -> t.contains(PARA_MARKER)), titles.toString());
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void structureAutoTagCounts16ptParagraphAsParagraphNotHeading() throws Exception {
        Path input = loadFixture();
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfStructureEditor.TagResult result = PdfStructureEditor.autoTag(doc);
            // Pre-fix this was 2 headings / 2 paragraphs: the 16pt paragraph
            // merged with the following 20pt heading into one heading block.
            assertEquals(2, result.headings(), result.summary());
            assertEquals(3, result.paragraphs(), result.summary());
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void writtenOutlineDoesNotContainParagraph() throws Exception {
        Path input = loadFixture();
        Path out = Files.createTempFile("ef16-outline-", ".pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfBookmarkEditor.setBookmarks(doc, PdfBookmarkEditor.fromHeadings(doc), out);
        }
        try (PdfDocument doc = PdfDocument.open(out)) {
            List<String> titles = doc.bookmarks().stream().map(b -> b.title()).toList();
            assertEquals(expectedHeadings(), titles);
            assertFalse(titles.stream().anyMatch(t -> t.contains(PARA_MARKER)), titles.toString());
        } finally {
            Files.deleteIfExists(input);
            Files.deleteIfExists(out);
        }
    }
}
