package stirling.software.jpdfium.text;

import java.util.List;

/**
 * Result of a best-effort, per-page-salvaged text extraction
 * ({@link PdfTextExtractor#extractAllBestEffort}).
 *
 * <p>{@link #pages()} always contains exactly one entry per page in the
 * source document, in page order, so page indices and the page count are
 * preserved even when a page cannot be read: a failed page is present as an
 * empty {@link PageText} and described by a {@link PageFailure} in
 * {@link #failures()}. Pages that PDFium itself tolerates (a damaged content
 * stream that yields no text) also appear as empty pages, but without a
 * failure entry, because no extraction error was raised for them.
 *
 * @param pages    one {@link PageText} per source page, in page order
 * @param failures one entry per page whose extraction raised an error
 */
public record TextExtractionResult(
        List<PageText> pages,
        List<PageFailure> failures
) {
    public TextExtractionResult {
        pages = List.copyOf(pages);
        failures = List.copyOf(failures);
    }

    /**
     * A single page that could not be extracted during a best-effort run.
     *
     * @param pageIndex zero-based index of the failed page
     * @param error     exception type and message describing the failure
     */
    public record PageFailure(int pageIndex, String error) {}

    /** Number of pages in the result; equals the source page count. */
    public int pageCount() {
        return pages.size();
    }

    /** True when at least one page failed to extract. */
    public boolean isPartial() {
        return !failures.isEmpty();
    }

    /** Zero-based indices of the failed pages, in page order. */
    public List<Integer> failedPageIndices() {
        return failures.stream().map(PageFailure::pageIndex).toList();
    }
}
