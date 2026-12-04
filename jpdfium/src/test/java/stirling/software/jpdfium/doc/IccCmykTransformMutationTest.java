package stirling.software.jpdfium.doc;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_Profile;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.exception.JPDFiumException;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the trilinear LUT interpolation to an independent reference and covers
 * the structural validation boundaries that the ICC parser relies on.
 */
class IccCmykTransformMutationTest {

    private static final int LAST = IccCmykTransform.LUT_GRID - 1;

    @Test
    void interpolationMatchesReferenceAtInteriorAndEdgeSamples() {
        IccCmykTransform transform = new IccCmykTransform(PdfIccProfiles.compactCmyk());
        byte[] lut = transform.lutBytes();
        int[][] samples = {
            {12, 130, 240},
            {1, 2, 3},
            {100, 101, 102},
            {254, 253, 252},
            {33, 77, 129},
            {200, 50, 99},
            {128, 128, 128},
            {0, 128, 255},
            {255, 0, 128},
            {7, 8, 9},
            {0, 0, 0},
            {255, 255, 255}
        };
        for (int[] sample : samples) {
            int[] actual = new int[4];
            transform.toCmyk(sample[0], sample[1], sample[2], actual);
            assertArrayEquals(reference(lut, sample[0], sample[1], sample[2]), actual,
                    "RGB " + sample[0] + "," + sample[1] + "," + sample[2]);
        }
    }

    @Test
    void clampsOutOfRangeInputBytes() {
        IccCmykTransform transform = new IccCmykTransform(PdfIccProfiles.compactCmyk());
        byte[] lut = transform.lutBytes();
        int[] actual = new int[4];
        transform.toCmyk(-1, 300, 128, actual);
        assertArrayEquals(reference(lut, 0, 255, 128), actual);
    }

    @Test
    void keepsBlackAndWhiteAnchorsAtTheLutCorners() {
        IccCmykTransform transform = new IccCmykTransform(PdfIccProfiles.compactCmyk());
        int[] black = new int[4];
        int[] white = new int[4];
        transform.toCmyk(0, 0, 0, black);
        transform.toCmyk(255, 255, 255, white);
        assertTrue(black[3] >= 240, "black must keep a strong K component: " + black[3]);
        assertTrue(white[3] <= 16, "white must not gain a strong K component: " + white[3]);
    }

    @Test
    void rejectsMalformedIccStructuresAtBoundaries() {
        byte[] valid = PdfIccProfiles.compactCmyk();
        int declared = ByteBuffer.wrap(valid).getInt(0);
        int maxTags = (declared - 132) / 12;

        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(new byte[131]));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withDeclaredSize(valid, 131)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withDeclaredSize(valid, declared + 1)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withMissingAcsp(valid)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withTagCount(valid, 0)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withTagCount(valid, maxTags + 1)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withFirstTag(valid, 131, 1)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withFirstTag(valid, 132, 0)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withFirstTag(valid, declared + 1, 1)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(
                        withFirstTag(valid, 132, declared - 132 + 1)));
        assertThrows(JPDFiumException.class,
                () -> IccCmykTransform.validateIccStructure(withSecondTag(valid, 131, 1)));
    }

    @Test
    void acceptsSrgbSourceProfileAndRejectsComponentMismatch() {
        byte[] srgb = ICC_Profile.getInstance(ColorSpace.CS_sRGB).getData();
        IccCmykTransform transform = new IccCmykTransform(PdfIccProfiles.compactCmyk());
        int[] out = new int[4];
        transform.toCmykFromIcc(srgb, new float[] {0.5f, 0.25f, 0.75f}, out);
        for (int value : out) {
            assertTrue(value >= 0 && value <= 255, "CMYK component out of range: " + value);
        }
        assertTrue(out[0] + out[1] + out[2] + out[3] > 0,
                "sRGB source conversion must produce ink, got all zero");
        assertThrows(JPDFiumException.class,
                () -> transform.toCmykFromIcc(srgb, new float[] {0.5f}, new int[4]));
        assertEquals(4, out.length);
    }

    private static byte[] withDeclaredSize(byte[] source, int size) {
        byte[] copy = source.clone();
        ByteBuffer.wrap(copy).putInt(0, size);
        return copy;
    }

    private static byte[] withMissingAcsp(byte[] source) {
        byte[] copy = source.clone();
        copy[36] = 0;
        return copy;
    }

    private static byte[] withTagCount(byte[] source, int count) {
        byte[] copy = source.clone();
        ByteBuffer.wrap(copy).putInt(128, count);
        return copy;
    }

    private static byte[] withFirstTag(byte[] source, int offset, int size) {
        return withTag(source, 0, offset, size);
    }

    private static byte[] withSecondTag(byte[] source, int offset, int size) {
        return withTag(source, 1, offset, size);
    }

    private static byte[] withTag(byte[] source, int index, int offset, int size) {
        byte[] copy = source.clone();
        ByteBuffer buffer = ByteBuffer.wrap(copy);
        int entry = 132 + index * 12;
        buffer.putInt(entry + 4, offset);
        buffer.putInt(entry + 8, size);
        return copy;
    }

    private static int[] reference(byte[] lut, int r, int g, int b) {
        int ri = clampByte(r);
        int gi = clampByte(g);
        int bi = clampByte(b);
        float fr = ri * (LAST / 255f);
        float fg = gi * (LAST / 255f);
        float fb = bi * (LAST / 255f);
        int r0 = (int) fr;
        int g0 = (int) fg;
        int b0 = (int) fb;
        int r1 = Math.min(r0 + 1, LAST);
        int g1 = Math.min(g0 + 1, LAST);
        int b1 = Math.min(b0 + 1, LAST);
        float dr = fr - r0;
        float dg = fg - g0;
        float db = fb - b0;
        int[] out = new int[4];
        for (int channel = 0; channel < 4; channel++) {
            int i000 = index(r0, g0, b0) + channel;
            int i100 = index(r1, g0, b0) + channel;
            int i010 = index(r0, g1, b0) + channel;
            int i110 = index(r1, g1, b0) + channel;
            int i001 = index(r0, g0, b1) + channel;
            int i101 = index(r1, g0, b1) + channel;
            int i011 = index(r0, g1, b1) + channel;
            int i111 = index(r1, g1, b1) + channel;
            float v000 = lut[i000] & 0xFF;
            float v100 = lut[i100] & 0xFF;
            float v010 = lut[i010] & 0xFF;
            float v110 = lut[i110] & 0xFF;
            float v001 = lut[i001] & 0xFF;
            float v101 = lut[i101] & 0xFF;
            float v011 = lut[i011] & 0xFF;
            float v111 = lut[i111] & 0xFF;
            float v00 = v000 + (v100 - v000) * dr;
            float v10 = v010 + (v110 - v010) * dr;
            float v01 = v001 + (v101 - v001) * dr;
            float v11 = v011 + (v111 - v011) * dr;
            float v0 = v00 + (v10 - v00) * dg;
            float v1 = v01 + (v11 - v01) * dg;
            float value = v0 + (v1 - v0) * db;
            out[channel] = clamp255(value / 255f);
        }
        return out;
    }

    private static int index(int r, int g, int b) {
        return (((r * IccCmykTransform.LUT_GRID) + g) * IccCmykTransform.LUT_GRID + b) * 4;
    }

    private static int clampByte(int value) {
        return Math.max(0, Math.min(255, value));
    }

    private static int clamp255(float value) {
        float scaled = value * 255f + 0.5f;
        if (scaled <= 0f) return 0;
        if (scaled >= 255f) return 255;
        return (int) scaled;
    }
}
