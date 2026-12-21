package stirling.software.jpdfium;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.net.URL;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.FlattenMode;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * jrel05: raw-segment page operations racing {@code close()} or a structural
 * rebuild must end in a typed exception, never a native crash. The cached
 * {@code FPDF_PAGE} segment is freed by {@code page.close()} and by the
 * rebuild inside full flatten; operations that used it without holding the
 * page monitor or validating the bridge handle under the domain admission
 * dereferenced freed memory (probe: SIGSEGV in FPDF_GetPageWidth /
 * CPDF_LayerDocument::FromDocument).
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfPageCloseRaceTest {

    private static URL minimalPdf() throws Exception {
        URL url = PdfPageCloseRaceTest.class.getResource("/pdfs/general/minimal.pdf");
        assertNotNull(url, "minimal.pdf test resource missing");
        return url;
    }

    private static void assumeFull() {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium native library");
    }

    private static byte[] pdfBytes() throws Exception {
        try (var in = minimalPdf().openStream()) {
            return in.readAllBytes();
        }
    }

    private static void awaitSuccesses(AtomicInteger successes, int target) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (successes.get() < target && System.nanoTime() < deadline) {
            Thread.onSpinWait();
        }
    }

    private static void assertTypedTerminal(Throwable t, String what) {
        assertNotNull(t, what + " must end with a typed failure");
        assertTrue(
                t instanceof IllegalStateException || t instanceof JPDFiumException,
                what + " must fail typed (IllegalStateException/JPDFiumException), got " + t);
    }

    /** page.close() racing renderInto(): the pre-fix probe crashed the JVM. */
    @Test
    @Timeout(180)
    void closeDuringRenderIntoEndsTyped() throws Exception {
        assumeFull();
        byte[] src = pdfBytes();
        for (int trial = 0; trial < 40; trial++) {
            var doc = PdfDocument.open(src.clone());
            var page = doc.page(0);
            var sz = page.size();
            int w = Math.max(1, (int) sz.width());
            int h = Math.max(1, (int) sz.height());
            try (Arena arena = Arena.ofShared()) {
                MemorySegment seg = arena.allocate(ValueLayout.JAVA_BYTE, (long) w * h * 4);
                AtomicInteger ok = new AtomicInteger();
                AtomicReference<Throwable> terminal = new AtomicReference<>();
                Thread renderer = new Thread(() -> {
                    try {
                        while (true) {
                            page.renderInto(seg, w, h, 0);
                            ok.incrementAndGet();
                        }
                    } catch (Throwable t) {
                        terminal.set(t);
                    }
                }, "jrel05-renderinto-race");
                renderer.setDaemon(true);
                renderer.start();
                awaitSuccesses(ok, trial % 4);
                page.close();
                renderer.join(30_000);
                assertTrue(!renderer.isAlive(), "renderInto thread must terminate after page close");
                assertTypedTerminal(terminal.get(), "renderInto racing page close");
            }
            doc.close();
        }
    }

    /** page.close() racing the multi-leaf extractText() compound. */
    @Test
    @Timeout(180)
    void closeDuringExtractTextEndsTyped() throws Exception {
        assumeFull();
        byte[] src = pdfBytes();
        String baseline;
        try (var doc = PdfDocument.open(src.clone()); var page = doc.page(0)) {
            baseline = page.extractText();
        }
        for (int trial = 0; trial < 60; trial++) {
            var doc = PdfDocument.open(src.clone());
            var page = doc.page(0);
            AtomicInteger ok = new AtomicInteger();
            AtomicReference<Throwable> terminal = new AtomicReference<>();
            AtomicInteger wrongText = new AtomicInteger();
            Thread extractor = new Thread(() -> {
                try {
                    while (true) {
                        if (!page.extractText().equals(baseline)) {
                            wrongText.incrementAndGet();
                        }
                        ok.incrementAndGet();
                    }
                } catch (Throwable t) {
                    terminal.set(t);
                }
            }, "jrel05-extract-race");
            extractor.setDaemon(true);
            extractor.start();
            awaitSuccesses(ok, new int[] {0, 1, 3, 10}[trial % 4]);
            page.close();
            extractor.join(30_000);
            assertTrue(!extractor.isAlive(), "extractText thread must terminate after page close");
            assertEquals(0, wrongText.get(), "extractText returned wrong text during close race");
            assertTypedTerminal(terminal.get(), "extractText racing page close");
            doc.close();
        }
    }

    /** Full flatten (structural rebuild) racing continued page use. */
    @Test
    @Timeout(180)
    void flattenDuringPageUseEndsTyped() throws Exception {
        assumeFull();
        byte[] src = pdfBytes();
        for (int trial = 0; trial < 6; trial++) {
            var doc = PdfDocument.open(src.clone());
            var page = doc.page(0);
            AtomicInteger ok = new AtomicInteger();
            AtomicReference<Throwable> terminal = new AtomicReference<>();
            Thread user = new Thread(() -> {
                try {
                    while (true) {
                        page.extractText();
                        page.renderAt(72);
                        ok.incrementAndGet();
                    }
                } catch (Throwable t) {
                    terminal.set(t);
                }
            }, "jrel05-flatten-race");
            user.setDaemon(true);
            user.start();
            awaitSuccesses(ok, 3);
            doc.flatten(FlattenMode.FULL, 72);
            user.join(30_000);
            assertTrue(!user.isAlive(), "page user must terminate after flatten invalidates the page");
            assertTypedTerminal(terminal.get(), "page use racing full flatten");
            page.close();
            doc.close();
        }
    }

    /** Operations on an open page fail with IllegalStateException once its owning document closes. */
    @Test
    void pageOperationsFailAfterOwnerDocumentClosed() throws Exception {
        assumeFull();
        var doc = PdfDocument.open(pdfBytes());
        var page = doc.page(0);
        doc.close();
        try {
            assertTypedTerminal(
                    org.junit.jupiter.api.Assertions.assertThrows(
                            IllegalStateException.class, page::extractText),
                    "extractText after doc close");
            assertTypedTerminal(
                    org.junit.jupiter.api.Assertions.assertThrows(
                            IllegalStateException.class, page::annotations),
                    "annotations after doc close");
            assertTypedTerminal(
                    org.junit.jupiter.api.Assertions.assertThrows(
                            IllegalStateException.class, page::boxes),
                    "boxes after doc close");
        } finally {
            page.close();
        }
    }
}
