package stirling.software.jpdfium.doc;

import java.awt.color.ColorSpace;
import java.awt.color.ICC_ColorSpace;
import java.awt.color.ICC_Profile;
import java.nio.ByteBuffer;
import java.util.Arrays;

import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * RGB to DeviceCMYK conversion backed by a real ICC profile.
 *
 * <p>The profile is sampled once into a 33x33x33 RGB lookup table. Both vector
 * colours and image pixels go through that same table, so an sRGB fill and an
 * sRGB image pixel with identical components produce identical ink values.
 * The JDK selects the relative-colorimetric B2A1 table for {@code fromCIEXYZ};
 * this class applies black point compensation on that table, matching the
 * LittleCMS/Kura default conversion rather than LittleCMS's perceptual table.
 *
 * <p>Instances are immutable after construction and can be shared between
 * threads. The one-entry source-profile cache is process-wide; it is bounded
 * so a long-lived server does not retain one profile per worker thread.
 */
final class IccCmykTransform {

    /** LUT edge length. 33 gives roughly 8 levels per sRGB byte. */
    static final int LUT_GRID = 33;

    private static final int LUT_LAST = LUT_GRID - 1;
    private static final int LUT_BYTES = LUT_GRID * LUT_GRID * LUT_GRID * 4;

    /** ICC D50 PCS white, the anchor for LittleCMS-style BPC. */
    private static final float D50_X = 0.9642f;
    private static final float D50_Y = 1.0f;
    private static final float D50_Z = 0.8249f;

    private static final Object SOURCE_CACHE_LOCK = new Object();
    private static byte[] cachedSourceIcc;
    private static int cachedSourceComponents;
    private static ICC_ColorSpace cachedSourceSpace;

    private final ColorSpace srgb = ColorSpace.getInstance(ColorSpace.CS_sRGB);
    private final ICC_ColorSpace cmyk;
    private final byte[] lut = new byte[LUT_BYTES];
    private final float[] rgb = new float[3];
    private final float[] bpcScale = new float[3];
    private final float[] bpcOffset = new float[3];

    /** Build from a 4-component CMYK ICC profile. */
    IccCmykTransform(byte[] iccProfile) {
        validateIccStructure(iccProfile);
        ICC_ColorSpace relative;
        ICC_ColorSpace perceptual;
        try {
            relative = new ICC_ColorSpace(ICC_Profile.getInstance(iccProfile));
            perceptual = new ICC_ColorSpace(
                    ICC_Profile.getInstance(perceptualProfile(iccProfile)));
        } catch (IllegalArgumentException e) {
            throw new JPDFiumException("Invalid ICC profile: " + e.getMessage(), e);
        }
        if (relative.getNumComponents() != 4
                || relative.getType() != ColorSpace.TYPE_CMYK) {
            throw new JPDFiumException("ICC profile is not a CMYK profile (components="
                    + relative.getNumComponents() + "); expected 4");
        }
        this.cmyk = relative;
        configureBlackPointCompensation(destinationBlackPoint(perceptual, relative));
        buildLut();
    }

    private void configureBlackPointCompensation(float[] destBlack) {
        float[] d50 = {D50_X, D50_Y, D50_Z};
        for (int i = 0; i < 3; i++) {
            // LittleCMS maps the source black point to the destination black
            // point while holding D50 fixed:
            //   a = (bpOut - D50) / (bpIn - D50)
            //   b = -D50 * (bpOut - bpIn) / (bpIn - D50)
            // sRGB's relative black point is zero, so bpIn = 0.
            float denominator = -d50[i];
            bpcScale[i] = (destBlack[i] - d50[i]) / denominator;
            bpcOffset[i] = -d50[i] * destBlack[i] / denominator;
        }
    }

    /**
     * Adobe/LittleCMS output black point: Lab(0,0,0) through the perceptual
     * B2A0 table, then back through the relative A2B1 table, clipped to L* 50
     * and forced neutral. This reproduces cmsDetectDestinationBlackPoint().
     */
    private static float[] destinationBlackPoint(ICC_ColorSpace perceptual,
                                                 ICC_ColorSpace relative) {
        float[] device = perceptual.fromCIEXYZ(new float[] {0f, 0f, 0f});
        float[] xyz = relative.toCIEXYZ(device);
        double[] lab = xyzToLab(xyz[0], xyz[1], xyz[2]);
        if (lab[0] > 50) lab[0] = 50;
        if (lab[0] < 0) lab[0] = 0;
        lab[1] = 0;
        lab[2] = 0;
        return labToXyz(lab[0], lab[1], lab[2]);
    }

    private void applyBlackPointCompensation(float[] xyz) {
        for (int i = 0; i < 3; i++) {
            xyz[i] = xyz[i] * bpcScale[i] + bpcOffset[i];
        }
    }

    private void buildLut() {
        int index = 0;
        for (int r = 0; r < LUT_GRID; r++) {
            rgb[0] = r / (float) LUT_LAST;
            for (int g = 0; g < LUT_GRID; g++) {
                rgb[1] = g / (float) LUT_LAST;
                for (int b = 0; b < LUT_GRID; b++) {
                    rgb[2] = b / (float) LUT_LAST;
                    float[] xyz = srgb.toCIEXYZ(rgb);
                    applyBlackPointCompensation(xyz);
                    float[] device = cmyk.fromCIEXYZ(xyz);
                    for (int c = 0; c < 4; c++) {
                        lut[index++] = (byte) clamp255(device[c]);
                    }
                }
            }
        }
    }

    /** Convert one sRGB triple into CMYK using the shared LUT. */
    void toCmyk(int r, int g, int b, int[] out) {
        int ri = clampByte(r);
        int gi = clampByte(g);
        int bi = clampByte(b);
        for (int c = 0; c < 4; c++) {
            out[c] = interpolate(ri, gi, bi, c);
        }
    }

    /**
     * Convert raw source-ICC components through the source profile into the
     * target CMYK profile. The source is first mapped to sRGB, exactly like
     * PDFium's image rendering, then passed through the same LUT.
     */
    void toCmykFromIcc(byte[] sourceIcc, float[] components, int[] out) {
        ICC_ColorSpace source = staticSourceSpace(sourceIcc, components.length);
        float[] xyz = source.toCIEXYZ(components);
        if (components.length == 1 || components.length == 4) {
            // Gray and CMYK source profiles already carry ink information.
            // Round-tripping them through sRGB would turn a pure K black into
            // four-colour black, so map directly into the target profile.
            applyBlackPointCompensation(xyz);
            float[] device = cmyk.fromCIEXYZ(xyz);
            for (int i = 0; i < 4; i++) {
                out[i] = clamp255(device[i]);
            }
            return;
        }
        float[] sourceRgb = srgb.fromCIEXYZ(xyz);
        toCmyk(clamp255(sourceRgb[0]), clamp255(sourceRgb[1]), clamp255(sourceRgb[2]), out);
    }

    /** Immutable LUT bytes for the native image pass: RGBRGB... in grid order. */
    byte[] lutBytes() {
        return lut.clone();
    }

    static int lutGrid() {
        return LUT_GRID;
    }

    /**
     * Convert raw source-ICC components to CMYK without a target profile:
     * source ICC -> sRGB -> profile-free GCR.
     */
    static void sourceToCmyk(byte[] sourceIcc, float[] components,
                             boolean extractBlack, int[] out) {
        ICC_ColorSpace source = staticSourceSpace(sourceIcc, components.length);
        float[] xyz = source.toCIEXYZ(components);
        ColorSpace srgb = ColorSpace.getInstance(ColorSpace.CS_sRGB);
        float[] rgb = srgb.fromCIEXYZ(xyz);
        int r = clamp255(rgb[0]);
        int g = clamp255(rgb[1]);
        int b = clamp255(rgb[2]);
        PdfColorConverter.rgbToCmyk(r, g, b, extractBlack, out);
    }

    private int interpolate(int r, int g, int b, int channel) {
        float fr = r * (LUT_LAST / 255f);
        float fg = g * (LUT_LAST / 255f);
        float fb = b * (LUT_LAST / 255f);
        int r0 = (int) fr;
        int g0 = (int) fg;
        int b0 = (int) fb;
        int r1 = Math.min(r0 + 1, LUT_LAST);
        int g1 = Math.min(g0 + 1, LUT_LAST);
        int b1 = Math.min(b0 + 1, LUT_LAST);
        float dr = fr - r0;
        float dg = fg - g0;
        float db = fb - b0;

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
        return clamp255(value / 255f);
    }

    private static int index(int r, int g, int b) {
        return (((r * LUT_GRID) + g) * LUT_GRID + b) * 4;
    }

    private static double labF(double t) {
        final double epsilon = 216.0 / 24389.0;
        final double kappa = 24389.0 / 27.0;
        return t > epsilon ? Math.cbrt(t) : (kappa * t + 16.0) / 116.0;
    }

    private static double labInverseF(double t) {
        final double epsilon = 216.0 / 24389.0;
        final double kappa = 24389.0 / 27.0;
        double cube = t * t * t;
        return cube > epsilon ? cube : (116.0 * t - 16.0) / kappa;
    }

    private static double[] xyzToLab(float x, float y, float z) {
        double fx = labF(x / D50_X);
        double fy = labF(y / D50_Y);
        double fz = labF(z / D50_Z);
        return new double[] {116.0 * fy - 16.0, 500.0 * (fx - fy), 200.0 * (fy - fz)};
    }

    private static float[] labToXyz(double l, double a, double b) {
        double fy = (l + 16.0) / 116.0;
        double fx = fy + a / 500.0;
        double fz = fy - b / 200.0;
        return new float[] {
            (float) (D50_X * labInverseF(fx)),
            (float) (D50_Y * labInverseF(fy)),
            (float) (D50_Z * labInverseF(fz))
        };
    }

    /**
     * Return a copy with the B2A0 and B2A1 payloads swapped. The JDK's
     * fromCIEXYZ path selects the B2A1 table; the swap exposes the perceptual
     * B2A0 table, which {@link #destinationBlackPoint} needs for the round trip
     * LittleCMS uses to detect the output black point.
     */
    private static byte[] perceptualProfile(byte[] icc) {
        byte[] copy = icc.clone();
        ByteBuffer buffer = ByteBuffer.wrap(copy);
        int tagCount = buffer.getInt(128);
        int b2a0 = -1;
        int b2a1 = -1;
        for (int i = 0; i < tagCount; i++) {
            int entry = 132 + i * 12;
            int signature = buffer.getInt(entry);
            if (signature == 0x42324130) { // B2A0
                b2a0 = entry;
            } else if (signature == 0x42324131) { // B2A1
                b2a1 = entry;
            }
        }
        if (b2a0 >= 0 && b2a1 >= 0) {
            int offset0 = buffer.getInt(b2a0 + 4);
            int size0 = buffer.getInt(b2a0 + 8);
            int offset1 = buffer.getInt(b2a1 + 4);
            int size1 = buffer.getInt(b2a1 + 8);
            buffer.putInt(b2a0 + 4, offset1);
            buffer.putInt(b2a0 + 8, size1);
            buffer.putInt(b2a1 + 4, offset0);
            buffer.putInt(b2a1 + 8, size0);
        }
        return copy;
    }

    /**
     * Reject malformed ICC bytes before handing them to the JDK. This mirrors
     * the native IccComponentCount structural checks and keeps a hostile
     * profile out of {@link ICC_Profile#getInstance(byte[])}.
     */
    static void validateIccStructure(byte[] icc) {
        if (icc == null || icc.length < 132) {
            throw new JPDFiumException("Invalid ICC profile: too short");
        }
        ByteBuffer buffer = ByteBuffer.wrap(icc);
        long declared = Integer.toUnsignedLong(buffer.getInt(0));
        if (declared < 132 || declared > icc.length) {
            throw new JPDFiumException("Invalid ICC profile: bad declared size");
        }
        if (icc[36] != 'a' || icc[37] != 'c' || icc[38] != 's' || icc[39] != 'p') {
            throw new JPDFiumException("Invalid ICC profile: missing acsp signature");
        }
        long tagCount = Integer.toUnsignedLong(buffer.getInt(128));
        if (tagCount == 0 || tagCount > (declared - 132) / 12) {
            throw new JPDFiumException("Invalid ICC profile: bad tag table");
        }
        for (long i = 0; i < tagCount; i++) {
            int entry = 132 + (int) i * 12;
            long offset = Integer.toUnsignedLong(buffer.getInt(entry + 4));
            long size = Integer.toUnsignedLong(buffer.getInt(entry + 8));
            if (size == 0 || offset < 132 || offset > declared || size > declared - offset) {
                throw new JPDFiumException("Invalid ICC profile: tag outside profile");
            }
        }
    }

    private static ICC_ColorSpace staticSourceSpace(byte[] sourceIcc, int expectedComponents) {
        validateIccStructure(sourceIcc);
        synchronized (SOURCE_CACHE_LOCK) {
            if (cachedSourceSpace != null
                    && cachedSourceComponents == expectedComponents
                    && Arrays.equals(cachedSourceIcc, sourceIcc)) {
                return cachedSourceSpace;
            }
        }
        ICC_Profile profile;
        try {
            profile = ICC_Profile.getInstance(sourceIcc);
        } catch (IllegalArgumentException e) {
            throw new JPDFiumException("Invalid source ICC profile: " + e.getMessage(), e);
        }
        if (profile.getNumComponents() != expectedComponents) {
            throw new JPDFiumException("Source ICC component count mismatch: profile="
                    + profile.getNumComponents() + " components=" + expectedComponents);
        }
        ICC_ColorSpace space = new ICC_ColorSpace(profile);
        synchronized (SOURCE_CACHE_LOCK) {
            cachedSourceIcc = sourceIcc.clone();
            cachedSourceComponents = expectedComponents;
            cachedSourceSpace = space;
        }
        return space;
    }

    private static int clampByte(int v) {
        if (v <= 0) return 0;
        if (v >= 255) return 255;
        return v;
    }

    private static int clamp255(float v) {
        float scaled = v * 255f + 0.5f;
        if (scaled <= 0f) return 0;
        if (scaled >= 255f) return 255;
        return (int) scaled;
    }
}
