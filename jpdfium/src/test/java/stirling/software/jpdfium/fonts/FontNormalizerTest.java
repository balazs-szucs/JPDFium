package stirling.software.jpdfium.fonts;

import java.io.InputStream;
import java.nio.ByteBuffer;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.exception.PdfCorruptException;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests for {@link FontNormalizer}.
 *
 * <p>The stub library returns default/empty results, so these tests verify
 * the Java-layer parsing, record construction, and API correctness.
 */
class FontNormalizerTest {

    private static final byte[] EMPTY_BYTES = new byte[0];

    @Test
    void resultRecordProperties() {
        var result = new FontNormalizer.Result(10, 3, 2, 1, 4);
        assertEquals(10, result.fontsProcessed());
        assertEquals(3, result.toUnicodeFixed());
        assertEquals(2, result.widthsRepaired());
        assertEquals(1, result.type1Converted());
        assertEquals(4, result.resubset());
    }

    @Test
    void fontClassificationRecordProperties() {
        var fc = new FontNormalizer.FontClassification(
                FontType.TRUETYPE, true, true, 256, 2048, true, false, "Arial");
        assertEquals(FontType.TRUETYPE, fc.type());
        assertTrue(fc.sfnt());
        assertTrue(fc.hasCmap());
        assertEquals(256, fc.numGlyphs());
        assertEquals(2048, fc.unitsPerEm());
        assertTrue(fc.hasKerning());
        assertFalse(fc.isSubset());
        assertEquals("Arial", fc.family());
    }

    @Test
    void classifyEmptyFontDataRejects() {
        // The real bridge must fail closed on empty font data: FreeType rejects
        // it and classify surfaces that as PdfCorruptException. The stub
        // returns a default, so the pin only runs against the real library.
        assumeTrue(NativeRuntime.isFull(), "classify contract requires the real native library");
        assertThrows(PdfCorruptException.class, () -> FontNormalizer.classify(EMPTY_BYTES));
    }

    private static byte[] liberationSansWithFsType(int fsType) throws Exception {
        byte[] data;
        try (InputStream in = PDDocument.class.getResourceAsStream(
                "/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
            assumeTrue(in != null, "PDFBox LiberationSans missing");
            data = in.readAllBytes();
        }
        ByteBuffer b = ByteBuffer.wrap(data);
        int tables = b.getShort(4) & 0xFFFF;
        for (int i = 0; i < tables; i++) {
            int record = 12 + 16 * i;
            if (b.getInt(record) == 0x4F532F32) { // OS/2
                b.putShort(b.getInt(record + 8) + 8, (short) fsType);
                return data;
            }
        }
        throw new IllegalStateException("LiberationSans has no OS/2 table");
    }

    @Test
    void fsTypeParserReadsOs2AndToleratesGarbage() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "FontLib requires the real native library");
        assertEquals(6, FontLib.fsType(liberationSansWithFsType(6)));
        assertEquals(0x0100, FontLib.fsType(liberationSansWithFsType(0x0100)));
        // Garbage keeps the native reject path: the parser reports no restriction.
        assertEquals(0, FontLib.fsType(new byte[] {1, 2, 3}));
        assertEquals(0, FontLib.fsType(null));
    }

    @Test
    void subsetRefusesProgramsWhoseFsTypeForbidsSubsetting() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "subset contract requires the real native library");
        // Restricted license (0x0002, also combined 0x0006/0x0102), no-subsetting
        // (0x0100) and bitmap-only (0x0200) must be refused before hb-subset runs.
        for (int fsType : new int[] {0x0002, 0x0006, 0x0102, 0x0100, 0x0200}) {
            byte[] synth = liberationSansWithFsType(fsType);
            assertThrows(JPDFiumException.class,
                    () -> FontNormalizer.subset(synth, new int[] {'A'}, false),
                    "fsType 0x" + Integer.toHexString(fsType));
        }
    }

    @Test
    void subsetAllowsInstallablePreviewPrintAndEditablePrograms() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "subset contract requires the real native library");
        for (int fsType : new int[] {0x0000, 0x0004, 0x0008}) {
            byte[] subset = FontNormalizer.subset(
                    liberationSansWithFsType(fsType), new int[] {'A', 'B'}, false);
            assertNotNull(subset, "fsType 0x" + Integer.toHexString(fsType));
            assertTrue(subset.length > 0, "fsType 0x" + Integer.toHexString(fsType));
        }
    }

    @Test
    void classifyNonFontDataRejectsGracefully() {
        // Random bytes are not a font in any format FreeType recognizes; the
        // real bridge must reject them instead of reporting a classification.
        assumeTrue(NativeRuntime.isFull(), "classify contract requires the real native library");
        assertThrows(PdfCorruptException.class,
                () -> FontNormalizer.classify(new byte[] {0x00, 0x01, 0x02, 0x03}));
    }
}
