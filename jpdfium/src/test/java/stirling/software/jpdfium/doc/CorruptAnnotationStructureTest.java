package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.NativeLoader;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SX08: annotation/widget structural corruption classes. Each fixture is a
 * minimal synthetic PDF whose page body text is "HelloBody"; assertions pin
 * graceful outcomes (no hang/crash, no garbage leaking into the annotation
 * API) rather than pixel equality.
 */
class CorruptAnnotationStructureTest {

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    @Test
    void controlListsRealAnnotation() throws Exception {
        List<Annotation> annots = annotationsOf("v00-control.pdf");
        assertEquals(1, annots.size());
        assertEquals(AnnotationType.TEXT, annots.get(0).type());
        assertEquals("note", annots.get(0).contents().orElse(null));
    }

    @Test
    void annotsArrayPageReferenceIsNotReportedAsAnnotation() throws Exception {
        // /Annots [3 0 R 6 0 R] where 3 0 R is the page dict itself. The page
        // dict has no /Subtype, so it must not surface as an UNKNOWN
        // annotation whose /Contents reads back raw content-stream bytes.
        Path file = fixture("v02-annots-page-ref.pdf");
        try (PdfDocument doc = PdfDocument.open(file)) {
            try (PdfPage page = doc.page(0)) {
                List<Annotation> annots = page.annotations();
                assertEquals(1, annots.size(), "page-dict entry must be skipped");
                assertEquals(AnnotationType.TEXT, annots.get(0).type());
                assertEquals("real", annots.get(0).contents().orElse(null));
                assertEquals(1, annots.get(0).index(), "native index preserved");
                assertTrue(page.extractText().contains("HelloBody"));
            }
        }
    }

    @Test
    void invertedRectIsNormalizedToNonNegativeSize() throws Exception {
        List<Annotation> annots = annotationsOf("v06-rect-inverted.pdf");
        assertEquals(1, annots.size());
        assertEquals(100f, annots.get(0).rect().x(), 0.001f);
        assertEquals(600f, annots.get(0).rect().y(), 0.001f);
        assertEquals(200f, annots.get(0).rect().width(), 0.001f);
        assertEquals(100f, annots.get(0).rect().height(), 0.001f);
    }

    @Test
    void structuralCyclesAndOrphansStillExtractAndList() throws Exception {
        // AP/N self-reference, widget Parent cycle, Kids self-loop, Popup
        // without Parent, FreeText with invalid DA color, AP stream without
        // Resources: none may hang, crash, or lose the page body text.
        for (String name : new String[]{
                "v01-ap-cycle.pdf", "v03-widget-parent-cycle.pdf", "v04-kids-loop.pdf",
                "v05-freetext-da-badcolor.pdf", "v07-popup-no-parent.pdf", "v08-ap-nores-tf.pdf"}) {
            Path file = fixture(name);
            try (PdfDocument doc = PdfDocument.open(file)) {
                try (PdfPage page = doc.page(0)) {
                    assertEquals(1, page.annotations().size(), name);
                    assertTrue(page.extractText().contains("HelloBody"), name);
                    assertNotNull(page.renderImage(72), name);
                }
            }
        }
    }

    private static List<Annotation> annotationsOf(String name) throws Exception {
        try (PdfDocument doc = PdfDocument.open(fixture(name))) {
            try (PdfPage page = doc.page(0)) {
                return page.annotations();
            }
        }
    }

    private static Path fixture(String name) throws Exception {
        try (InputStream is = CorruptAnnotationStructureTest.class
                .getResourceAsStream("/pdfs/sx08/" + name)) {
            assertNotNull(is, name + " test resource missing");
            Path tmp = Files.createTempFile("sx08-", ".pdf");
            Files.write(tmp, is.readAllBytes());
            return tmp;
        }
    }
}
