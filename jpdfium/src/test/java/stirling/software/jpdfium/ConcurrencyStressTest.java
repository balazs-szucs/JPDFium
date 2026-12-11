package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.NativeRuntime;
import stirling.software.jpdfium.panama.PdfiumRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Bounded concurrency stress (jp20-threads): the documented contract is one document
 * confined to one thread at a time, independent documents usable in parallel, and
 * PDFium calls serialized by {@link PdfiumRuntime}. These tests pin the edges of
 * that contract: misuse must fail with typed exceptions, never a native crash,
 * and the process pool must notice a dead worker promptly.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class ConcurrencyStressTest {

    @TempDir Path tmp;

    private static Path minimalPdf() throws Exception {
        URL url = ConcurrencyStressTest.class.getResource("/pdfs/general/minimal.pdf");
        assertNotNull(url, "minimal.pdf test resource missing");
        return Path.of(url.toURI());
    }

    private static void assumeFull() {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium native library");
    }

    /** (a) Independent documents from 16 threads render identical output. */
    @Test
    @Timeout(180)
    void parallelDifferentDocumentsRenderConsistently() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        long baseline;
        try (var doc = PdfDocument.open(pdf); var page = doc.page(0)) {
            baseline = Arrays.hashCode(page.renderAt(100).rgba());
        }
        int threads = 16;
        var ex = Executors.newFixedThreadPool(threads);
        try {
            var start = new CountDownLatch(1);
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(ex.submit(() -> {
                    start.await();
                    try (var doc = PdfDocument.open(pdf); var page = doc.page(0)) {
                        for (int k = 0; k < 3; k++) {
                            if (Arrays.hashCode(page.renderAt(100).rgba()) != baseline) {
                                return false;
                            }
                        }
                        return true;
                    }
                }));
            }
            start.countDown();
            for (var f : futures) {
                assertTrue(f.get(120, TimeUnit.SECONDS), "parallel render checksum diverged");
            }
        } finally {
            ex.shutdownNow();
        }
    }

    /** (b) One document, per-thread page objects opened and rendered concurrently. */
    @Test
    @Timeout(180)
    void parallelOwnPagesFromOneDocumentRender() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        try (var doc = PdfDocument.open(pdf)) {
            int threads = 8;
            var ex = Executors.newFixedThreadPool(threads);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    int idx = i % doc.pageCount();
                    futures.add(ex.submit(() -> {
                        try (var page = doc.page(idx)) {
                            for (int k = 0; k < 3; k++) {
                                assertTrue(page.renderAt(100).rgba().length > 0);
                            }
                        }
                        return null;
                    }));
                }
                for (var f : futures) {
                    f.get(120, TimeUnit.SECONDS);
                }
            } finally {
                ex.shutdownNow();
            }
        }
    }

    /** (c) A page whose owning document is closed must fail typed, not render silently. */
    @Test
    @Timeout(60)
    void pageOfClosedDocumentFailsWithIllegalState() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        var doc = PdfDocument.open(pdf);
        var page = doc.page(0);
        doc.close();
        assertThrows(IllegalStateException.class, () -> page.renderAt(100),
                "render after owner close must be rejected");
        assertThrows(IllegalStateException.class, page::extractText,
                "extractText after owner close must be rejected");
        assertThrows(IllegalStateException.class, page::rotation,
                "rotation after owner close must be rejected");
        // Closing the orphaned page afterwards stays a safe no-throw cleanup.
        page.close();
        doc.close(); // idempotent
    }

    /** (c) Closing the document under a rendering thread: typed failure, no hang/crash. */
    @Test
    @Timeout(120)
    void closeDuringRenderEndsInTypedFailure() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        var doc = PdfDocument.open(pdf);
        var page = doc.page(0);
        AtomicInteger successes = new AtomicInteger();
        AtomicReference<Throwable> terminal = new AtomicReference<>();
        Thread renderer = new Thread(() -> {
            try {
                for (int i = 0; i < 10_000; i++) {
                    page.renderAt(200);
                    successes.incrementAndGet();
                }
            } catch (Throwable t) {
                terminal.set(t);
            }
        }, "jp20-close-race-renderer");
        renderer.setDaemon(true);
        renderer.start();
        Thread.sleep(150);
        doc.close();
        renderer.join(60_000);
        assertTrue(!renderer.isAlive(), "renderer must terminate after owner close");
        assertTrue(successes.get() > 0, "renderer should have completed in-flight work first");
        Throwable t = terminal.get();
        assertNotNull(t, "renderer must end with a typed failure once the document is closed");
        assertTrue(t instanceof IllegalStateException,
                "expected IllegalStateException after owner close, got " + t);
        page.close();
    }

    /** (d) Parallel saves of the same document object produce valid outputs. */
    @Test
    @Timeout(180)
    void parallelSavesOfSameDocumentAreValid() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        try (var doc = PdfDocument.open(pdf)) {
            int threads = 4;
            var ex = Executors.newFixedThreadPool(threads);
            try {
                List<Future<?>> futures = new ArrayList<>();
                for (int i = 0; i < threads; i++) {
                    int id = i;
                    futures.add(ex.submit(() -> {
                        for (int k = 0; k < 2; k++) {
                            assertTrue(doc.saveBytes().length > 0);
                        }
                        doc.save(tmp.resolve("parallel-" + id + ".pdf"));
                        return null;
                    }));
                }
                for (var f : futures) {
                    f.get(120, TimeUnit.SECONDS);
                }
            } finally {
                ex.shutdownNow();
            }
        }
        for (int i = 0; i < 4; i++) {
            Path out = tmp.resolve("parallel-" + i + ".pdf");
            assertTrue(Files.size(out) > 0);
            try (var doc = PdfDocument.open(out)) {
                assertEquals(3, doc.pageCount());
            }
        }
    }

    /**
     * Direct-binding {@code PdfPage} paths (text, rotation, boxes) do not go through
     * {@code JpdfiumLib}, but their handles are built by {@code Symbols.downcall}, which
     * wraps every downcall in the PDFium domain. Pin that: domain acquisitions are counted
     * unconditionally, so a call that enters the domain moves the counter. (This holds on
     * the base commit too; it guards against a future switch to unguarded handles.)
     */
    @Test
    @Timeout(60)
    void rawBindingPagePathsEnterTheDomain() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        try (var doc = PdfDocument.open(pdf); var page = doc.page(0)) {
            long before = PdfiumRuntime.stats().acquisitions();
            page.extractText();
            long afterText = PdfiumRuntime.stats().acquisitions();
            assertTrue(afterText > before,
                    "extractText must enter the Pdfium domain (acquisitions " + before + " -> " + afterText + ")");

            before = PdfiumRuntime.stats().acquisitions();
            page.rotation();
            long afterRotation = PdfiumRuntime.stats().acquisitions();
            assertTrue(afterRotation > before,
                    "rotation must enter the Pdfium domain (acquisitions " + before + " -> " + afterRotation + ")");

            before = PdfiumRuntime.stats().acquisitions();
            page.getCropBox();
            page.getMediaBox();
            long afterBoxes = PdfiumRuntime.stats().acquisitions();
            assertTrue(afterBoxes > before,
                    "page boxes must enter the Pdfium domain (acquisitions " + before + " -> " + afterBoxes + ")");
        }
    }

    /** (f) Interrupt during a native render does not abort it; the call completes. */
    @Test
    @Timeout(120)
    void interruptDuringRenderDoesNotAbortTheCall() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        try (var doc = PdfDocument.open(pdf); var page = doc.page(0)) {
            AtomicReference<String> outcome = new AtomicReference<>();
            Thread renderer = new Thread(() -> {
                try {
                    var r = page.renderAt(600);
                    outcome.set("completed:" + r.rgba().length);
                } catch (Throwable t) {
                    outcome.set("threw:" + t.getClass().getSimpleName());
                }
            }, "jp20-interrupt-render");
            renderer.start();
            Thread.sleep(100);
            renderer.interrupt();
            renderer.join(90_000);
            assertTrue(!renderer.isAlive(), "interrupted render must still terminate");
            assertNotNull(outcome.get(), "render thread produced no outcome");
            assertTrue(outcome.get().startsWith("completed:"),
                    "interrupt must not abort an active native render, got " + outcome.get());
        }
    }

    /**
     * (e) Killing a pool worker mid-job must fail the submit promptly (not after the
     * full job timeout), and the pool must replace the worker and keep serving.
     */
    @Test
    @Timeout(240)
    void poolKillMidJobFailsPromptlyAndRecovers() throws Exception {
        assumeFull();
        Path pdf = minimalPdf();
        Path renderDir = tmp.resolve("pool-render");
        try (var pool = PdfProcessPool.builder().size(1)
                .jobTimeout(Duration.ofSeconds(120))
                .startupTimeout(Duration.ofSeconds(60))
                .build()) {
            AtomicReference<Throwable> thrown = new AtomicReference<>();
            AtomicReference<Integer> rc = new AtomicReference<>();
            Thread submitter = new Thread(() -> {
                try {
                    rc.set(pool.submit(List.of("render", pdf.toString(), renderDir.toString(), "--dpi", "1200")));
                } catch (Throwable t) {
                    thrown.set(t);
                }
            }, "jp20-pool-submitter");
            submitter.setDaemon(true);
            submitter.start();

            Process worker = soleWorkerProcess(pool);
            assertNotNull(worker, "pool worker process not found");
            // Wait until the (long) render is genuinely in flight, then kill it.
            long killDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!worker.isAlive() && System.nanoTime() < killDeadline) {
                Thread.sleep(50);
            }
            assertTrue(worker.isAlive(), "worker should be running the long render");
            Thread.sleep(500);
            if (!worker.isAlive()) {
                fail("render finished before the kill; increase dpi so the job stays in flight");
            }
            long killAt = System.nanoTime();
            worker.destroyForcibly();
            worker.waitFor(10, TimeUnit.SECONDS);
            submitter.join(60_000);
            long failMs = (System.nanoTime() - killAt) / 1_000_000;
            assertTrue(!submitter.isAlive(), "submit must not block after the worker died");
            assertTrue(thrown.get() instanceof JPDFiumException,
                    "killed mid-job submit must throw JPDFiumException, got thrown="
                            + thrown.get() + " rc=" + rc.get());
            assertTrue(failMs < 30_000,
                    "submit took " + failMs + "ms to notice the dead worker (job timeout is 120s)");
            assertEquals(1, pool.size(), "pool must replace the killed worker");

            int ok = pool.submit(List.of("render", pdf.toString(),
                    tmp.resolve("pool-render-again").toString(), "--dpi", "72"));
            assertEquals(0, ok, "replacement worker must serve the next job");
        }
    }

    /** Reflectively extracts the sole worker {@link Process} (test-only introspection). */
    private static Process soleWorkerProcess(PdfProcessPool pool) throws Exception {
        Field workersField = PdfProcessPool.class.getDeclaredField("workers");
        workersField.setAccessible(true);
        List<?> workers = (List<?>) workersField.get(pool);
        if (workers.isEmpty()) {
            return null;
        }
        Object worker = workers.get(0);
        Field processField = worker.getClass().getDeclaredField("process");
        processField.setAccessible(true);
        return (Process) processField.get(worker);
    }
}
