package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Page-label derivation: the cached parsed range table must reproduce the
 * native per-page labels exactly (the segment-based {@link PdfMetadata}
 * query is kept as the direct native oracle), across styled ranges,
 * prefix-only ranges, gap-front physical fallback, absent labels, and
 * zero/negative starts.
 */
class PdfPageLabelsTest {

    private static final String ROMAN_THEN_DECIMAL =
            "<< /Nums [0 << /S /r /St 1 >> 3 << /S /D /P (A-) /St 1 >>] >>";

    @Test
    void labelsMatchNativeOracleOver1000Pages(@TempDir Path tmp) throws Exception {
        Path pdf = write(tmp, "labels1000.pdf", 1000, ROMAN_THEN_DECIMAL);
        List<String> expected = new ArrayList<>();
        expected.add("i");
        expected.add("ii");
        expected.add("iii");
        for (int i = 1; i <= 997; i++) expected.add("A-" + i);

        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<String> labels = PdfPageLabels.list(doc);
            assertEquals(expected, labels);

            PdfMetadata oracle = PdfMetadata.of(doc.rawHandleForRead());
            for (int i = 0; i < 1000; i++) {
                assertEquals(oracle.pageLabel(i).orElse(""), labels.get(i), "page " + i);
                assertEquals(oracle.pageLabel(i), PdfPageLabels.get(doc, i), "page " + i);
            }
        }
    }

    @Test
    void repeatedQueriesReuseOneParsedTable(@TempDir Path tmp) throws Exception {
        Path pdf = write(tmp, "labels1000.pdf", 1000, ROMAN_THEN_DECIMAL);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<String> first = PdfPageLabels.list(doc);
            long epoch = doc.pageLabelCacheEpoch();
            PdfPageLabels.PageLabelTable table = doc.cachedPageLabelTable(epoch, 1000);
            assertNotNull(table, "first query must build the document table");
            assertEquals(List.of(
                    new PdfPageLabels.Range(0, "", PdfPageLabels.Style.ROMAN_LOWER, 1),
                    new PdfPageLabels.Range(3, "A-", PdfPageLabels.Style.DECIMAL, 1)),
                    table.ranges());

            assertEquals(first, PdfPageLabels.list(doc));
            assertEquals(Optional.of("A-997"), PdfPageLabels.get(doc, 999));
            assertEquals(Optional.of("ii"), PdfPageLabels.get(doc, 1));
            assertTrue(PdfPageLabels.hasLabels(doc));
            assertSame(table, doc.cachedPageLabelTable(epoch, 1000),
                    "repeated queries must reuse the same table, not rescan");
        }
    }

    @Test
    void invalidIndicesAndAbsentLabelsAreEmpty(@TempDir Path tmp) throws Exception {
        Path pdf = write(tmp, "labels1000.pdf", 1000, ROMAN_THEN_DECIMAL);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(Optional.empty(), PdfPageLabels.get(doc, -1));
            assertEquals(Optional.empty(), PdfPageLabels.get(doc, 1000));
            assertEquals(Optional.empty(), PdfPageLabels.get(doc, 99999));
        }

        Path none = write(tmp, "none.pdf", 4, null);
        try (PdfDocument doc = PdfDocument.open(none)) {
            assertEquals(List.of("", "", "", ""), PdfPageLabels.list(doc));
            assertEquals(Optional.empty(), PdfPageLabels.get(doc, 0));
            assertFalse(PdfPageLabels.hasLabels(doc));
        }
    }

    @Test
    void gapFrontUsesPhysicalFallbackLikeNative(@TempDir Path tmp) throws Exception {
        Path pdf = write(tmp, "gap.pdf", 6, "<< /Nums [2 << /S /D /St 5 >>] >>");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            assertEquals(List.of("1", "2", "5", "6", "7", "8"), PdfPageLabels.list(doc));
            assertTrue(PdfPageLabels.hasLabels(doc));
        }
    }

    @Test
    void lettersRepeatTheSameLetterPerBlock(@TempDir Path tmp) throws Exception {
        Path pdf = write(tmp, "letters.pdf", 60, "<< /Nums [0 << /S /a /St 1 >>] >>");
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            List<String> labels = PdfPageLabels.list(doc);
            assertEquals(60, labels.size());
            assertEquals("a", labels.get(0));
            assertEquals("z", labels.get(25));
            assertEquals("aa", labels.get(26));
            assertEquals("bb", labels.get(27));
            assertEquals("zz", labels.get(51));
            assertEquals("aaa", labels.get(52));
            assertEquals("hhh", labels.get(59));
        }
    }

    @Test
    void prefixOnlyAndUpperRomanRanges(@TempDir Path tmp) throws Exception {
        Path prefix = write(tmp, "prefix.pdf", 4, "<< /Nums [1 << /P (X-) >>] >>");
        try (PdfDocument doc = PdfDocument.open(prefix)) {
            assertEquals(List.of("1", "X-", "X-", "X-"), PdfPageLabels.list(doc));
            assertTrue(PdfPageLabels.hasLabels(doc));
        }

        Path roman = write(tmp, "romanu.pdf", 5, "<< /Nums [0 << /S /R /St 4 >>] >>");
        try (PdfDocument doc = PdfDocument.open(roman)) {
            assertEquals(List.of("IV", "V", "VI", "VII", "VIII"), PdfPageLabels.list(doc));
        }
    }

    @Test
    void zeroAndNegativeStartsMatchNative(@TempDir Path tmp) throws Exception {
        assertEquals(List.of("0", "1", "2"), labelsOf(tmp, "st0dec.pdf", 3,
                "<< /Nums [0 << /S /D /St 0 >>] >>"));
        assertEquals(List.of("-3", "-2", "-1"), labelsOf(tmp, "stnegdec.pdf", 3,
                "<< /Nums [0 << /S /D /St -3 >>] >>"));
        assertEquals(List.of("", "i", "ii"), labelsOf(tmp, "st0roman.pdf", 3,
                "<< /Nums [0 << /S /r /St 0 >>] >>"));
        assertEquals(List.of("", "A", "B"), labelsOf(tmp, "st0letters.pdf", 3,
                "<< /Nums [0 << /S /A /St 0 >>] >>"));
    }

    @Test
    void labelReadsDoNotMarkModifiedAndGenerationInvalidates(@TempDir Path tmp) throws Exception {
        Path pdf = write(tmp, "labels1000.pdf", 1000, ROMAN_THEN_DECIMAL);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            long epochBefore = doc.pageLabelCacheEpoch();
            PdfPageLabels.list(doc);
            PdfPageLabels.get(doc, 42);
            PdfPageLabels.hasLabels(doc);
            assertFalse(doc.isContentModified(),
                    "read-only label queries must not flag the document as edited");

            doc.markContentModified();
            assertNull(doc.cachedPageLabelTable(epochBefore, 1000),
                    "a content mutation must invalidate the cached table");
            assertEquals(Optional.of("A-1"), PdfPageLabels.get(doc, 3),
                    "labels must still be exact after invalidation");
        }
    }

    @Test
    void metadataDocumentFactorySharesTheTable(@TempDir Path tmp) throws Exception {
        Path pdf = write(tmp, "labels1000.pdf", 1000, ROMAN_THEN_DECIMAL);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            PdfMetadata meta = PdfMetadata.of(doc);
            assertEquals(Optional.of("i"), meta.pageLabel(0));
            assertEquals(Optional.of("A-1"), meta.pageLabel(3));
            assertEquals(Optional.of("A-997"), meta.pageLabel(999));
            assertEquals(Optional.empty(), meta.pageLabel(1000));
            assertEquals(Optional.empty(), meta.pageLabel(-1));
            assertNotNull(doc.cachedPageLabelTable(doc.pageLabelCacheEpoch(), 1000),
                    "the document factory must populate the shared table");
            assertThrows(IllegalArgumentException.class, () -> PdfMetadata.of((PdfDocument) null));
        }
    }

    private List<String> labelsOf(Path tmp, String name, int pages, String dict) throws Exception {
        Path pdf = write(tmp, name, pages, dict);
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            return PdfPageLabels.list(doc);
        }
    }

    private static Path write(Path tmp, String name, int pages, String pageLabelsDict) throws Exception {
        Path pdf = tmp.resolve(name);
        Files.writeString(pdf, synthPdf(pages, pageLabelsDict), StandardCharsets.UTF_8);
        return pdf;
    }

    /** Minimal classic-xref PDF: blank pages plus an optional /PageLabels number tree. */
    private static String synthPdf(int pages, String pageLabelsDict) {
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pages; i++) kids.append(3 + i).append(" 0 R ");
        List<String> objs = new ArrayList<>();
        objs.add("<< /Type /Catalog /Pages 2 0 R "
                + (pageLabelsDict == null ? "" : "/PageLabels " + pageLabelsDict) + " >>");
        objs.add("<< /Type /Pages /Kids [" + kids + "] /Count " + pages + " >>");
        for (int i = 0; i < pages; i++) {
            objs.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] >>");
        }
        StringBuilder out = new StringBuilder("%PDF-1.4\n");
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < objs.size(); i++) {
            offsets.add(out.length());
            out.append(i + 1).append(" 0 obj\n").append(objs.get(i)).append("\nendobj\n");
        }
        int xrefPos = out.length();
        int n = objs.size() + 1;
        out.append("xref\n0 ").append(n).append("\n0000000000 65535 f \n");
        for (int off : offsets) out.append(String.format("%010d 00000 n \n", off));
        out.append("trailer\n<< /Size ").append(n).append(" /Root 1 0 R >>\nstartxref\n")
                .append(xrefPos).append("\n%%EOF\n");
        return out.toString();
    }
}
