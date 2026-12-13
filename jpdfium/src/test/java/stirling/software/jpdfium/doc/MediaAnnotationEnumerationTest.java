package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.model.Rect;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Sound/Movie/RichMedia annotations must enumerate safely (no crash)
 * with honest subtype reporting, while creation must fail honestly because
 * PDFium supports parsing them but not creating them
 * ({@code FPDFAnnot_IsSupportedSubtype}).
 *
 * <p>Fixtures are stdlib-synthesized under {@code pdfs/media-annot/}
 * (see its README for generation and the MuPDF cross-check).
 */
class MediaAnnotationEnumerationTest {

    @BeforeAll
    static void loadNative() {
        NativeLoader.ensureLoaded();
    }

    private static final List<AnnotationType> MEDIA =
            List.of(AnnotationType.SOUND, AnnotationType.MOVIE, AnnotationType.RICH_MEDIA);

    @Test
    void enumeratesAllMediaAnnotsWithHonestTypes() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        Path input = loadResource("/pdfs/media-annot/all-media.pdf");
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            var raw = page.rawHandleForRead();
            assertEquals(4, PdfAnnotations.count(raw));

            var list = PdfAnnotations.list(raw);
            assertEquals(
                    List.of(AnnotationType.TEXT, AnnotationType.SOUND,
                            AnnotationType.MOVIE, AnnotationType.RICH_MEDIA),
                    list.stream().map(Annotation::type).toList());
            assertEquals(18, list.get(1).type().code());
            assertEquals(19, list.get(2).type().code());
            assertEquals(26, list.get(3).type().code());
            assertEquals("sound-note", list.get(1).contents().orElseThrow());
            assertEquals("movie-note", list.get(2).contents().orElseThrow());
            assertEquals("richmedia-note", list.get(3).contents().orElseThrow());

            assertEquals(AnnotationType.MOVIE, PdfAnnotations.get(raw, 2).orElseThrow().type());
            assertEquals(
                    java.util.Map.of(AnnotationType.TEXT, 1, AnnotationType.SOUND, 1,
                            AnnotationType.MOVIE, 1, AnnotationType.RICH_MEDIA, 1),
                    DocInfo.analyze(doc).annotationCounts());
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void enumeratesBareMediaAnnotsWithoutSubtypeDicts() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        Path input = loadResource("/pdfs/media-annot/media-minimal.pdf");
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            var list = PdfAnnotations.list(page.rawHandleForRead());
            assertEquals(MEDIA, list.stream().map(Annotation::type).toList());
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void enumeratesNoRectMediaAnnotsWithZeroRect() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        Path input = loadResource("/pdfs/media-annot/media-norect.pdf");
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            var list = PdfAnnotations.list(page.rawHandleForRead());
            assertEquals(MEDIA, list.stream().map(Annotation::type).toList());
            for (var a : list) {
                assertTrue(a.rect().width() == 0f && a.rect().height() == 0f,
                        "expected zero rect for no-/Rect annot, got " + a.rect());
            }
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void mediaCreationFailsHonestlyInsteadOfCrashingOrSilentNull() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        Path input = loadResource("/pdfs/media-annot/all-media.pdf");
        try (PdfDocument doc = PdfDocument.open(input); PdfPage page = doc.page(0)) {
            for (AnnotationType type : MEDIA) {
                var ex = assertThrows(JPDFiumException.class,
                        () -> PdfAnnotations.create(page.rawHandle(), type, Rect.of(10, 10, 50, 50)),
                        "create " + type);
                assertTrue(ex.getMessage().contains("not supported"), ex.getMessage());
                assertTrue(ex.getMessage().contains(type.name()), ex.getMessage());
            }

            var builderEx = assertThrows(JPDFiumException.class, () ->
                    PdfAnnotationBuilder.on(page.rawHandle()).type(AnnotationType.MOVIE)
                            .rect(10, 10, 50, 50).contents("x").build());
            assertTrue(builderEx.getMessage().contains("not supported"), builderEx.getMessage());

            // Control: a PDFium-creatable type still creates (and nothing was added for media).
            assertTrue(PdfAnnotations.create(page.rawHandle(), AnnotationType.TEXT,
                    Rect.of(10, 10, 50, 50)) >= 0);
            assertEquals(5, PdfAnnotations.count(page.rawHandleForRead()));
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void fdfExportReportsMediaSubtypesXfdfReportsOnlySound() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        Path input = loadResource("/pdfs/media-annot/all-media.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            String fdf = new String(PdfAnnotationExchange.exportFdf(doc), StandardCharsets.UTF_8);
            assertTrue(fdf.contains("/Subtype /Sound"), fdf);
            assertTrue(fdf.contains("/Subtype /Movie"), fdf);
            assertTrue(fdf.contains("/Subtype /RichMedia"), fdf);

            // XFDF spec annots content model includes <sound> but not
            // movie/richmedia, so only sound is reportable in XFDF.
            String xfdf = PdfAnnotationExchange.exportXfdf(doc);
            assertTrue(xfdf.contains("<sound "), xfdf);
            assertFalse(xfdf.contains("<movie"), xfdf);
            assertFalse(xfdf.contains("<richmedia"), xfdf);
        } finally {
            Files.deleteIfExists(input);
        }
    }

    @Test
    void fdfImportReportsMediaSubtypesHonestly() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "requires real PDFium");
        Path input = loadResource("/pdfs/media-annot/all-media.pdf");
        try (PdfDocument doc = PdfDocument.open(input)) {
            String fdf = "%FDF-1.2\n1 0 obj\n<< /FDF << /Annots [\n"
                    + "<< /Type /Annot /Subtype /Sound /Page 0 /Rect [10 10 60 60] >>\n"
                    + "<< /Type /Annot /Subtype /Movie /Page 0 /Rect [10 10 60 60] >>\n"
                    + "<< /Type /Annot /Subtype /RichMedia /Page 0 /Rect [10 10 60 60] >>\n"
                    + "] >> >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n";
            var result = PdfAnnotationExchange.importFdf(doc,
                    fdf.getBytes(StandardCharsets.UTF_8));

            assertEquals(0, result.annotationsImported());
            assertEquals(3, result.warnings().size(), result.warnings().toString());
            String joined = String.join("\n", result.warnings());
            for (AnnotationType type : MEDIA) {
                assertTrue(joined.contains(type.name()), joined);
            }
            assertTrue(joined.contains("not supported"), joined);
            assertFalse(joined.contains("Unknown subtype"), joined);
        } finally {
            Files.deleteIfExists(input);
        }
    }

    private Path loadResource(String resourcePath) throws Exception {
        try (InputStream is = getClass().getResourceAsStream(resourcePath)) {
            assertNotNull(is, resourcePath + " not found in test resources");
            Path tmp = Files.createTempFile("media-annot-test-", ".pdf");
            Files.write(tmp, is.readAllBytes());
            return tmp;
        }
    }
}
