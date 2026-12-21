package stirling.software.jpdfium.fuzz;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Jazzer target for the destructive Java editing path: open, redact with
 * content removal, flatten, save, and reopen the saved bytes.
 *
 * <p>This is the path where a malformed document can leave stale native page
 * state or a partially written output. Expected parser and validation failures
 * are ignored; unexpected runtime failures and native resource leaks become
 * findings.
 */
public final class PdfEditFuzzTarget {

    private static final String[][] WORD_SETS = {
        {"a"}, {"the", "PDF"}, {"[0-9]+"}, {"e\u0301", "a"}
    };

    private PdfEditFuzzTarget() {}

    public static void fuzzerTestOneInput(byte[] data) {
        FuzzResources.initializeBaseline();
        if (data.length < 16) {
            return;
        }

        int hash = FuzzHash.fnv1a(data);
        String[] words = WORD_SETS[Math.floorMod(hash, WORD_SETS.length)];
        boolean useRegex = (hash & 0x10) != 0;
        boolean caseSensitive = (hash & 0x20) != 0;
        boolean removeContent = (hash & 0x40) == 0;
        boolean wholeWord = (hash & 0x80) != 0;

        try (PdfDocument document = PdfDocument.open(data)) {
            int origPages = document.pageCount();
            int pages = Math.min(origPages, 2);
            for (int i = 0; i < pages; i++) {
                try (PdfPage page = document.page(i)) {
                    page.redactWordsEx(
                            words, 0xFF000000, 0f, useRegex, caseSensitive, removeContent, wholeWord);
                    page.flatten();
                    page.annotations();
                }
            }

            if ((hash & 0x100) != 0) {
                document.setMetadata("Title", "fuzz-" + (hash & 0xFF));
            }

            byte[] saved = document.saveBytes();
            try (PdfDocument reopened = reopen(saved, "saved bytes after edit")) {
                reopened.metadata();
                if (origPages > 0 && reopened.pageCount() <= 0) {
                    throw new AssertionError("edited document reopened with no pages");
                }
                if (reopened.pageCount() > 0) {
                    try (PdfPage page = reopened.page(0)) {
                        page.extractText();
                    }
                }
            }
        } catch (JPDFiumException | IllegalArgumentException expected) {
            // Malformed input and invalid documents take this path.
        } finally {
            FuzzResources.assertNoLeak();
        }
    }

    // Only a failed re-open is a bug; later page or text errors stay expected.
    static PdfDocument reopen(byte[] bytes, String what) {
        try {
            return PdfDocument.open(bytes);
        } catch (JPDFiumException | IllegalArgumentException reopenFailed) {
            throw new AssertionError(what + " must re-open", reopenFailed);
        }
    }
}
