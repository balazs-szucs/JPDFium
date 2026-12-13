package stirling.software.jpdfium;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import stirling.software.jpdfium.doc.Annotation;
import stirling.software.jpdfium.doc.AnnotationType;
import stirling.software.jpdfium.doc.PdfAnnotationBuilder;
import stirling.software.jpdfium.doc.PdfAnnotations;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Controls for the {@link PdfPage#annotations()} enumeration cache: repeat
 * enumeration must be identical to a fresh native marshal, every annotation
 * mutating API must invalidate the cache (including mutations made through a
 * raw page segment retained in a local variable), and caller mutation of a
 * returned list must not poison later calls. No wall-clock assertions: cache
 * hits are proven by instance identity and invalidation by refill identity.
 */
class AnnotationEnumerationCacheTest {

    private static final int ANNOTS = 24;

    @TempDir
    Path dir;

    private static final AtomicInteger COUNTER = new AtomicInteger();

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    @Test
    void repeatEnumerationMatchesFreshMarshal() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = synthDoc(ANNOTS); PdfPage page = doc.page(0)) {
            List<Annotation> first = page.annotations();
            List<Annotation> second = page.annotations();
            List<Annotation> direct = PdfAnnotations.list(page.rawHandleForRead());

            assertEquals(ANNOTS, first.size());
            assertEquals(Optional.of("note-0"), first.get(0).contents());
            assertEquals(Optional.of("note-" + (ANNOTS - 1)), first.get(ANNOTS - 1).contents());
            assertEquals(first, second, "repeat enumeration must be identical");
            assertEquals(first, direct, "cached enumeration must match a fresh native marshal");
            assertSame(first, second, "repeat enumeration without a mutation must be a cache hit");
        }
    }

    @Test
    void callerMutationCannotPoisonCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = synthDoc(ANNOTS); PdfPage page = doc.page(0)) {
            List<Annotation> cached = page.annotations();

            assertThrows(UnsupportedOperationException.class, () -> cached.add(cached.get(0)));
            assertThrows(UnsupportedOperationException.class, () -> cached.remove(0));
            assertThrows(UnsupportedOperationException.class, cached::clear);

            List<Annotation> again = page.annotations();
            assertEquals(ANNOTS, again.size());
            assertEquals(cached, again);
        }
    }

    @Test
    void addAnnotationInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = synthDoc(ANNOTS); PdfPage page = doc.page(0)) {
            List<Annotation> before = page.annotations();
            assertEquals(ANNOTS, before.size());

            PdfAnnotationBuilder.on(page.rawHandle())
                    .type(AnnotationType.SQUARE)
                    .rect(200, 200, 40, 40)
                    .contents("added")
                    .build();

            List<Annotation> after = page.annotations();
            assertNotSame(before, after, "add must refill the cache, not serve the stale list");
            assertEquals(ANNOTS + 1, after.size());
            assertTrue(after.stream().anyMatch(a -> a.contents().equals(Optional.of("added"))),
                    "added annotation must appear in the next enumeration");
            assertEquals(after, PdfAnnotations.list(page.rawHandleForRead()));
        }
    }

    @Test
    void retainedSegmentUpdateInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = synthDoc(ANNOTS); PdfPage page = doc.page(0)) {
            // Segment obtained BEFORE the cache is filled and retained across
            // the mutation: no new rawHandle() call, no PdfPage mutator, so
            // only the annotation mutation epoch can detect this update.
            MemorySegment retained = page.rawHandle();
            List<Annotation> before = page.annotations();
            assertEquals(Optional.of("note-0"), before.get(0).contents());

            PdfAnnotations.setContents(retained, 0, "updated");
            PdfAnnotations.setFlags(retained, 0, 0x06);

            List<Annotation> after = page.annotations();
            assertNotSame(before, after, "retained-segment update must refill the cache");
            assertEquals(ANNOTS, after.size());
            assertEquals(Optional.of("updated"), after.get(0).contents());
            assertEquals(0x06, after.get(0).flags());
            assertEquals(Optional.of("note-1"), after.get(1).contents());
        }
    }

    @Test
    void retainedSegmentRemoveInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = synthDoc(ANNOTS); PdfPage page = doc.page(0)) {
            MemorySegment retained = page.rawHandle();
            assertEquals(ANNOTS, page.annotations().size());

            assertTrue(PdfAnnotations.remove(retained, ANNOTS - 1));

            List<Annotation> after = page.annotations();
            assertEquals(ANNOTS - 1, after.size());
            assertEquals(Optional.of("note-" + (ANNOTS - 2)), after.get(ANNOTS - 2).contents());
        }
    }

    @Test
    void pageMutatorInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = synthDoc(ANNOTS); PdfPage page = doc.page(0)) {
            List<Annotation> before = page.annotations();

            int redactIndex = page.markRedactRegion(new Rect(300, 300, 30, 20), 0xFFFF0000);

            List<Annotation> after = page.annotations();
            assertNotSame(before, after, "PdfPage mutator must refill the cache");
            assertEquals(ANNOTS + 1, after.size());
            assertEquals(AnnotationType.REDACT, after.get(redactIndex).type(),
                    "the marked REDACT annotation must appear at its index");
        }
    }

    @Test
    void closedPageDoesNotServeCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = synthDoc(ANNOTS)) {
            PdfPage page = doc.page(0);
            assertEquals(ANNOTS, page.annotations().size());
            page.close();
            assertThrows(IllegalStateException.class, page::annotations,
                    "a closed page must not hand back the cached enumeration");
        }
    }

    /**
     * Builds an in-code synthetic document: a copy of {@code minimal.pdf}
     * carrying {@code n} TEXT annotations with contents {@code note-<i>}.
     */
    private PdfDocument synthDoc(int n) throws IOException {
        Path input = dir.resolve("synth-" + COUNTER.incrementAndGet() + ".pdf");
        try (InputStream is = getClass().getResourceAsStream("/pdfs/general/minimal.pdf")) {
            assertNotNull(is, "minimal.pdf not found in test resources");
            Files.write(input, is.readAllBytes());
        }
        PdfDocument doc = PdfDocument.open(input);
        try (PdfPage page = doc.page(0)) {
            MemorySegment seg = page.rawHandle();
            for (int i = 0; i < n; i++) {
                int idx = PdfAnnotations.create(seg, AnnotationType.TEXT,
                        new Rect(10 + i, 10, 8, 12));
                PdfAnnotations.setContents(seg, idx, "note-" + i);
            }
        }
        return doc;
    }
}
