package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.PageEditBindings;

/**
 * Guards the per-document font snapshot cache in {@link PdfFontAuditor}: repeated queries
 * on an unmodified document return the same immutable snapshot, distinct fonts stay
 * distinct, and edits or close invalidate the snapshot. No wall-clock assertions; identity
 * (same instance) is the cache-hit proof.
 */
class PdfFontAuditorCacheTest {

    /** Three pages: Helvetica on pages 0 and 2, Times-Roman on page 1, neither embedded. */
    private static byte[] twoFontPdf() throws Exception {
        try (PDDocument pdfbox = new PDDocument()) {
            Standard14Fonts.FontName[] fonts = {
                Standard14Fonts.FontName.HELVETICA,
                Standard14Fonts.FontName.TIMES_ROMAN,
                Standard14Fonts.FontName.HELVETICA
            };
            for (int i = 0; i < fonts.length; i++) {
                PDPage page = new PDPage();
                pdfbox.addPage(page);
                try (PDPageContentStream content = new PDPageContentStream(pdfbox, page)) {
                    content.beginText();
                    content.setFont(new PDType1Font(fonts[i]), 12);
                    content.newLineAtOffset(72, 720);
                    content.showText("page " + i);
                    content.endText();
                }
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            pdfbox.save(bytes);
            return bytes.toByteArray();
        }
    }

    private static Map<String, PdfFontAuditor.FontInfo> auditByName(PdfFontAuditor.AuditReport report) {
        return report.fonts().stream()
                .collect(Collectors.toMap(PdfFontAuditor.FontInfo::baseName, font -> font, (a, b) -> a));
    }

    @Test
    void repeatedQueriesReturnTheSameImmutableSnapshot() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit requires real PDFium natives");
        try (PdfDocument doc = PdfDocument.open(twoFontPdf())) {
            PdfFontAuditor.AuditReport first = PdfFontAuditor.audit(doc);
            PdfFontAuditor.AuditReport second = PdfFontAuditor.audit(doc);
            assertSame(first, second, "repeat audit on an unmodified document must hit the cache");
            assertEquals(first, second);

            assertSame(first, PdfFontAuditor.audit(doc), "third audit must still hit the cache");
            assertFalse(doc.isContentModified(), "auditing must stay read-only");

            if (PdfFontAuditor.inventoryAvailable()) {
                var inventory = PdfFontAuditor.inventory(doc);
                assertSame(inventory, PdfFontAuditor.inventory(doc),
                        "repeat inventory on an unmodified document must hit the cache");
                assertEquals(inventory, PdfFontAuditor.inventory(doc));
                assertThrows(UnsupportedOperationException.class,
                        () -> inventory.add(inventory.get(0)),
                        "cached inventory must be immutable");
            }

            PdfFontAuditor.AuditReport all = PdfFontAuditor.auditAll(doc);
            assertSame(all, PdfFontAuditor.auditAll(doc),
                    "repeat auditAll on an unmodified document must hit the cache");
            assertEquals(all, PdfFontAuditor.auditAll(doc));
            assertTrue(PdfFontAuditor.hasNonEmbeddedFonts(doc));
            assertTrue(PdfFontAuditor.hasNonEmbeddedFonts(doc));
            assertThrows(UnsupportedOperationException.class,
                    () -> all.fonts().add(all.fonts().get(0)),
                    "cached audit report lists must be immutable");
        }
    }

    @Test
    void twoFontsStayDistinctAndCachesArePerDocument() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit requires real PDFium natives");
        byte[] pdf = twoFontPdf();
        PdfFontAuditor.AuditReport fromBytes;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            fromBytes = PdfFontAuditor.audit(doc);
            Map<String, PdfFontAuditor.FontInfo> byName = auditByName(fromBytes);
            assertEquals(Set.of("Helvetica", "Times-Roman"), byName.keySet());
            assertEquals(Set.of(0, 2), byName.get("Helvetica").pages());
            assertEquals(Set.of(1), byName.get("Times-Roman").pages());
            assertFalse(byName.get("Helvetica").embedded());
            assertFalse(byName.get("Times-Roman").embedded());
            assertEquals(2, fromBytes.totalFontCount());
            assertEquals(2, fromBytes.nonEmbeddedCount());
        }

        // A fresh document (here Path-opened) recomputes its own snapshot: equal content,
        // never the other document's cached instance.
        Path tmp = Files.createTempFile("fd177-two-fonts-", ".pdf");
        try {
            Files.write(tmp, pdf);
            try (PdfDocument doc = PdfDocument.open(tmp)) {
                PdfFontAuditor.AuditReport reopened = PdfFontAuditor.audit(doc);
                assertEquals(fromBytes, reopened);
                assertNotSame(fromBytes, reopened, "font snapshots must be per-document, not static");
                assertEquals(auditByName(fromBytes).keySet(), auditByName(reopened).keySet());
                if (PdfFontAuditor.inventoryAvailable()) {
                    assertFalse(PdfFontAuditor.inventory(doc).isEmpty());
                    assertSame(PdfFontAuditor.inventory(doc), PdfFontAuditor.inventory(doc));
                }
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void editInvalidatesTheCachedSnapshot() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit requires real PDFium natives");
        try (PdfDocument doc = PdfDocument.createEmpty()) {
            PdfFontAuditor.AuditReport empty = PdfFontAuditor.audit(doc);
            assertEquals(0, empty.totalFontCount());
            assertSame(empty, PdfFontAuditor.audit(doc));

            boolean inventoryChecked = PdfFontAuditor.inventoryAvailable();
            var emptyInventory = inventoryChecked ? PdfFontAuditor.inventory(doc) : null;
            if (inventoryChecked) assertEquals(0, emptyInventory.size());

            // Fresh raw handle: taking it bumps the content generation, as in
            // PdfFontInventoryTest.inventoryUsesCurrentDocumentAfterInMemoryEdit.
            MemorySegment rawPage = PdfPageEditor.newPage(doc.rawHandle(), 0, 612, 792);
            try {
                MemorySegment text = PdfPageEditor.createTextObject(doc.rawHandle(), "Helvetica", 12);
                assertTrue(PdfPageEditor.setText(text, "edited in"));
                PdfPageEditor.insertObject(rawPage, text);
                assertTrue(PdfPageEditor.generateContent(rawPage));
            } finally {
                try {
                    PageEditBindings.FPDF_ClosePage.invokeExact(rawPage);
                } catch (Throwable t) {
                    throw new AssertionError("FPDF_ClosePage failed", t);
                }
            }

            PdfFontAuditor.AuditReport edited = PdfFontAuditor.audit(doc);
            assertNotSame(empty, edited, "an edit must invalidate the cached audit snapshot");
            assertEquals(1, edited.totalFontCount());
            assertEquals("Helvetica", edited.fonts().get(0).baseName());
            assertEquals(Set.of(0), edited.fonts().get(0).pages());
            assertSame(edited, PdfFontAuditor.audit(doc), "the edited snapshot is cached anew");

            if (inventoryChecked) {
                var inventory = PdfFontAuditor.inventory(doc);
                assertNotSame(emptyInventory, inventory, "an edit must invalidate the cached inventory");
                assertTrue(inventory.stream()
                                .anyMatch(font -> "Helvetica".equals(font.baseName())),
                        "inventory after edit must see Helvetica: " + inventory);
            }
        }
    }

    @Test
    void closeInvalidatesTheCachedSnapshot() throws Exception {
        assumeTrue(PdfFontAuditor.isSupported(), "font audit requires real PDFium natives");
        PdfDocument doc = PdfDocument.open(twoFontPdf());
        PdfFontAuditor.AuditReport before = PdfFontAuditor.audit(doc);
        assertEquals(2, before.totalFontCount());
        var inventoryBefore = PdfFontAuditor.inventoryAvailable() ? PdfFontAuditor.inventory(doc) : null;

        doc.close();
        try {
            assertNull(doc.fontSnapshot(), "close must drop the cached font snapshot");
            assertThrows(IllegalStateException.class, () -> PdfFontAuditor.audit(doc),
                    "audit after close must fail, not serve the cached snapshot");
            assertThrows(IllegalStateException.class, () -> PdfFontAuditor.auditAll(doc));
            if (inventoryBefore != null && !inventoryBefore.isEmpty()) {
                // Byte-opened documents inventory from retained open-time bytes after close
                // (pre-existing behaviour); the snapshot must be recomputed, not the cached list.
                assertNotSame(inventoryBefore, PdfFontAuditor.inventory(doc));
                assertEquals(inventoryBefore, PdfFontAuditor.inventory(doc));
            }
        } finally {
            doc.close();
        }
    }
}
