package stirling.software.jpdfium.doc;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.zip.DeflaterOutputStream;

import javax.imageio.ImageIO;

import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.PdfPage;
import stirling.software.jpdfium.model.ColorSpaceType;

/**
 * Extraction fidelity contract (exp-img audit): the encoded stream is
 * copied byte-for-byte, single-filter DCT/JPX saves are the embedded
 * codestream itself, chained filters never pose as a raw copy, reported
 * metadata is the image's own, form-nested and inline images are found,
 * SMask alpha survives, and a dimension lie is skipped instead of decoded
 * at its declared size.
 */
@EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
class PdfImageExtractionFidelityTest {

    private static final int W = 64;
    private static final int H = 48;

    /**
     * Lossless JPEG 2000 codestream (OpenJPEG, reversible) of the 64x48
     * gray gradient {@code (x*4 + y*5) % 256}.
     */
    private static final String JPX_GRAY_64X48_B64 = """
            /0//UQApAAAAAABAAAAAMAAAAAAAAAAAAAAAQAAAADAAAAAAAAAAAAABBwEB/1IADAAAAAEABQQE
            AAH/XAATQEBISFBISFBISFBISFBISFD/ZAAlAAFDcmVhdGVkIGJ5IE9wZW5KUEVHIHZlcnNpb24g
            Mi41LjT/kAAKAAAAAAJgAAH/k9+AMAdpYBSfv8faCx9oHPzAwAr3MjLnCm3vDCyrx9oZPwDZ+YcA
            GE8ZHHbZFzN6c/J/FMBbimB4i5xPZEWbRR00Q5tdncrCV3QqoxBvx9pFPwIp+ZCANgXn1Xk7vUYV
            zjH5M3KxETGr7t3vsE0y+PQNvv6OZk6tf0y9kZhgUJFpQPyBtR6a8CdwQIUrw2CCig8x/JpZLCOG
            a382LwILru0Du+vtCzcGpQYgF49RMaYoA8IwdvibZTvG/3/H2os/BFn5noBe2pbLjulngOp+cySu
            zvwGK+i2qA9wAIJI3ZqavzFEGdRIIMOOlngM2AT5ZPY5caAY06LoeRBYR3ia66d7yFklDAwHsA1N
            HmrgKOxRltwDILbehMIsPNMIm1azSi5KM8HFY+jA8A0u64MdbgXoh6GoorcnfCQZlQqYtRNZyZKx
            oYWuVxMuwbcRPJVfUvi4V31UqnIx/ed9uOjfCX4uopYuCN7/HxcsJPEcnypo7ihZZVBRljLl1AT2
            AEBNd7Q+eLdVyaXlY9sYx9qLPwTJ+ZaAiFkRU7Ky9Knqv7Ojblu+3/MoXsE97x8ijUDmv/oGmzjO
            fMzBDy07u9R/6wBCJQei7wzKhSBdkEh0OpNxXCi6WQf/f/9/h1Q5IHCym6TvYlMptLtZYPnvETxE
            BY4GOmhCju6xnRcDhYXzQD07lbMdpjk3jyJ3IvqBsF/CXmyPpVouEZHDdNmurPy2xk4p9ticR4tL
            mL0STCj+tFIjWuzsWh3RSdctDN1XDu3NHFPRaRAIAY6maOtILP1P/3//f//Z
            """;

    @TempDir Path tmp;

    @Test
    void dctStreamIsCopiedByteForByte() throws Exception {
        byte[] jpeg = gradientJpeg();
        ExtractedImage img = onlyImage(pdfWithImage(W, H, "DeviceRGB", 8, "DCTDecode", jpeg, null));
        assertArrayEquals(jpeg, img.rawBytes(), "rawBytes must be the embedded JPEG stream verbatim");
        assertEquals(".jpg", img.suggestedExtension());
        assertEquals(List.of("DCTDecode"), img.filterChain());
        Path saved = tmp.resolve("out.jpg");
        img.save(saved);
        assertArrayEquals(jpeg, Files.readAllBytes(saved), "save() must write the JPEG itself, not a re-encode");
        assertEquals(W, img.toBufferedImage().getWidth());
        assertEquals(H, img.toBufferedImage().getHeight());
    }

    @Test
    void jpxStreamIsCopiedByteForByteAndPixelExact() throws Exception {
        byte[] codestream = Base64.getDecoder().decode(JPX_GRAY_64X48_B64.replaceAll("\\s", ""));
        ExtractedImage img = onlyImage(pdfWithImage(W, H, "DeviceGray", 8, "JPXDecode", codestream, null));
        assertArrayEquals(codestream, img.rawBytes(), "rawBytes must be the embedded JPX codestream verbatim");
        assertEquals(".jp2", img.suggestedExtension());
        Path saved = tmp.resolve("out.jp2");
        img.save(saved);
        assertArrayEquals(codestream, Files.readAllBytes(saved), "save() must write the codestream itself");
        BufferedImage bi = img.toBufferedImage();
        assertEquals(90, bi.getRGB(10, 10) & 0xFF, "lossless JPX pixel (10,10) = (10*4+10*5)%256");
        assertEquals(231, bi.getRGB(63, 47) & 0xFF);
    }

    @Test
    void chainedFiltersAreNotPassedOffAsRaw() throws Exception {
        byte[] jpeg = gradientJpeg();
        byte[] chained = ascii85(jpeg);
        ExtractedImage img = onlyImage(pdfWithChainedImage(chained));
        assertEquals(List.of("ASCII85Decode", "DCTDecode"), img.filterChain());
        assertEquals("ASCII85Decode,DCTDecode", img.filter());
        assertEquals(".png", img.suggestedExtension(),
                "a chained stream is not a standalone JPEG file");
        Path saved = tmp.resolve("out.png");
        img.save(saved);
        byte[] savedBytes = Files.readAllBytes(saved);
        assertEquals(0x89, savedBytes[0] & 0xFF, "chained save falls back to a PNG re-encode");
        assertEquals(W, img.toBufferedImage().getWidth(), "pixels still decode through the chain");
    }

    @Test
    void reportedColorSpaceIsTheImagesOwn() throws Exception {
        byte[] cmykSamples = new byte[W * H * 4];
        for (int i = 0; i < cmykSamples.length; i++) cmykSamples[i] = (byte) (i % 251);
        byte[] flate = deflate(cmykSamples);
        ExtractedImage cmyk = onlyImage(pdfWithImage(W, H, "DeviceCMYK", 8, "FlateDecode", flate, null));
        assertEquals(ColorSpaceType.DEVICE_CMYK, cmyk.colorSpace());
        assertArrayEquals(flate, cmyk.rawBytes());

        byte[] gray1 = new byte[(W * H + 7) / 8];
        java.util.Arrays.fill(gray1, (byte) 0xAA);
        ExtractedImage gray = onlyImage(pdfWithImage(W, H, "DeviceGray", 1, "FlateDecode", deflate(gray1), null));
        assertEquals(ColorSpaceType.DEVICE_GRAY, gray.colorSpace());
    }

    @Test
    void imageInsideFormXObjectIsExtracted() throws Exception {
        byte[] rgb = gradientRgb(W, H);
        ExtractedImage img = onlyImage(pdfWithFormNestedImage(rgb));
        assertEquals(W, img.width());
        assertEquals(H, img.height());
        BufferedImage bi = img.toBufferedImage();
        assertEquals(rgbPixel(bi, 10, 10), rgb[10 * 3 + 0] & 0xFF);
        assertArrayEquals(deflate(rgb), img.rawBytes());
    }

    @Test
    void inlineImageIsExtracted() throws Exception {
        ExtractedImage img = onlyImage(pdfWithInlineImage());
        assertEquals(8, img.width());
        assertEquals(8, img.height());
        assertEquals("none", img.filter());
    }

    @Test
    void softMaskAlphaSurvivesExtraction() throws Exception {
        byte[] rgb = new byte[W * H * 3];
        java.util.Arrays.fill(rgb, (byte) 0x33);
        byte[] alpha = new byte[W * H];
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) alpha[y * W + x] = (byte) (x * 255 / (W - 1));
        }
        ExtractedImage img = onlyImage(pdfWithSoftMask(rgb, alpha));
        BufferedImage bi = img.toBufferedImage();
        assertEquals(0, bi.getRGB(0, 10) >>> 24, "left edge (mask sample 0) is transparent");
        assertEquals(255, bi.getRGB(W - 1, 10) >>> 24, "right edge (mask sample 255) is opaque");
        assertEquals(0x33, bi.getRGB(W - 1, 10) & 0xFF);
    }

    @Test
    void dimensionLieIsSkippedNotDecoded() throws Exception {
        byte[] pdf = pdfWithImage(20000, 20000, "DeviceRGB", 8, "FlateDecode",
                deflate(new byte[3000]), null);
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
            List<ExtractedImage> images = PdfImageExtractor.extract(
                    doc.rawHandleForRead(), page.rawHandleForRead(), 0);
            assertTrue(images.isEmpty(), "oversized declared image must be left out: " + images.size());
        }
    }

    // ---- helpers ----

    private static int rgbPixel(BufferedImage bi, int x, int y) {
        return bi.getRGB(x, y) >> 16 & 0xFF;
    }

    private static byte[] gradientRgb(int w, int h) {
        byte[] rgb = new byte[w * h * 3];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int o = (y * w + x) * 3;
                rgb[o] = (byte) (x * 255 / (w - 1));
                rgb[o + 1] = (byte) (y * 255 / (h - 1));
                rgb[o + 2] = (byte) ((x + y) * 255 / (w + h - 2));
            }
        }
        return rgb;
    }

    private static byte[] gradientJpeg() throws IOException {
        BufferedImage image = new BufferedImage(W, H, BufferedImage.TYPE_INT_RGB);
        byte[] rgb = gradientRgb(W, H);
        for (int y = 0; y < H; y++) {
            for (int x = 0; x < W; x++) {
                int o = (y * W + x) * 3;
                image.setRGB(x, y, ((rgb[o] & 0xFF) << 16) | ((rgb[o + 1] & 0xFF) << 8) | (rgb[o + 2] & 0xFF));
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpeg", out));
        return out.toByteArray();
    }

    private static byte[] deflate(byte[] data) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(out)) {
            deflater.write(data);
        }
        return out.toByteArray();
    }

    /** Minimal PDF ASCII85 encoder (no {@code <~} prefix, {@code ~>} terminated). */
    private static byte[] ascii85(byte[] data) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.length; i += 4) {
            int group = Math.min(4, data.length - i);
            long value = 0;
            for (int j = 0; j < 4; j++) {
                value = (value << 8) | (j < group ? data[i + j] & 0xFFL : 0);
            }
            char[] chars = new char[5];
            long v = value;
            for (int j = 4; j >= 0; j--) {
                chars[j] = (char) ('!' + (v % 85));
                v /= 85;
            }
            sb.append(chars, 0, group == 4 ? 5 : group + 1);
        }
        sb.append("~>");
        return sb.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private ExtractedImage onlyImage(byte[] pdf) throws Exception {
        try (PdfDocument doc = PdfDocument.open(pdf); PdfPage page = doc.page(0)) {
            List<ExtractedImage> images = PdfImageExtractor.extract(
                    doc.rawHandleForRead(), page.rawHandleForRead(), 0);
            assertEquals(1, images.size(), "expected exactly one extracted image");
            ExtractedImage img = images.get(0);
            // copy out of the live document scope
            return new ExtractedImage(img.index(), img.pageIndex(), img.objectIndex(), img.width(), img.height(),
                    img.bitsPerPixel(), img.colorSpace(), img.filter(), img.bounds(),
                    img.rawBytes() == null ? null : img.rawBytes().clone(),
                    img.decodedBytes() == null ? null : img.decodedBytes().clone());
        }
    }

    private static void setContent(PDDocument doc, PDPage page, byte[] contentBytes) throws IOException {
        page.setContents(new org.apache.pdfbox.pdmodel.common.PDStream(
                doc, new java.io.ByteArrayInputStream(contentBytes), COSName.FLATE_DECODE));
    }

    private static COSStream imageStream(PDDocument doc, int w, int h, String cs, int bpc,
                                         org.apache.pdfbox.cos.COSBase filter, byte[] streamBytes) throws IOException {
        COSStream image = doc.getDocument().createCOSStream();
        image.setItem(COSName.TYPE, COSName.XOBJECT);
        image.setItem(COSName.SUBTYPE, COSName.IMAGE);
        image.setItem(COSName.WIDTH, org.apache.pdfbox.cos.COSInteger.get(w));
        image.setItem(COSName.HEIGHT, org.apache.pdfbox.cos.COSInteger.get(h));
        image.setItem(COSName.BITS_PER_COMPONENT, org.apache.pdfbox.cos.COSInteger.get(bpc));
        image.setItem(COSName.COLORSPACE, COSName.getPDFName(cs));
        if (filter != null) {
            image.setItem(COSName.FILTER, filter);
        }
        try (var out = image.createRawOutputStream()) {
            out.write(streamBytes);
        }
        return image;
    }

    private static byte[] pdfWithImage(int w, int h, String cs, int bpc, String filter,
                                       byte[] streamBytes, COSStream smask) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            COSStream image = imageStream(doc, w, h, cs, bpc, COSName.getPDFName(filter), streamBytes);
            if (smask != null) image.setItem(COSName.getPDFName("SMask"), smask);
            COSDictionary xobjects = new COSDictionary();
            xobjects.setItem(COSName.getPDFName("Im1"), image);
            PDResources resources = new PDResources();
            resources.getCOSObject().setItem(COSName.XOBJECT, xobjects);
            page.setResources(resources);
            setContent(doc, page, ("q " + w + " 0 0 " + h + " 0 0 cm /Im1 Do Q\n").getBytes(StandardCharsets.US_ASCII));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdfWithChainedImage(byte[] ascii85Jpeg) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            COSArray filters = new COSArray();
            filters.add(COSName.ASCII85_DECODE);
            filters.add(COSName.DCT_DECODE);
            COSStream image = imageStream(doc, W, H, "DeviceRGB", 8, filters, ascii85Jpeg);
            COSDictionary xobjects = new COSDictionary();
            xobjects.setItem(COSName.getPDFName("Im1"), image);
            PDResources resources = new PDResources();
            resources.getCOSObject().setItem(COSName.XOBJECT, xobjects);
            page.setResources(resources);
            setContent(doc, page, ("q " + W + " 0 0 " + H + " 0 0 cm /Im1 Do Q\n").getBytes(StandardCharsets.US_ASCII));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdfWithFormNestedImage(byte[] rgb) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            COSStream image = imageStream(doc, W, H, "DeviceRGB", 8,
                    COSName.FLATE_DECODE, deflate(rgb));
            COSDictionary formXObjects = new COSDictionary();
            formXObjects.setItem(COSName.getPDFName("Im1"), image);
            PDResources formResources = new PDResources();
            formResources.getCOSObject().setItem(COSName.XOBJECT, formXObjects);

            COSStream form = doc.getDocument().createCOSStream();
            form.setItem(COSName.TYPE, COSName.XOBJECT);
            form.setItem(COSName.SUBTYPE, COSName.getPDFName("Form"));
            org.apache.pdfbox.cos.COSArray bbox = new org.apache.pdfbox.cos.COSArray();
            bbox.add(org.apache.pdfbox.cos.COSInteger.ZERO);
            bbox.add(org.apache.pdfbox.cos.COSInteger.ZERO);
            bbox.add(org.apache.pdfbox.cos.COSInteger.get(W));
            bbox.add(org.apache.pdfbox.cos.COSInteger.get(H));
            form.setItem(COSName.BBOX, bbox);
            form.setItem(COSName.RESOURCES, formResources.getCOSObject());
            try (var out = form.createOutputStream(COSName.FLATE_DECODE)) {
                out.write(("q " + W + " 0 0 " + H + " 0 0 cm /Im1 Do Q\n").getBytes(StandardCharsets.US_ASCII));
            }
            COSDictionary xobjects = new COSDictionary();
            xobjects.setItem(COSName.getPDFName("Fm1"), form);
            PDResources resources = new PDResources();
            resources.getCOSObject().setItem(COSName.XOBJECT, xobjects);
            page.setResources(resources);
            setContent(doc, page, "/Fm1 Do\n".getBytes(StandardCharsets.US_ASCII));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdfWithInlineImage() throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            byte[] data = new byte[8 * 8];
            for (int i = 0; i < data.length; i++) data[i] = (byte) (i * 3);
            ByteArrayOutputStream contentBytes = new ByteArrayOutputStream();
            contentBytes.write(("q 8 0 0 8 40 40 cm BI\n/W 8 /H 8 /CS /G /BPC 8 ID\n")
                    .getBytes(StandardCharsets.US_ASCII));
            contentBytes.write(data);
            contentBytes.write("\nEI\nQ\n".getBytes(StandardCharsets.US_ASCII));
            setContent(doc, page, contentBytes.toByteArray());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdfWithSoftMask(byte[] rgb, byte[] alpha) throws IOException {
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(new PDRectangle(612, 792));
            doc.addPage(page);
            COSStream smask = imageStream(doc, W, H, "DeviceGray", 8, COSName.FLATE_DECODE, deflate(alpha));
            COSStream image = imageStream(doc, W, H, "DeviceRGB", 8, COSName.FLATE_DECODE, deflate(rgb));
            image.setItem(COSName.getPDFName("SMask"), smask);
            COSDictionary xobjects = new COSDictionary();
            xobjects.setItem(COSName.getPDFName("Im1"), image);
            PDResources resources = new PDResources();
            resources.getCOSObject().setItem(COSName.XOBJECT, xobjects);
            page.setResources(resources);
            setContent(doc, page, ("q " + W + " 0 0 " + H + " 0 0 cm /Im1 Do Q\n").getBytes(StandardCharsets.US_ASCII));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        }
    }
}
