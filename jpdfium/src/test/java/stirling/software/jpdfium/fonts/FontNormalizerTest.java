package stirling.software.jpdfium.fonts;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.exception.PdfCorruptException;
import stirling.software.jpdfium.model.FontType;
import stirling.software.jpdfium.panama.FontLib;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    @Test
    void subsetRejectsInvalidInputs() {
        byte[] font = {0, 1, 2, 3};
        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(null, new int[] {65}, false));
        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(EMPTY_BYTES, new int[] {65}, false));
        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(font, null, false));
        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(font, new int[0], false));
        // Out-of-range codepoints must fail in Java instead of reaching the
        // native subsetter, which would silently return a .notdef-only font.
        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(font, new int[] {-1}, false));
        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(font, new int[] {0x110000}, false));
        assertThrows(IllegalArgumentException.class,
                () -> FontNormalizer.subset(font, new int[] {0xD800}, false));
    }

    @Test
    void subsetSfntFontRoundTrips() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "subset contract requires the real native library");
        File ttf = systemFont();
        assumeTrue(ttf != null, "no system TTF found");
        byte[] subset = FontNormalizer.subset(
                Files.readAllBytes(ttf.toPath()), new int[] {65}, true);
        assertTrue(subset.length > 0);
        assertEquals(FontType.TRUETYPE, FontNormalizer.classify(subset).type());
        assertTrue(FontLib.coversText(subset, new int[] {65})[0]);
        assertFalse(FontLib.shapeText(subset, "A", 12f).isEmpty());
    }

    @Test
    void subsetType1ProgramFailsClosed() throws Exception {
        assumeTrue(NativeRuntime.isFull(), "subset contract requires the real native library");
        byte[] type1 = embeddedType1Program();
        assertEquals(FontType.TYPE1, FontNormalizer.classify(type1).type());
        // eexec-encrypted CharStrings cannot be subset by the SFNT subsetter;
        // it must fail closed instead of returning corrupt font bytes.
        assertThrows(JPDFiumException.class,
                () -> FontNormalizer.subset(type1, new int[] {65}, false));
        assertThrows(JPDFiumException.class,
                () -> FontNormalizer.subset(type1, new int[] {65}, true));
    }

    private static File systemFont() {
        String[] candidates = {
                "/System/Library/Fonts/Supplemental/Arial.ttf",
                "/usr/share/fonts/dejavu/DejaVuSans.ttf",
                "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
                "/usr/share/fonts/TTF/DejaVuSans.ttf",
                "C:\\Windows\\Fonts\\arial.ttf"
        };
        for (String p : candidates) {
            File f = new File(p);
            if (f.isFile()) return f;
        }
        return null;
    }

    /** The eexec-encrypted Type 1 program embedded in a corpus PDF. */
    private static byte[] embeddedType1Program() throws Exception {
        Path pdf = Path.of(FontNormalizerTest.class
                .getResource("/pdfs/general/mozilla_tracemonkey.pdf").toURI());
        try (PDDocument doc = Loader.loadPDF(Files.readAllBytes(pdf))) {
            for (COSObject object : doc.getDocument().getObjectsByType(COSName.FONT)) {
                if (!(object.getObject() instanceof COSDictionary font)) continue;
                COSDictionary descriptor = font.getCOSDictionary(COSName.FONT_DESC);
                if (descriptor != null
                        && descriptor.getDictionaryObject(COSName.FONT_FILE) instanceof COSStream stream) {
                    try (var in = stream.createInputStream()) {
                        byte[] data = in.readAllBytes();
                        if (data.length > 0) return data;
                    }
                }
            }
        }
        throw new IllegalStateException("no embedded Type 1 program found in corpus PDF");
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
