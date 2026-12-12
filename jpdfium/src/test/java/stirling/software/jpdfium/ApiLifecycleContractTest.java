package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * API lifecycle contract fixes: typed page bounds, null-argument parity,
 * {@link PdfDocument#isClosed()}, and page-close racing text extraction.
 */
class ApiLifecycleContractTest {

    private static Path pdfPath(String name) throws Exception {
        var url = ApiLifecycleContractTest.class.getResource("/pdfs/general/" + name);
        assertNotNull(url, name + " test resource missing");
        return Path.of(url.toURI());
    }

    @Test
    void pageIndexBoundsThrowIndexOutOfBounds() throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdfPath("minimal.pdf"))) {
            int count = doc.pageCount();
            assertThrows(IndexOutOfBoundsException.class, () -> doc.page(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> doc.page(count));
            assertThrows(IndexOutOfBoundsException.class, () -> doc.page(Integer.MAX_VALUE));
            assertThrows(IndexOutOfBoundsException.class, () -> doc.getPageBoxes(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> doc.getPageBoxes(count));
        }
    }

    @Test
    void nullArgumentsThrowIllegalArgumentNotNpe() {
        assertThrows(IllegalArgumentException.class,
                () -> PdfDocument.fromImages((List<BufferedImage>) null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDocument.fromImage((BufferedImage) null));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDocument.fromImage((BufferedImage) null,
                        stirling.software.jpdfium.model.ImageToPdfOptions.builder().build()));
        assertThrows(IllegalArgumentException.class,
                () -> PdfDocument.mergeDocuments(null));
    }

    @Test
    void documentReportsIsClosed() throws Exception {
        PdfDocument doc = PdfDocument.open(pdfPath("minimal.pdf"));
        assertFalse(doc.isClosed());
        doc.close();
        assertTrue(doc.isClosed());
        doc.close();
        assertTrue(doc.isClosed());
    }

    // extractText() is a compound raw-PDFium sequence (load/count/get/close);
    // a concurrent page close freeing the page mid-sequence used to SIGSEGV
    // the JVM inside FPDFText_LoadPage. close() must either win the page
    // monitor first (typed IllegalStateException for the worker) or wait.
    @Test
    @Timeout(120)
    void pageCloseRacingExtractTextThrowsTypedNeverCrashes() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "close-race probe requires real native library");
        Path path = pdfPath("mozilla_tracemonkey.pdf");
        for (int trial = 0; trial < 10; trial++) {
            PdfDocument doc = PdfDocument.open(path);
            PdfPage page = doc.page(0);
            AtomicBoolean stop = new AtomicBoolean();
            AtomicReference<Throwable> err = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    while (!stop.get()) {
                        page.extractText();
                    }
                } catch (Throwable t) {
                    err.set(t);
                }
            }, "extract-close-race-" + trial);
            worker.setDaemon(true);
            worker.start();
            Thread.sleep(20);
            page.close();
            stop.set(true);
            worker.join(10_000);
            assertFalse(worker.isAlive(), "extract worker hung after page close, trial " + trial);
            Throwable t = err.get();
            assertTrue(t == null || t instanceof IllegalStateException,
                    "worker must end cleanly or with IllegalStateException, got: " + t);
            doc.close();
        }
    }
}
