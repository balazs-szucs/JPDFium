package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.fonts.FontNormalizer;
import stirling.software.jpdfium.panama.FontLib;

/**
 * OS/2 {@code fsType} embedding permissions: restricted (0x0002) and bitmap-only
 * (0x0200) programs must not be embedded or subsetted in any bit combination, and
 * the no-subsetting bit (0x0100) must block subsetting while still allowing a
 * whole-program embed. Synthetic fonts are the bundled Liberation Sans face with
 * its OS/2 fsType rewritten.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class FontFsTypePermissionTest {

    private static final int RESTRICTED = 0x0002;
    private static final int PREVIEW_PRINT = 0x0004;
    private static final int EDITABLE = 0x0008;
    private static final int NO_SUBSETTING = 0x0100;
    private static final int BITMAP_ONLY = 0x0200;

    private static byte[] synth(int fsType) throws Exception {
        byte[] data = PdfFontEmbedder.bundledProgram("LiberationSans-Regular.ttf.xz").clone();
        ByteBuffer b = ByteBuffer.wrap(data);
        for (int i = 0, n = b.getShort(4) & 0xFFFF; i < n; i++) {
            int record = 12 + 16 * i;
            if (b.getInt(record) == 0x4F532F32) {
                b.putShort(b.getInt(record + 8) + 8, (short) fsType);
                return data;
            }
        }
        throw new IllegalStateException("bundled face has no OS/2 table");
    }

    private static byte[] helveticaPdf() throws Exception {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream content = new PDPageContentStream(doc, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(72, 720);
                content.showText("probe text AB");
                content.endText();
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static int embeddedProgramLength(byte[] pdf, String baseName) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            var resources = doc.getPage(0).getResources();
            for (var name : resources.getFontNames()) {
                var font = resources.getFont(name);
                if (!baseName.equals(font.getName())) continue;
                var descriptor = font.getFontDescriptor();
                assertTrue(font.isEmbedded(), "font must be embedded");
                if (descriptor != null && descriptor.getFontFile2() != null) {
                    return descriptor.getFontFile2().createInputStream().readAllBytes().length;
                }
            }
            return -1;
        }
    }

    @Test
    void permissionPredicatesFollowTheBitsNotTheExactValue() {
        assertTrue(FontLib.embeddingPermitted(0));
        assertTrue(FontLib.embeddingPermitted(EDITABLE));
        assertTrue(FontLib.embeddingPermitted(PREVIEW_PRINT));
        assertTrue(FontLib.embeddingPermitted(NO_SUBSETTING));
        assertTrue(FontLib.embeddingPermitted(-1), "unknown fsType stays embeddable");
        assertFalse(FontLib.embeddingPermitted(RESTRICTED));
        assertFalse(FontLib.embeddingPermitted(RESTRICTED | PREVIEW_PRINT));
        assertFalse(FontLib.embeddingPermitted(RESTRICTED | NO_SUBSETTING));
        assertFalse(FontLib.embeddingPermitted(BITMAP_ONLY));
        assertFalse(FontLib.embeddingPermitted(BITMAP_ONLY | PREVIEW_PRINT));

        assertTrue(FontLib.subsettingPermitted(0));
        assertTrue(FontLib.subsettingPermitted(PREVIEW_PRINT));
        assertTrue(FontLib.subsettingPermitted(EDITABLE));
        assertTrue(FontLib.subsettingPermitted(-1));
        assertFalse(FontLib.subsettingPermitted(NO_SUBSETTING));
        assertFalse(FontLib.subsettingPermitted(RESTRICTED));
        assertFalse(FontLib.subsettingPermitted(BITMAP_ONLY));
    }

    @Test
    void fsTypeReadsTheOs2TableAndToleratesGarbage() throws Exception {
        assertEquals(0x104, FontLib.fsType(synth(0x104)));
        assertEquals(0, FontLib.fsType(null));
        assertEquals(0, FontLib.fsType(new byte[] {1, 2, 3}));
        assertEquals(0, FontLib.fsType(new byte[64]));
        assertEquals(0, FontLib.fsType("not a font program at all".getBytes()));
    }

    @Test
    void directSubsettingIsRefusedWhereFsTypeForbidsIt() throws Exception {
        byte[] control = FontLib.subset(synth(0), new int[] {'A', 'B'}, false);
        assertTrue(control.length > 0 && control.length < synth(0).length);

        for (int fs : new int[] {RESTRICTED, RESTRICTED | PREVIEW_PRINT, BITMAP_ONLY,
                NO_SUBSETTING, RESTRICTED | NO_SUBSETTING}) {
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> FontLib.subset(synth(fs), new int[] {'A'}, false),
                    "fsType 0x" + Integer.toHexString(fs));
            assertTrue(failure.getMessage().contains("fsType"), failure.getMessage());
            assertThrows(IllegalArgumentException.class,
                    () -> FontNormalizer.subset(synth(fs), new int[] {'A'}, true),
                    "FontNormalizer fsType 0x" + Integer.toHexString(fs));
        }

        assertTrue(FontLib.subset(synth(PREVIEW_PRINT), new int[] {'A'}, false).length > 0,
                "preview-and-print embedding permits subsetting");
        assertThrows(JPDFiumException.class,
                () -> FontLib.subset(new byte[] {0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
                        new int[] {65}, false),
                "malformed programs still reach the native subsetter");
    }

    @Test
    void explicitEmbeddingIsRefusedWhereFsTypeForbidsIt() throws Exception {
        assumeTrue(PdfFontEmbedder.isAvailable(), "native qpdf font embedding unavailable");
        byte[] pdf = helveticaPdf();

        for (int fs : new int[] {RESTRICTED, RESTRICTED | PREVIEW_PRINT, BITMAP_ONLY}) {
            byte[] synth = synth(fs);
            IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                    () -> PdfFontEmbedder.embed(pdf, java.util.Map.of("Helvetica", synth)),
                    "fsType 0x" + Integer.toHexString(fs));
            assertTrue(failure.getMessage().contains("fsType"), failure.getMessage());
        }

        byte[] preview = PdfFontEmbedder.embed(pdf,
                java.util.Map.of("Helvetica", synth(PREVIEW_PRINT)));
        assertTrue(embeddedProgramLength(preview, "Helvetica") > 0);

        byte[] whole = synth(NO_SUBSETTING);
        byte[] embedded = PdfFontEmbedder.embed(pdf, java.util.Map.of("Helvetica", whole));
        assertEquals(whole.length, embeddedProgramLength(embedded, "Helvetica"),
                "no-subsetting programs embed whole, never subsetted");
    }

    @Test
    void directoryIndexingRefusesRestrictedBitCombinations(@TempDir Path temp) throws Exception {
        for (int fs : new int[] {RESTRICTED, RESTRICTED | PREVIEW_PRINT, BITMAP_ONLY}) {
            Path dir = Files.createDirectories(temp.resolve("f" + Integer.toHexString(fs)));
            Path synthFile = dir.resolve("LiberationSans-Regular.ttf");
            Files.write(synthFile, synth(fs));

            PdfFontEmbedder.FontStatus status = PdfFontEmbedder.diagnose("LiberationSans", dir);
            assertNotEquals(synthFile.toString(), status.source(),
                    "fsType 0x" + Integer.toHexString(fs) + " must not resolve to the synth face");
            assertNotEquals(fs, status.fsType());
        }

        Path controlDir = Files.createDirectories(temp.resolve("control"));
        Path controlFile = controlDir.resolve("LiberationSans-Regular.ttf");
        Files.write(controlFile, synth(0));
        PdfFontEmbedder.FontStatus control = PdfFontEmbedder.diagnose("LiberationSans", controlDir);
        assertTrue(control.resolved());
        assertEquals(controlFile.toString(), control.source(),
                "the unrestricted synth face itself resolves from the directory");
    }
}
