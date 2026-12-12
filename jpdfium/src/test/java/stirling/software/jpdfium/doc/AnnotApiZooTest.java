package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.panama.NativeLoader;
import stirling.software.jpdfium.panama.NativeRuntime;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class AnnotApiZooTest {

    static final String[] SUBTYPES = {"Text", "Link", "FreeText", "Line", "Square", "Circle",
            "Polygon", "PolyLine", "Highlight", "Underline", "Squiggly", "StrikeOut", "Stamp",
            "Caret", "Ink", "Popup", "FileAttachment", "Sound", "Movie", "Widget", "Screen",
            "PrinterMark", "TrapNet", "Watermark", "3D", "Redact", "Projection", "RichMedia", "XFAWidget"};

    static final Set<String> AP_SUBTYPES = Set.of(
            "Square", "Stamp", "Text", "FreeText", "Projection", "RichMedia", "Screen", "Circle");

    @BeforeAll
    static void loadNative() { NativeLoader.ensureLoaded(); }

    static Path zoo() {
        String p = System.getProperty("jpdfium.test.annotzoo");
        List<Path> cands = new ArrayList<>();
        if (p != null) cands.add(Path.of(p));
        for (Path c = Path.of(System.getProperty("user.dir")).toAbsolutePath(); c != null; c = c.getParent()) {
            cands.add(c.resolve("subagents/jp20-annotapi/zoo.pdf"));
        }
        for (Path c : cands) if (Files.exists(c)) return c;
        return null;
    }

    private static AnnotationType expectedType(String sub) {
        return switch (sub) {
            case "Projection" -> AnnotationType.UNKNOWN;
            case "3D" -> AnnotationType.THREE_D;
            case "FileAttachment" -> AnnotationType.FILE_ATTACHMENT;
            case "PrinterMark" -> AnnotationType.PRINTER_MARK;
            case "TrapNet" -> AnnotationType.TRAP_NET;
            case "RichMedia" -> AnnotationType.RICH_MEDIA;
            case "XFAWidget" -> AnnotationType.XFA_WIDGET;
            case "PolyLine" -> AnnotationType.POLYLINE;
            case "FreeText" -> AnnotationType.FREETEXT;
            default -> AnnotationType.valueOf(sub.toUpperCase(java.util.Locale.ROOT).replaceAll("^TEXT$", "TEXT"));
        };
    }

    @Test
    void zooCoverage() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real natives");
        Path zoo = zoo();
        assumeTrue(zoo != null, "zoo.pdf not found (set -Djpdfium.test.annotzoo)");

        try (PdfDocument doc = PdfDocument.open(zoo)) {
            Map<String, Annotation> byContents = new TreeMap<>();
            Map<String, Integer> indexByContents = new TreeMap<>();
            for (int pg = 0; pg < doc.pageCount(); pg++) {
                try (PdfPage page = doc.page(pg)) {
                    for (Annotation a : PdfAnnotations.list(page.rawHandleForRead())) {
                        a.contents().ifPresent(c -> {
                            byContents.put(c, a);
                            indexByContents.put(c, a.index());
                        });
                    }
                }
            }
            assertEquals(SUBTYPES.length, byContents.size(), "every zoo annotation must list with its Contents");

            for (int i = 0; i < SUBTYPES.length; i++) {
                String sub = SUBTYPES[i];
                Annotation a = byContents.get("contents-" + sub);
                assertNotNull(a, sub + " not listed");
                assertEquals(expectedType(sub), a.type(), sub + " subtype");
                float ex = 36 + (i % 4) * 140;
                float ey = sub.equals("XFAWidget") ? 700 : 700 - (i / 4) * 90;
                assertEquals(ex, a.rect().x(), 0.01f, sub + " rect.x");
                assertEquals(ey, a.rect().y(), 0.01f, sub + " rect.y");
                assertEquals(50f, a.rect().width(), 0.01f, sub + " rect.w");
                assertEquals(25f, a.rect().height(), 0.01f, sub + " rect.h");
                assertEquals(4, a.flags(), sub + " flags");
                assertEquals(sub.equals("Widget") ? "field1" : "author-" + sub, a.title().orElse("<missing>"), sub + " title");
                assertEquals("D:20260101120000Z", a.modDate().orElse("<missing>"), sub + " modDate");
                assertEquals("subj-" + sub, a.subject().orElse("<missing>"), sub + " subject");
                assertEquals("nm-" + sub, a.name().orElse("<missing>"), sub + " name");
                int[] col = a.color().orElseThrow(() -> new AssertionError(sub + " color missing"));
                assertArrayEquals(new int[] {(int) (i / 100.0 * 255), 127, 63}, col, sub + " color");
                float[] border = a.border().orElseThrow(() -> new AssertionError(sub + " border missing"));
                assertEquals(sub.equals("Link") ? 1f : 2f, border[2], 0.01f, sub + " border width");
                assertEquals(0.5f, a.opacity().orElseThrow(() -> new AssertionError(sub + " opacity missing")),
                        0.01f, sub + " opacity");
                assertEquals(AP_SUBTYPES.contains(sub), a.hasAppearance(), sub + " hasAppearance");
                assertEquals(AP_SUBTYPES.contains(sub), a.hasAppearance(), sub + " AP");
            }

            var exported = PdfAnnotationExporter.export(doc);
            assertEquals(SUBTYPES.length, exported.size());
            for (var d : exported) {
                assertNotNull(d.contents(), "exporter contents for " + d.type());
                assertTrue(d.bottom() < d.top(), "exporter rect swapped for " + d.type() + ": " + d);
                assertEquals(4, d.flags(), "exporter flags " + d.type());
                assertNotNull(d.title(), "exporter title " + d.type());
            }
            var textExport = exported.stream().filter(d -> "TEXT".equals(d.type())).findFirst().orElseThrow();
            assertEquals("contents-Text", textExport.contents());
            assertArrayEquals(new int[] {0, 127, 63}, new int[] {textExport.r(), textExport.g(), textExport.b()},
                    "exporter colour must survive AP-bearing annotations");

            var stats = PdfAnnotationStats.analyze(doc);
            assertEquals(SUBTYPES.length, stats.totalCount());
            assertEquals(SUBTYPES.length, stats.countByAuthor().size(), "byAuthor: " + stats.countByAuthor());

            try (PdfPage page = doc.page(0)) {
                var raw = page.rawHandleForRead();
                int freeTextIdx = indexByContents.get("contents-FreeText");
                assertEquals(1, EmbedPdfAnnotations.getTextAlignment(raw, freeTextIdx));
                assertEquals("FreeTextCallout", EmbedPdfAnnotations.getIntent(raw, freeTextIdx).orElse("<missing>"));
                int lineIdx = indexByContents.get("contents-Line");
                assertEquals(2, EmbedPdfAnnotations.getLineEndings(raw, lineIdx).length);
                int squareIdx = indexByContents.get("contents-Square");
                assertTrue((EmbedPdfAnnotations.getAvailableAppearanceModes(raw, squareIdx) & 1) != 0,
                        "Square must report a normal appearance mode");
                assertNotNull(EmbedPdfAnnotations.getBorderStyle(raw, squareIdx));
                assertNotNull(EmbedPdfAnnotations.getBorderDashPattern(raw, squareIdx));
                assertNotNull(EmbedPdfAnnotations.getRectangleDifferences(raw, squareIdx));
                assertNotNull(EmbedPdfAnnotations.getName(raw, indexByContents.get("contents-Text")));
            }
        }
    }

    @Test
    void createdAnnotationRoundTripsNewFields() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "needs real natives");
        Path input;
        try (InputStream is = AnnotApiZooTest.class.getResourceAsStream("/pdfs/general/minimal.pdf")) {
            assertNotNull(is, "minimal.pdf not found in test resources");
            input = Files.createTempFile("annotzoo-", ".pdf");
            Files.write(input, is.readAllBytes());
        }
        Path output = Files.createTempFile("annotzoo-out-", ".pdf");
        try {
            try (PdfDocument doc = PdfDocument.open(input)) {
                try (PdfPage page = doc.page(0)) {
                    var raw = page.rawHandle();
                    int idx = PdfAnnotations.create(raw, AnnotationType.TEXT,
                            new stirling.software.jpdfium.model.Rect(40, 500, 60, 30));
                    PdfAnnotations.setContents(raw, idx, "hello-zoo");
                    PdfAnnotations.setStringValue(raw, idx, AnnotationKeys.TITLE, "alice");
                    PdfAnnotations.setStringValue(raw, idx, AnnotationKeys.M, "D:20260203040506Z");
                    PdfAnnotations.setStringValue(raw, idx, AnnotationKeys.SUBJ, "greeting");
                    PdfAnnotations.setStringValue(raw, idx, AnnotationKeys.NM, "nm-hello");
                    PdfAnnotations.setColor(raw, idx, 10, 20, 30, 255);
                    PdfAnnotations.setFlags(raw, idx, 4);
                }
                doc.save(output);
            }
            try (PdfDocument doc = PdfDocument.open(output)) {
                try (PdfPage page = doc.page(0)) {
                    var annots = PdfAnnotations.list(page.rawHandleForRead());
                    assertEquals(1, annots.size());
                    Annotation a = annots.get(0);
                    assertEquals(AnnotationType.TEXT, a.type());
                    assertEquals("hello-zoo", a.contents().orElse("<missing>"));
                    assertEquals("alice", a.title().orElse("<missing>"));
                    assertEquals("D:20260203040506Z", a.modDate().orElse("<missing>"));
                    assertEquals("greeting", a.subject().orElse("<missing>"));
                    assertEquals("nm-hello", a.name().orElse("<missing>"));
                    assertArrayEquals(new int[] {10, 20, 30}, a.color().orElseThrow());
                    assertEquals(4, a.flags());
                    assertEquals(40f, a.rect().x(), 0.01f);
                    assertEquals(500f, a.rect().y(), 0.01f);
                }
                var data = PdfAnnotationExporter.export(doc);
                assertEquals(1, data.size());
                assertEquals("hello-zoo", data.get(0).contents());
                assertEquals("alice", data.get(0).title());
                assertTrue(data.get(0).bottom() < data.get(0).top(), "exported rect swapped: " + data.get(0));
            }
            try (PdfDocument doc = PdfDocument.open(input)) {
                var data = List.of(new PdfAnnotationExporter.AnnotationData(
                        0, "TEXT", 40, 500, 100, 530, "imported", 10, 20, 30, 255, 4, "bob", "D:20260203040506Z"));
                assertEquals(1, PdfAnnotationExporter.importAnnotations(doc, data));
                doc.save(output);
            }
            try (PdfDocument doc = PdfDocument.open(output)) {
                try (PdfPage page = doc.page(0)) {
                    var annots = PdfAnnotations.list(page.rawHandleForRead());
                    assertEquals(1, annots.size());
                    assertEquals("imported", annots.get(0).contents().orElse("<missing>"));
                    assertEquals("bob", annots.get(0).title().orElse("<missing>"));
                    assertEquals(500f, annots.get(0).rect().y(), 0.01f, "imported rect must not be swapped");
                }
            }
        } finally {
            Files.deleteIfExists(input);
            Files.deleteIfExists(output);
        }
    }
}
