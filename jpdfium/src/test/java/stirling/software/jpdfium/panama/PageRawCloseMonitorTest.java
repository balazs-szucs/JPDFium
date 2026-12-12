package stirling.software.jpdfium.panama;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Isolated;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.doc.Annotation;

import java.net.URL;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * A raw-segment page read must hold the page monitor across its whole native
 * sequence, so a concurrent close either runs first (the read then fails with
 * IllegalStateException before touching native state) or waits until the
 * read finishes. Without the monitor, close flips the closed flag and frees
 * the native page while the read is still queued for the execution domain,
 * and the read then hands PDFium a dangling FPDF_PAGE pointer.
 *
 * <p>The gate holds the execution domain while the listing thread is queued
 * inside it, which makes the interleaving deterministic: on the unfixed code
 * the closing thread observably marks the page closed before the listing can
 * run; with the monitor it parks before marking anything.
 */
@Isolated
class PageRawCloseMonitorTest {

    private static Thread threadIn(String classNameFragment, Thread... threads) {
        for (Thread t : threads) {
            if (t == null || !t.isAlive()) {
                continue;
            }
            for (StackTraceElement frame : t.getStackTrace()) {
                if (frame.getClassName().contains(classNameFragment)) {
                    return t;
                }
            }
        }
        return null;
    }

    private static boolean awaitCondition(long timeoutMillis, BooleanSupplier condition)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(5);
        }
        return condition.getAsBoolean();
    }

    @Test
    void closeWaitsForInFlightAnnotationListing() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "raw monitor test requires real native library");
        URL url = getClass().getResource("/pdfs/general/minimal.pdf");
        assertNotNull(url, "minimal.pdf test resource missing");

        CountDownLatch admitted = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        AtomicReference<Throwable> gateFailure = new AtomicReference<>();
        AtomicReference<List<Annotation>> listing = new AtomicReference<>();
        AtomicReference<Throwable> listingFailure = new AtomicReference<>();
        AtomicReference<Throwable> closeFailure = new AtomicReference<>();

        try (PdfDocument doc = PdfDocument.open(Path.of(url.toURI()))) {
            PdfPage page = doc.page(0);
            assertDoesNotThrow(page::annotations);

            Thread gate = Thread.ofPlatform().unstarted(() -> {
                try {
                    PdfiumRuntime.executeGated(() -> null, admitted, proceed);
                } catch (Throwable t) {
                    gateFailure.set(t);
                }
            });
            Thread lister = Thread.ofPlatform().unstarted(() -> {
                try {
                    listing.set(page.annotations());
                } catch (Throwable t) {
                    listingFailure.set(t);
                }
            });
            Thread closer = Thread.ofPlatform().unstarted(() -> {
                try {
                    page.close();
                } catch (Throwable t) {
                    closeFailure.set(t);
                }
            });
            try {
                gate.start();
                assertTrue(admitted.await(10, TimeUnit.SECONDS), "gate was not admitted");

                lister.start();
                boolean queued = awaitCondition(10_000, () ->
                        threadIn("PdfAnnotations", lister) != null
                                && lister.getState() == Thread.State.WAITING);
                assertTrue(queued, "annotation listing did not queue for the domain");

                closer.start();
                boolean closerSettled = awaitCondition(10_000, () -> {
                    if (threadIn("PdfPage", closer) == null) {
                        return false;
                    }
                    return closer.getState() == Thread.State.BLOCKED
                            || closer.getState() == Thread.State.WAITING
                            || page.isClosed();
                });
                assertTrue(closerSettled, "closing thread did not reach a wait point in close()");
                assertEquals(Thread.State.BLOCKED, closer.getState(),
                        "close() must block on the page monitor while a raw-segment read is in flight");
                assertFalse(page.isClosed(),
                        "close() marked the page closed while a raw-segment listing was "
                                + "still in flight; the listing would then run against "
                                + "freed native state");
            } finally {
                proceed.countDown();
            }
            gate.join(10_000);
            lister.join(10_000);
            closer.join(10_000);

            assertNull(gateFailure.get(), "gate failed: " + gateFailure.get());
            assertNull(listingFailure.get(), "listing failed: " + listingFailure.get());
            assertNotNull(listing.get(), "listing did not complete after the gate opened");
            assertNull(closeFailure.get(), "close failed: " + closeFailure.get());
            assertTrue(page.isClosed(), "page must be closed once the closer runs");
        }
    }

    @Test
    void rawReadsFailWithIllegalStateAfterClose() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "raw monitor test requires real native library");
        URL url = getClass().getResource("/pdfs/general/minimal.pdf");
        assertNotNull(url, "minimal.pdf test resource missing");

        try (PdfDocument doc = PdfDocument.open(Path.of(url.toURI()))) {
            PdfPage page = doc.page(0);
            page.close();
            assertThrows(IllegalStateException.class, page::annotations);
            assertThrows(IllegalStateException.class, page::links);
            assertThrows(IllegalStateException.class, page::structureTree);
            assertThrows(IllegalStateException.class, page::thumbnail);
            assertThrows(IllegalStateException.class, page::thumbnailImage);
        }
    }
}
