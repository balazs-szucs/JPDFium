package stirling.software.jpdfium.fuzz;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.awt.image.BufferedImage;

/**
 * Jazzer target for the text, annotation, link, structure, and attachment
 * inspection paths.
 *
 * <p>Malformed PDFs are expected to fail; only unexpected runtime failures
 * escape the target and become findings.
 */
public final class PdfTextFuzzTarget {

    private static final String[] NEEDLES = {
        "a", "the", "e\u0301", "([0-9]+", "\u202eabc", "a\"b\\c", ""
    };

    private PdfTextFuzzTarget() {}

    public static void fuzzerTestOneInput(byte[] data) {
        FuzzResources.initializeBaseline();
        if (data.length < 8) {
            return;
        }

        int hash = FuzzHash.fnv1a(data);
        String needle = NEEDLES[Math.floorMod(hash, NEEDLES.length)];
        try (PdfDocument document = PdfDocument.open(data)) {
            if (document.metadata() == null
                    || document.bookmarks() == null
                    || document.attachments() == null) {
                throw new AssertionError("document inspection returned null");
            }

            int pages = Math.min(document.pageCount(), 2);
            for (int i = 0; i < pages; i++) {
                try (PdfPage page = document.page(i)) {
                    if (page.extractText() == null) {
                        throw new AssertionError("extractText returned null");
                    }
                    assertJsonShape("extractTextJson", page.extractTextJson());
                    assertJsonShape("extractCharPositionsJson", page.extractCharPositionsJson());
                    if (!needle.isEmpty()) {
                        assertJsonShape("findTextJson", page.findTextJson(needle));
                    }
                    if (page.annotations() == null
                            || page.links() == null
                            || page.structureTree() == null) {
                        throw new AssertionError("page inspection returned null");
                    }
                    page.thumbnailImage().ifPresent(BufferedImage::flush);
                }
            }
        } catch (JPDFiumException | IllegalArgumentException expected) {
            // Malformed input and invalid documents take this path.
        } finally {
            FuzzResources.assertNoLeak();
        }
    }

    private static void assertJsonShape(String op, String json) {
        if (json == null || json.isEmpty()) {
            throw new AssertionError(op + " returned null/empty");
        }
        char first = json.charAt(0);
        if (first != '{' && first != '[') {
            throw new AssertionError(op + " returned non-JSON prefix: " + first);
        }
    }
}
