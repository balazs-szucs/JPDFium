package stirling.software.jpdfium;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.interactive.action.PDActionURI;
import org.apache.pdfbox.pdmodel.interactive.annotation.PDAnnotationLink;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.ActionType;
import stirling.software.jpdfium.doc.EmbedPdfAnnotations;
import stirling.software.jpdfium.panama.EmbedPdfAnnotationBindings;
import stirling.software.jpdfium.doc.PdfLink;
import stirling.software.jpdfium.doc.PdfLinks;
import stirling.software.jpdfium.doc.PdfWebLinks;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Controls for the {@link PdfPage#links()} enumeration cache: repeat
 * enumeration must be identical to a fresh native marshal, every
 * link-affecting mutating API must invalidate the cache (including mutations
 * made through a raw page segment retained in a local variable), and caller
 * mutation of a returned list must not poison later calls. No wall-clock
 * assertions: cache hits are proven by element instance identity (a fresh
 * native marshal creates new {@link PdfLink} records) and invalidation by
 * refill identity.
 */
class LinkEnumerationCacheTest {

    private static final int LINKS = 240;

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    @Test
    void repeatEnumerationMatchesFreshMarshal() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthLinks(LINKS)); PdfPage page = doc.page(0)) {
            List<PdfLink> first = page.links();
            List<PdfLink> second = page.links();
            List<PdfLink> direct = PdfLinks.list(page.rawDocHandleForRead(), page.rawHandleForRead());

            assertEquals(LINKS, first.size());
            assertEquals(Optional.of("https://example.com/link-0"), first.get(0).uri());
            assertEquals(Optional.of("https://example.com/link-" + (LINKS - 1)),
                    first.get(LINKS - 1).uri());
            assertEquals(ActionType.URI, first.get(0).actionType());
            assertTrue(first.get(0).isExternal());
            assertEquals(first, second, "repeat enumeration must be identical");
            assertEquals(first, direct, "cached enumeration must match a fresh native marshal");
            for (int i = 0; i < 50; i++) {
                assertEquals(first, page.links(), "repeat enumeration " + i);
            }
            // Same immutable elements: a fresh native marshal would create new records.
            assertSame(first.get(0), page.links().get(0),
                    "repeat enumeration without a mutation must be a cache hit");
            assertSame(first.get(LINKS - 1), page.links().get(LINKS - 1));
            // Defensive copy: the returned list instance itself is never the stored cache.
            assertNotSame(first, second, "each call must return a defensive copy");
        }
    }

    @Test
    void callerMutationCannotPoisonCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthLinks(LINKS)); PdfPage page = doc.page(0)) {
            List<PdfLink> cached = page.links();

            assertThrows(UnsupportedOperationException.class, () -> cached.add(cached.get(0)));
            assertThrows(UnsupportedOperationException.class, () -> cached.remove(0));
            assertThrows(UnsupportedOperationException.class, cached::clear);

            List<PdfLink> again = page.links();
            assertEquals(LINKS, again.size());
            assertEquals(cached, again);
            assertSame(cached.get(0), again.get(0),
                    "failed caller mutation must not disturb the cached enumeration");
        }
    }

    @Test
    void addLinkViaRetainedSegmentInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthLinks(LINKS)); PdfPage page = doc.page(0)) {
            // Segment obtained BEFORE the cache is filled and retained across
            // the mutation: no new rawHandle() call and no PdfPage mutator, so
            // only the link mutation epoch (and the annot count) can detect
            // this addition.
            MemorySegment retained = page.rawHandle();
            List<PdfLink> before = page.links();
            assertEquals(LINKS, before.size());

            int addedIndex = PdfWebLinks.addLink(retained, new Rect(400, 700, 80, 12),
                    "https://example.com/added");
            assertTrue(addedIndex >= 0, "addLink must succeed on the real bridge");

            List<PdfLink> after = page.links();
            assertEquals(LINKS + 1, after.size());
            assertTrue(after.stream().anyMatch(link ->
                            link.uri().equals(Optional.of("https://example.com/added"))),
                    "added link must appear in the next enumeration");
            assertEquals(after, PdfLinks.list(page.rawDocHandleForRead(), page.rawHandleForRead()));
            assertNotSame(before.get(0), after.get(0),
                    "add must refill the cache, not serve the stale elements");
        }
    }

    @Test
    void removeAllLinksViaRetainedSegmentInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthLinks(LINKS)); PdfPage page = doc.page(0)) {
            MemorySegment retained = page.rawHandle();
            assertEquals(LINKS, page.links().size());

            int removed = PdfWebLinks.removeAllLinks(retained);
            assertEquals(LINKS, removed);

            List<PdfLink> after = page.links();
            assertEquals(0, after.size());
            assertEquals(after, PdfLinks.list(page.rawDocHandleForRead(), page.rawHandleForRead()));
        }
    }

    @Test
    void setRectViaRetainedSegmentInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        assumeTrue(EmbedPdfAnnotationBindings.EPDFAnnot_SetRect != null,
                "needs EPDFAnnot_SetRect in this native build");
        try (PdfDocument doc = PdfDocument.open(synthLinks(LINKS)); PdfPage page = doc.page(0)) {
            // In-place rect move: annotation count and document generation are
            // unchanged by this segment call, so only the link mutation epoch
            // can detect it.
            MemorySegment retained = page.rawHandle();
            List<PdfLink> before = page.links();
            Rect original = before.get(0).rect();

            EmbedPdfAnnotations.setRect(retained, 0, 300f, 600f, 360f, 630f);

            List<PdfLink> after = page.links();
            assertEquals(LINKS, after.size());
            assertNotSame(before.get(0), after.get(0),
                    "retained-segment rect move must refill the cache");
            assertEquals(new Rect(300f, 600f, 60f, 30f), after.get(0).rect());
            assertTrue(!original.equals(after.get(0).rect()),
                    "moved link rect must differ from the cached original");
            assertEquals(after, PdfLinks.list(page.rawDocHandleForRead(), page.rawHandleForRead()));
        }
    }

    @Test
    void pageMutatorInvalidatesCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthLinks(LINKS)); PdfPage page = doc.page(0)) {
            List<PdfLink> before = page.links();

            // Adding a REDACT annotation does not add a link, but it mutates
            // the page's annotations: the next enumeration must be refilled
            // from native state rather than serving the stale elements.
            page.markRedactRegion(new Rect(300, 300, 30, 20), 0xFFFF0000);

            List<PdfLink> after = page.links();
            assertEquals(LINKS, after.size());
            assertEquals(before, after, "a REDACT mark does not change the links");
            assertNotSame(before.get(0), after.get(0), "PdfPage mutator must refill the cache");
            assertEquals(after, PdfLinks.list(page.rawDocHandleForRead(), page.rawHandleForRead()));
        }
    }

    @Test
    void closedPageDoesNotServeCache() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs the real PDFium bridge");
        try (PdfDocument doc = PdfDocument.open(synthLinks(LINKS))) {
            PdfPage page = doc.page(0);
            assertEquals(LINKS, page.links().size());
            page.close();
            assertThrows(IllegalStateException.class, page::links,
                    "a closed page must not hand back the cached enumeration");
        }
    }

    /**
     * Builds an in-code synthetic document carrying {@code n} URI link
     * annotations with URIs {@code https://example.com/link-<i>}, written by
     * PDFBox independently of the code under test.
     */
    private static byte[] synthLinks(int n) throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            for (int i = 0; i < n; i++) {
                float x = 36 + (i % 40) * 12;
                float y = 36 + (i / 40) * 14;
                PDAnnotationLink link = new PDAnnotationLink();
                link.setRectangle(new PDRectangle(x, y, 10, 10));
                PDActionURI action = new PDActionURI();
                action.setURI("https://example.com/link-" + i);
                link.setAction(action);
                page.getAnnotations().add(link);
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
