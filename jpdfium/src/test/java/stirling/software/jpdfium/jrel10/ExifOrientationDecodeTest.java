package stirling.software.jpdfium.jrel10;

import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.PdfImageIO;
import stirling.software.jpdfium.doc.ExtractedImage;
import stirling.software.jpdfium.internal.ImageCodecs;
import stirling.software.jpdfium.model.ColorSpaceType;
import stirling.software.jpdfium.model.Rect;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * User-supplied JPEGs are transposed by EXIF orientation on decode (as
 * browsers display them); PDF-contained codestreams keep stored pixels.
 */
class ExifOrientationDecodeTest {

    /** 40x20 corner-coded blocks: TL red, TR green, BL blue, BR yellow. */
    private static BufferedImage blocks() {
        BufferedImage img = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 20; y++) {
            for (int x = 0; x < 40; x++) {
                int c = switch ((x >= 20 ? 1 : 0) + (y >= 10 ? 2 : 0)) {
                    case 0 -> 0xFF0000;
                    case 1 -> 0x00C800;
                    case 2 -> 0x0000FF;
                    default -> 0xFFDC00;
                };
                img.setRGB(x, y, c);
            }
        }
        return img;
    }

    private static byte[] jpeg(BufferedImage img) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, "jpeg", baos));
        return baos.toByteArray();
    }

    private static byte[] withOrientation(byte[] jpegBytes, int orientation) {
        // TIFF LE: header + IFD0 with a single Orientation (274) SHORT entry.
        ByteBuffer tiff = ByteBuffer.allocate(8 + 2 + 12 + 4).order(ByteOrder.LITTLE_ENDIAN);
        tiff.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(8);
        tiff.putShort((short) 1);
        tiff.putShort((short) 274).putShort((short) 3).putInt(1).putShort((short) orientation).putShort((short) 0);
        tiff.putInt(0);
        byte[] payload = new byte[6 + tiff.capacity()];
        System.arraycopy(new byte[] {'E', 'x', 'i', 'f', 0, 0}, 0, payload, 0, 6);
        System.arraycopy(tiff.array(), 0, payload, 6, tiff.capacity());
        int segLen = payload.length + 2;
        byte[] out = new byte[jpegBytes.length + 4 + payload.length];
        out[0] = jpegBytes[0];
        out[1] = jpegBytes[1];
        out[2] = (byte) 0xFF;
        out[3] = (byte) 0xE1;
        out[4] = (byte) (segLen >> 8);
        out[5] = (byte) segLen;
        System.arraycopy(payload, 0, out, 6, payload.length);
        System.arraycopy(jpegBytes, 2, out, 6 + payload.length, jpegBytes.length - 2);
        return out;
    }

    private static int corner(BufferedImage img, boolean right, boolean bottom) {
        int ix = Math.max(1, img.getWidth() / 10), iy = Math.max(1, img.getHeight() / 10);
        int x = right ? img.getWidth() - 1 - ix : ix;
        int y = bottom ? img.getHeight() - 1 - iy : iy;
        return img.getRGB(x, y) & 0xFFFFFF;
    }

    // JPEG-tolerant dominant-channel checks on the sampled corner colour.
    private static void assertBlue(int rgb) {
        assertTrue((rgb & 0xFF) > 150 && ((rgb >> 16) & 0xFF) < 120, "expected blue, got " + Integer.toHexString(rgb));
    }

    private static void assertRed(int rgb) {
        assertTrue(((rgb >> 16) & 0xFF) > 150 && ((rgb >> 8) & 0xFF) < 120, "expected red, got " + Integer.toHexString(rgb));
    }

    private static void assertYellow(int rgb) {
        assertTrue(((rgb >> 16) & 0xFF) > 150 && ((rgb >> 8) & 0xFF) > 150 && (rgb & 0xFF) < 120,
                "expected yellow, got " + Integer.toHexString(rgb));
    }

    @Test
    void exif6JpegIsDisplayedUpright() throws Exception {
        byte[] data = withOrientation(jpeg(blocks()), 6);
        BufferedImage img = PdfImageIO.read(data);
        assertEquals(20, img.getWidth());
        assertEquals(40, img.getHeight());
        // Orientation 6 = stored pixels turned 90 CW to show: stored BL (blue) -> TL.
        assertBlue(corner(img, false, false));
        assertRed(corner(img, true, false));
    }

    @Test
    void exif3JpegIsTurnedHalfWay() throws Exception {
        byte[] data = withOrientation(jpeg(blocks()), 3);
        BufferedImage img = PdfImageIO.read(data);
        assertEquals(40, img.getWidth());
        assertEquals(20, img.getHeight());
        assertYellow(corner(img, false, false)); // TL = stored BR after a half turn
    }

    @Test
    void uprightAndMissingExifPassThroughStored() throws Exception {
        BufferedImage plain = PdfImageIO.read(jpeg(blocks()));
        assertEquals(40, plain.getWidth());
        BufferedImage exif1 = PdfImageIO.read(withOrientation(jpeg(blocks()), 1));
        assertEquals(40, exif1.getWidth());
        assertRed(corner(exif1, false, false));
    }

    @Test
    void malformedExifFallsBackToStored() throws Exception {
        byte[] data = withOrientation(jpeg(blocks()), 6);
        data[12] = 'X'; // corrupt TIFF byte-order mark
        BufferedImage img = PdfImageIO.read(data);
        assertEquals(40, img.getWidth());
        assertEquals(20, img.getHeight());
    }

    @Test
    void storedVariantKeepsPdfPixels() throws Exception {
        byte[] data = withOrientation(jpeg(blocks()), 6);
        // Direct stored decode (PDF-contained codestream semantics).
        BufferedImage stored = ImageCodecs.decodeImageStored(data);
        assertEquals(40, stored.getWidth());
        assertEquals(20, stored.getHeight());
        // ExtractedImage fallback decoding rawBytes must also stay stored.
        ExtractedImage img = new ExtractedImage(0, 0, 0, 40, 20, 32, ColorSpaceType.DEVICE_RGB,
                "DCTDecode", new Rect(0, 0, 40, 20), data, null);
        BufferedImage viaFallback = img.toBufferedImage();
        assertEquals(40, viaFallback.getWidth());
        assertEquals(20, viaFallback.getHeight());
    }

    @Test
    void decodeFramesAppliesOrientation() throws Exception {
        byte[] data = withOrientation(jpeg(blocks()), 8);
        List<byte[]> frames = ImageCodecs.decodeFrames(data);
        assertEquals(1, frames.size());
        byte[] f = frames.get(0);
        int w = (f[0] & 0xFF) | ((f[1] & 0xFF) << 8);
        int h = (f[4] & 0xFF) | ((f[5] & 0xFF) << 8);
        assertEquals(20, w);
        assertEquals(40, h);
    }
}
