package stirling.software.jpdfium.fuzz;

import java.awt.image.BufferedImage;
import java.io.IOException;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import com.code_intelligence.jazzer.junit.FuzzTest;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.ColorType;
import stirling.software.jpdfium.model.ImageFormat;

/**
 * Jazzer regression + fuzz targets for the three read-only entry points over
 * raw PDF bytes: open, extract, and render.
 *
 * <p>Shape follows the Stirling-Office-Convert {@code PdfFuzzTest} model: one
 * {@code @FuzzTest} method per entry point, each with its own committed
 * corpus directory under {@code PdfJazzerFuzzTestInputs/<method>/}. In a
 * normal build the corpus is replayed as regression tests (the {@code
 * fuzzTest} Gradle task, wired into {@code check}); with {@code
 * JAZZER_FUZZ=1} the same methods become coverage-guided fuzzing runs.
 *
 * <p>Finding policy: malformed input is rejected with {@link
 * JPDFiumException} (or {@link IllegalArgumentException} for null/empty
 * input) and that is expected. Anything else escaping a target - a hard
 * runtime exception, an {@link Error}, or a native-resource leak reported by
 * {@link FuzzResources} - is a fuzz finding.
 *
 * <p>Render parameters are derived from the trailing bytes of the input
 * rather than consumed from the front via {@link FuzzedDataProvider}, so the
 * committed seeds stay plain, human-openable PDFs (the leading {@code %PDF}
 * header is never eaten as a selector) and fuzzer mutations of the trailer
 * region explore the parameter space.
 */
class PdfJazzerFuzzTest {

    private static final int MAX_INPUT_BYTES = 1_048_576;
    private static final int MAX_PAGES = 8;
    private static final int MAX_EXTRACT_PAGES = 2;

    private static final ImageFormat[] FORMATS = {
        ImageFormat.PNG, ImageFormat.JPEG, ImageFormat.BMP, ImageFormat.TIFF
    };
    private static final ColorType[] COLORS = ColorType.values();

    // Runs the corpus in regression mode; JAZZER_FUZZ=1 turns it into a real fuzzing run
    @FuzzTest(maxDuration = "5m")
    void opensArbitraryPdfBytes(FuzzedDataProvider data) {
        FuzzResources.initializeBaseline();
        try {
            byte[] pdf = data.consumeRemainingAsBytes();
            if (pdf.length < 8 || pdf.length > MAX_INPUT_BYTES) {
                return;
            }
            try (PdfDocument document = PdfDocument.open(pdf)) {
                int pages = document.pageCount();
                document.metadata();
                // Touch results so dead-code elimination cannot skip the work.
                if (pages == -1) {
                    throw new IllegalStateException("pageCount sentinel");
                }
            }
        } catch (JPDFiumException | IllegalArgumentException expected) {
            // Malformed input is reported as JPDFiumException; anything else is a finding.
        } finally {
            FuzzResources.assertNoLeak();
        }
    }

    @FuzzTest(maxDuration = "5m")
    void extractsFromArbitraryPdfBytes(FuzzedDataProvider data) {
        FuzzResources.initializeBaseline();
        try {
            byte[] pdf = data.consumeRemainingAsBytes();
            if (pdf.length < 8 || pdf.length > MAX_INPUT_BYTES) {
                return;
            }
            try (PdfDocument document = PdfDocument.open(pdf)) {
                document.metadata();
                document.bookmarks();
                document.attachments();

                int pages = Math.min(document.pageCount(), MAX_EXTRACT_PAGES);
                for (int i = 0; i < pages; i++) {
                    try (PdfPage page = document.page(i)) {
                        page.extractText();
                        page.extractTextJson();
                        page.extractCharPositionsJson();
                        page.findTextJson("a");
                        page.annotations();
                        page.links();
                        page.structureTree();
                        page.thumbnailImage().ifPresent(BufferedImage::flush);
                    }
                }
            }
        } catch (JPDFiumException | IllegalArgumentException expected) {
            // Malformed input and invalid documents take this path.
        } finally {
            FuzzResources.assertNoLeak();
        }
    }

    @FuzzTest(maxDuration = "5m")
    void rendersArbitraryPdfBytes(FuzzedDataProvider data) {
        FuzzResources.initializeBaseline();
        try {
            byte[] pdf = data.consumeRemainingAsBytes();
            if (pdf.length < 8 || pdf.length > MAX_INPUT_BYTES) {
                return;
            }
            try (PdfDocument document = PdfDocument.open(pdf)) {
                int pages = document.pageCount();
                if (pages <= 0 || pages > MAX_PAGES) {
                    return;
                }
                // Trailing bytes pick the parameters; the leading %PDF header is constant.
                int n = pdf.length;
                ImageFormat format = FORMATS[Math.floorMod(pdf[n - 1], FORMATS.length)];
                ColorType color = COLORS[Math.floorMod(pdf[n - 2], COLORS.length)];
                int dpi = 18 + Math.floorMod(pdf[n - 3], 30);

                try (PdfPage page = document.page(0)) {
                    page.renderToBytes(dpi, format, 70, color);

                    BufferedImage image = page.renderImage(dpi, color);
                    if (image != null) {
                        image.flush();
                    }
                }
            }
        } catch (JPDFiumException | IllegalArgumentException | IOException expected) {
            // Malformed input, invalid documents, and unsupported encoders take this path.
        } finally {
            FuzzResources.assertNoLeak();
        }
    }
}
