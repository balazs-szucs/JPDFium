package stirling.software.jpdfium.fuzz;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;

import java.awt.image.BufferedImage;

/**
 * Jazzer target for the PDF open, page enumeration, metadata, and render path.
 *
 * <p>Malformed PDFs are expected to fail; only unexpected runtime failures
 * escape the target and become findings.
 */
public final class PdfFuzzTarget {

    private PdfFuzzTarget() {}

    public static void fuzzerTestOneInput(byte[] data) {
        FuzzResources.initializeBaseline();
        if (data.length < 8) {
            return;
        }

        int hash = FuzzHash.fnv1a(data);
        try (PdfDocument document = PdfDocument.open(data)) {
            int pages = document.pageCount();
            if (pages > 0) {
                int dpi = 18 + Math.floorMod(hash, 31);
                try (PdfPage page = document.page(0)) {
                    BufferedImage image = page.renderImage(dpi);
                    if (image != null) {
                        if (image.getWidth() <= 0 || image.getHeight() <= 0) {
                            image.flush();
                            throw new AssertionError("rendered image must have positive dimensions");
                        }
                        image.flush();
                    }
                }
            }
            if (document.metadata() == null) {
                throw new AssertionError("document.metadata() returned null");
            }
            if (pages > 0) {
                byte[] saved = document.saveBytes();
                try (PdfDocument reopened = PdfDocument.open(saved)) {
                    int reopenedPages = reopened.pageCount();
                    if (reopenedPages <= 0) {
                        throw new AssertionError("saved bytes reopened with no pages");
                    }
                } catch (JPDFiumException | IllegalArgumentException reopenFailed) {
                    throw new AssertionError("saved bytes must re-open", reopenFailed);
                }
            }
        } catch (JPDFiumException | IllegalArgumentException expected) {
            // Malformed input and invalid documents take this path.
        } finally {
            FuzzResources.assertNoLeak();
        }
    }
}
