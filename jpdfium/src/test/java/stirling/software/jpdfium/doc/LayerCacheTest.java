package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * {@link PdfLayers#list(PdfDocument)} serves a per-document cached snapshot.
 * These tests pin repeat-enumeration equality, caller-mutation defence, and
 * invalidation by the visibility setters, structural layer edits, generic
 * content edits and close. No wall-clock assertions: cache reuse is observed
 * by instance identity.
 */
class LayerCacheTest {

    @BeforeAll
    static void init() {
        NativeLoader.ensureLoaded();
        assumeTrue(NativeRuntime.isFull(), "layer cache tests need real PDFium");
    }

    @Test
    void repeatedEnumerationIsIdenticalAndCached() throws Exception {
        Path input = loadResource();
        try (PdfDocument doc = PdfDocument.open(input)) {
            for (int i = 0; i < 200; i++) {
                PdfLayers.createLayer(doc, "Layer" + i, i % 3 != 0);
            }
            for (int i = 0; i < 10; i++) {
                PdfLayers.addObjectToLayer(doc, "Layer" + i, 0, i);
            }

            List<PdfLayers.Layer> first = PdfLayers.list(doc);
            assertEquals(200, first.size());
            assertEquals(new PdfLayers.Layer("Layer0", false, false, 2), first.get(0));
            assertEquals(new PdfLayers.Layer("Layer1", true, false, 2), first.get(1));
            assertEquals(new PdfLayers.Layer("Layer3", false, false, 2), first.get(3));
            assertEquals(1, first.get(199).objectCount());
            assertEquals(first.get(1), PdfLayers.find(doc, "Layer1").orElseThrow());

            for (int i = 0; i < 50; i++) {
                assertEquals(first, PdfLayers.list(doc), "repeat enumeration " + i);
            }
            assertSame(first, PdfLayers.list(doc),
                    "unchanged document must serve the cached snapshot");
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void visibilitySettersInvalidateCachedVisibility() throws Exception {
        Path input = loadResource();
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfLayers.createLayer(doc, "Alpha", true);
            PdfLayers.createLayer(doc, "Beta", true);

            List<PdfLayers.Layer> first = PdfLayers.list(doc);
            assertTrue(PdfLayers.find(doc, "Alpha").orElseThrow().visible());
            assertSame(first, PdfLayers.list(doc));

            PdfLayers.setVisible(doc, "Alpha", false);
            List<PdfLayers.Layer> hidden = PdfLayers.list(doc);
            assertNotSame(first, hidden, "setVisible must drop the cached snapshot");
            assertFalse(PdfLayers.find(doc, "Alpha").orElseThrow().visible(),
                    "cached visibility must not go stale after setVisible(false)");
            assertTrue(PdfLayers.find(doc, "Beta").orElseThrow().visible());
            assertSame(hidden, PdfLayers.list(doc));

            PdfLayers.setVisible(doc, "Alpha", true);
            assertTrue(PdfLayers.find(doc, "Alpha").orElseThrow().visible(),
                    "cached visibility must not go stale after setVisible(true)");

            PdfLayers.setAllVisible(doc, false);
            assertFalse(PdfLayers.find(doc, "Alpha").orElseThrow().visible());
            assertFalse(PdfLayers.find(doc, "Beta").orElseThrow().visible());
            PdfLayers.setAllVisible(doc, true);
            assertTrue(PdfLayers.find(doc, "Beta").orElseThrow().visible());
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void createAddAndDeleteInvalidateCache() throws Exception {
        Path input = loadResource();
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfLayers.createLayer(doc, "Alpha", true);
            List<PdfLayers.Layer> first = PdfLayers.list(doc);
            assertEquals(1, first.size());
            assertSame(first, PdfLayers.list(doc));

            PdfLayers.createLayer(doc, "Beta", false);
            List<PdfLayers.Layer> afterCreate = PdfLayers.list(doc);
            assertNotSame(first, afterCreate, "createLayer must drop the cached snapshot");
            assertEquals(2, afterCreate.size());
            assertFalse(PdfLayers.find(doc, "Beta").orElseThrow().visible());

            PdfLayers.addObjectToLayer(doc, "Alpha", 0, 7);
            assertEquals(2, PdfLayers.find(doc, "Alpha").orElseThrow().objectCount(),
                    "addObjectToLayer must be visible in the next enumeration");

            assertEquals(2, PdfLayers.deleteLayer(doc, "Alpha"),
                    "definition marker plus the added object marker");
            assertTrue(PdfLayers.find(doc, "Alpha").isEmpty(),
                    "deleteLayer must be visible in the next enumeration");
            assertEquals(List.of("Beta"),
                    PdfLayers.list(doc).stream().map(PdfLayers.Layer::name).toList());

            // Ghost edits are no-ops: they neither throw nor change the enumeration.
            List<PdfLayers.Layer> beforeGhost = PdfLayers.list(doc);
            PdfLayers.setVisible(doc, "Ghost", false);
            assertEquals(0, PdfLayers.deleteLayer(doc, "Ghost"));
            assertEquals(beforeGhost, PdfLayers.list(doc));
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void flattenInvalidatesCache() throws Exception {
        Path input = loadResource();
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfLayers.createLayer(doc, "Alpha", true);
            List<PdfLayers.Layer> first = PdfLayers.list(doc);
            assertEquals(1, first.size());
            assertSame(first, PdfLayers.list(doc));

            PdfLayers.flattenAllLayers(doc);
            List<PdfLayers.Layer> after = PdfLayers.list(doc);
            assertNotSame(first, after, "flatten must drop the cached snapshot");
            assertTrue(after.isEmpty(), "flattened markers must not be served from cache");
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void callerMutationCannotPoisonCache() throws Exception {
        Path input = loadResource();
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfLayers.createLayer(doc, "Alpha", true);
            List<PdfLayers.Layer> first = PdfLayers.list(doc);

            assertThrows(UnsupportedOperationException.class,
                    () -> first.add(new PdfLayers.Layer("X", true, false, 0)));
            assertThrows(UnsupportedOperationException.class, () -> first.remove(0));

            assertSame(first, PdfLayers.list(doc));
            assertEquals(1, PdfLayers.list(doc).size());
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void genericContentEditAndHandleRefreshInvalidateCache() throws Exception {
        Path input = loadResource();
        try (PdfDocument doc = PdfDocument.open(input)) {
            PdfLayers.createLayer(doc, "Alpha", true);
            List<PdfLayers.Layer> first = PdfLayers.list(doc);
            assertSame(first, PdfLayers.list(doc));

            doc.setMetadata("Title", "Changed");
            List<PdfLayers.Layer> afterEdit = PdfLayers.list(doc);
            assertNotSame(first, afterEdit, "content edit must drop the cached snapshot");
            assertEquals(first, afterEdit, "metadata edit does not change the layers");
            assertSame(afterEdit, PdfLayers.list(doc));

            doc.refreshRawHandle();
            List<PdfLayers.Layer> afterRefresh = PdfLayers.list(doc);
            assertNotSame(afterEdit, afterRefresh, "handle refresh must drop the snapshot");
            assertEquals(first, afterRefresh);
            assertSame(afterRefresh, PdfLayers.list(doc));
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void closedDocumentRejectsList() throws Exception {
        Path input = loadResource();
        PdfDocument doc = PdfDocument.open(input);
        try {
            PdfLayers.createLayer(doc, "Alpha", true);
            assertEquals(1, PdfLayers.list(doc).size());
            doc.close();
            assertThrows(IllegalStateException.class, () -> PdfLayers.list(doc));
            assertThrows(IllegalStateException.class, () -> PdfLayers.find(doc, "Alpha"));
        } finally {
            Files.deleteIfExists(input);
        }
    }

    private Path loadResource() throws Exception {
        try (InputStream is = getClass().getResourceAsStream("/pdfs/general/minimal.pdf")) {
            assertNotNull(is, "minimal.pdf not found in test resources");
            Path tmp = Files.createTempFile("layer-cache-test-", ".pdf");
            Files.write(tmp, is.readAllBytes());
            return tmp;
        }
    }
}
