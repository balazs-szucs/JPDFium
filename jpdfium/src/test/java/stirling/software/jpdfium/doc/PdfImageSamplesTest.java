package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import stirling.software.jpdfium.model.ColorSpaceType;

/**
 * Unit tests for the fallback sample conversion in {@link PdfImageExtractor}
 * (no native library needed): packed BGRA output, bit unpacking, and the
 * depth derivation that copes with the bundled metadata having no
 * bits-per-component field (and a bits-per-pixel that reads 24 for
 * DeviceCMYK/8).
 */
class PdfImageSamplesTest {

    @Test
    void gray8SamplesBecomeGrayBgra() {
        byte[] samples = {(byte) 200, 30};
        byte[] bgra = PdfImageExtractor.samplesToBgra(samples, 2, 1, 8, ColorSpaceType.DEVICE_GRAY);
        assertArrayEquals(new byte[] {
                (byte) 200, (byte) 200, (byte) 200, (byte) 0xFF,
                30, 30, 30, (byte) 0xFF}, bgra);
    }

    @Test
    void gray1BitsAreUnpackedAndScaled() {
        // 0b10110000 -> samples 1,0,1,1 -> 255,0,255,255
        byte[] bgra = PdfImageExtractor.samplesToBgra(new byte[] {(byte) 0xB0}, 3, 1, 1, ColorSpaceType.DEVICE_GRAY);
        assertEquals(255, bgra[0] & 0xFF);
        assertEquals(0, bgra[4] & 0xFF);
        assertEquals(255, bgra[8] & 0xFF);
    }

    @Test
    void rgb8SamplesBecomeBgra() {
        byte[] bgra = PdfImageExtractor.samplesToBgra(new byte[] {10, 20, 30}, 1, 1, 24, ColorSpaceType.DEVICE_RGB);
        assertArrayEquals(new byte[] {30, 20, 10, (byte) 0xFF}, bgra);
    }

    @Test
    void cmyk8SamplesConvertWithNaiveInkMath() {
        // C=0,M=128,Y=255,K=0 -> R=255, G=127, B=0
        byte[] bgra = PdfImageExtractor.samplesToBgra(
                new byte[] {0, (byte) 128, (byte) 255, 0}, 1, 1, 24, ColorSpaceType.DEVICE_CMYK);
        assertArrayEquals(new byte[] {0, 127, (byte) 255, (byte) 0xFF}, bgra);
    }

    @Test
    void cmykDepthIsDerivedFromSampleLengthNotBpp() {
        // Bundled metadata reports bpp=24 for DeviceCMYK/8; 4 bytes/pixel
        // of samples must still be read as 8 bits per component.
        assertEquals(8, PdfImageExtractor.deriveBitsPerComponent(4L * 96 * 72, 96, 72, 4, 24));
        assertEquals(1, PdfImageExtractor.deriveBitsPerComponent(12L * 72, 96, 72, 1, 1));
        assertEquals(8, PdfImageExtractor.deriveBitsPerComponent(3L * 96 * 72, 96, 72, 3, 24));
    }

    @Test
    void unsupportedColorSpacesAreLeftAlone() {
        assertNull(PdfImageExtractor.samplesToBgra(new byte[16], 4, 1, 8, ColorSpaceType.INDEXED));
        assertNull(PdfImageExtractor.samplesToBgra(new byte[16], 4, 1, 8, ColorSpaceType.SEPARATION));
        assertNull(PdfImageExtractor.samplesToBgra(new byte[4], 96, 72, 8, ColorSpaceType.DEVICE_GRAY),
                "samples too short for the declared geometry");
    }

    @Test
    void stridePaddingIsRepacked() {
        // width 2, stride 12 (4 bytes padding per row), 2 rows
        byte[] padded = {
                1, 2, 3, 4, 5, 6, 7, 8, 99, 99, 99, 99,
                9, 10, 11, 12, 13, 14, 15, 16, 99, 99, 99, 99};
        byte[] packed = PdfImageExtractor.repackRows(padded, 2, 2, 12);
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16}, packed);
        assertArrayEquals(padded, PdfImageExtractor.repackRows(padded, 2, 2, 8),
                "already-packed rows pass through untouched");
    }
}
