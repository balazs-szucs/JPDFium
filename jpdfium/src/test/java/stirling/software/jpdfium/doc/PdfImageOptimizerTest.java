package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.foreign.MemorySegment;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Random;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.panama.NativeRuntime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.abort;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Pins {@link PdfImageOptimizer#unpackPixels} and the native kernel to identical output. */
class PdfImageOptimizerTest {

    // Ungated: the Java fallback must stay bit-exact when the native kernel is absent or stubbed.
    @Test
    void javaFallbackUnpacksGrayRgbAndCmyk() {
        int[] out = new int[3];
        assertTrue(PdfImageOptimizer.unpackPixels(new byte[] {0x00, 0x7F, (byte) 0xFF}, 3, 1, out));
        assertArrayEquals(new int[] {0xFF000000, 0xFF7F7F7F, 0xFFFFFFFF}, out);

        int[] rgb = new int[2];
        assertTrue(PdfImageOptimizer.unpackPixels(
                new byte[] {0x11, 0x22, 0x33, 0x44, 0x55, 0x66}, 2, 3, rgb));
        assertArrayEquals(new int[] {0xFF112233, 0xFF445566}, rgb);

        int[] cmyk = new int[2];
        assertTrue(PdfImageOptimizer.unpackPixels(
                new byte[] {0, 0, 0, 0, 0, 0, 0, (byte) 0xFF}, 2, 4, cmyk));
        assertArrayEquals(new int[] {0xFFFFFFFF, 0xFF000000}, cmyk);

        assertFalse(PdfImageOptimizer.unpackPixels(new byte[2], 2, 2, new int[2]));
    }

    // Gated: the native symbol returns -99 against the stub, so nativeUnpack returns false there.
    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void nativeUnpackMatchesJavaForGrayRgbAndCmyk() {
        Random rnd = new Random(0x5EED);
        int width = 41;
        int height = 23;
        int pixels = width * height;
        for (int channels : new int[] {1, 3, 4}) {
            byte[] data = new byte[pixels * channels];
            rnd.nextBytes(data);
            int[] expected = new int[pixels];
            assertTrue(PdfImageOptimizer.unpackPixels(data, pixels, channels, expected));

            int[] actual = new int[pixels];
            int format = channels == 1 ? 1 : channels == 3 ? 2 : 3;
            boolean ok = PdfImageOptimizer.nativeUnpack(
                    MemorySegment.ofArray(data), width, height, (long) width * channels,
                    format, actual, pixels);
            if (!NativeRuntime.isFull()) {
                abort("stub natives: unpack kernel unavailable");
            }
            assertTrue(ok, "native unpack failed, channels=" + channels);
            assertArrayEquals(expected, actual, "channels=" + channels);
        }

        // Padded row stride must be honoured (rows advance by src_stride, not width*channels).
        int w = 5;
        int h = 2;
        int stride = w * 3 + 7;
        byte[] padded = new byte[stride * h];
        rnd.nextBytes(padded);
        byte[] tight = new byte[w * h * 3];
        for (int y = 0; y < h; y++) {
            System.arraycopy(padded, y * stride, tight, y * w * 3, w * 3);
        }
        int[] exp = new int[w * h];
        assertTrue(PdfImageOptimizer.unpackPixels(tight, w * h, 3, exp));
        int[] got = new int[w * h];
        boolean ok = PdfImageOptimizer.nativeUnpack(
                MemorySegment.ofArray(padded), w, h, stride, 2, got, w * h);
        if (!NativeRuntime.isFull()) {
            abort("stub natives: unpack kernel unavailable");
        }
        assertTrue(ok, "native unpack failed, padded stride");
        assertArrayEquals(exp, got, "padded stride");
    }

    // JPEG originals are re-encoded as JPEG (not flate RGB) when a quality is supplied.
    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void jpegOriginalsAreReencodedAsJpegWhenDownsampled() throws Exception {
        URL url = PdfImageOptimizerTest.class.getResource("/pdfs/general/irs_1099m.pdf");
        assertNotNull(url, "irs_1099m.pdf test resource missing");
        Path src = Path.of(url.toURI());
        long originalSize = Files.size(src);
        try (PdfDocument doc = PdfDocument.open(src)) {
            // dpi=1 forces every image through the downsample path, so the JPEG branch
            // (re-encode through FPDFImageObj_LoadJpegFileInline) actually runs.
            int rewritten = PdfImageOptimizer.optimize(doc, 1, 60);
            assertTrue(rewritten > 0, "expected at least one image to be rewritten");
            byte[] out = doc.saveBytes();
            assertTrue(out.length > 0, "optimized document must serialize");
            // The input holds one JPEG image; the JPEG branch must keep it a JPEG stream
            // rather than falling back to flate-compressed RGB.
            assertTrue(new String(out, StandardCharsets.ISO_8859_1)
                            .contains("DCTDecode"),
                    "rewritten image must stay a DCTDecode (JPEG) stream");
            assertTrue(out.length <= originalSize,
                    "JPEG re-encode must not inflate the file: "
                            + out.length + " > " + originalSize);
            try (PdfDocument reopened = PdfDocument.open(out)) {
                assertTrue(reopened.pageCount() > 0, "output must still be a valid PDF");
            }
        }
    }

    // JPX-encoded images must be skipped explicitly, even at high effective DPI.
    @Test
    @EnabledIfSystemProperty(named = "jpdfium.integration", matches = "true")
    void jpxGrayImagesAreSkippedExplicitly() throws Exception {
        assumeTrue(PdfImageOptimizer.isSupported(), "image edit bindings unavailable");
        byte[] pdf = pdfWithGrayJpx();
        int[] before;
        try (PdfDocument doc = PdfDocument.open(pdf)) {
            before = renderPixels(doc);
            int rewritten = PdfImageOptimizer.optimize(doc, 96, 50);
            assertEquals(0, rewritten, "JPXDecode image must not be rewritten");
            byte[] out = doc.saveBytes();
            String text = new String(out, StandardCharsets.ISO_8859_1);
            assertTrue(text.contains("JPXDecode"), "output must keep the JPXDecode filter");
            assertFalse(text.contains("DCTDecode"), "output must not re-encode JPX as JPEG");
            try (PdfDocument reopened = PdfDocument.open(out)) {
                assertArrayEquals(before, renderPixels(reopened),
                        "rendered pixels must be unchanged after optimize");
            }
        }
    }

    private static int[] renderPixels(PdfDocument doc) {
        BufferedImage img = doc.renderImage(0, 72);
        assertNotNull(img, "page must render");
        return img.getRGB(0, 0, img.getWidth(), img.getHeight(), null, 0, img.getWidth());
    }

    // Minimal one-page PDF holding a 240x180 lossless gray JPX codestream at 300 dpi.
    private static byte[] pdfWithGrayJpx() throws Exception {
        byte[] codestream = Base64.getMimeDecoder().decode(JPX_GRAY_B64);
        byte[] content = "q 57.6 0 0 43.2 10 10 cm /Im1 Do Q\n".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long[] offsets = new long[6];
        out.write("%PDF-1.5\n".getBytes(StandardCharsets.US_ASCII));
        offsets[1] = out.size();
        out.write("1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n"
                .getBytes(StandardCharsets.US_ASCII));
        offsets[2] = out.size();
        out.write("2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n"
                .getBytes(StandardCharsets.US_ASCII));
        offsets[3] = out.size();
        out.write(("3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                + "/Resources << /XObject << /Im1 4 0 R >> >> /Contents 5 0 R >>\nendobj\n")
                .getBytes(StandardCharsets.US_ASCII));
        offsets[4] = out.size();
        out.write(("4 0 obj\n<< /Type /XObject /Subtype /Image /Width 240 /Height 180 "
                + "/ColorSpace /DeviceGray /BitsPerComponent 8 /Filter /JPXDecode /Length "
                + codestream.length + " >>\nstream\n").getBytes(StandardCharsets.US_ASCII));
        out.write(codestream);
        out.write("\nendstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        offsets[5] = out.size();
        out.write(("5 0 obj\n<< /Length " + content.length + " >>\nstream\n")
                .getBytes(StandardCharsets.US_ASCII));
        out.write(content);
        out.write("endstream\nendobj\n".getBytes(StandardCharsets.US_ASCII));
        long xref = out.size();
        StringBuilder tail = new StringBuilder("xref\n0 6\n0000000000 65535 f \n");
        for (int i = 1; i <= 5; i++) {
            tail.append(String.format("%010d 00000 n %s", offsets[i], "\n"));
        }
        tail.append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        out.write(tail.toString().getBytes(StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    // Lossless 5/3 gray8 codestream (240x180 smooth gradient), OpenJPEG 2.5.
    private static final String JPX_GRAY_B64 = """
/0//UQApAAAAAADwAAAAtAAAAAAAAAAAAAAA8AAAALQAAAAAAAAAAAABBwEB/1IADAAAAAEABQQEAAH/XAATQEBISFBISFBISFBI
SFBISFD/ZAAlAAFDcmVhdGVkIGJ5IE9wZW5KUEVHIHZlcnNpb24gMi41LjT/kAAKAAAAABlxAAH/k9+BoBf4wXYIf3uPxd41w/bn
FhyXJVGw99bodG4neNNvAXG5KHlUcZP8H5fiYKDBYhRoCxqFsY/D6iOH1EkB8hkw1ZZtXoTLAFyfscFwl4bIsJvnbzeatUzn4Crb
bm6CWATAq0w8rp8aHzY56t9OwsTKYGO9VM0mCwdcz5H36S6X9efB+AoW01AwjUgdcFQJomlS2kApuP8F4iW39Ban6D/B89agPh0O
AO1wWmb1RkjE+kJfcfTwC3jCHJhKEDfMMBxWFuJe2890do1sJBgUL3ftEuaDApjf+xEtrGTxO0ALFTYUhcCzlWHBP0yKuceYVS11
xn4bVSQpn6l+3LtKmrI52BGnGBJyqvg+VV9f4fRPjW9xIV01WNu/jebEiTZJpl4dws0wb9NVuE/WMcMQCSOBBkOX4eTteI6ofvE4
lFh42ptMmY42fxUMunvhw4qU1MhmZsd4YRyN0mdiT6UP1Wu08LnCrJ/SEkItpbzIkf6ddjs20Q/B8+uIB3oyAO9NgIk4rhmqeT4t
egCBBzRCQriHeQniopzC5d6w1qib1fTFYxZgASHEjKeZ1XpbrXsBlMRAEQPhlmnZFN7/PTfnkVpShRFN8cqliizs6hv7A1o6g8wd
pl6GeP8f3i0yWHJ+C+uC+LJ7ASsAvdlT6mzNZycQv4rCffOAQBIJPPzCfOxY2bWQM4Y+p/euz5DpCjCqgbN57Wbt8DVuh9BUmsWm
oNJYZDq4/1/E3syn8u9v2MXDG4gsLlJwoT8PScVz2HMnYMQZVPz+HWDAknAjSZ+VUJC9jHJ7SBH+KrZ5KyQILzNqYNVwvPIfSWB3
5erJz1FtNWBZ22FzjwjZqltN4I6KH1l+a8nRXjREOgSh+mOnvALW+RCrukyCKkFnmtCWltXpYUYOFFD2p58uRXKqNPdpXw7qCkSa
2EAad7kVLJIMqRfsM2A/CCgeiGbQPJ47je+bmCtu7Gn8xYviUAX4HSSCh+Lst0kI08Njet59LsPwQNAsrTGIEMdW3VegmpoLiZKa
glXdPRPDFMkRMzanmmV0zIr82iU366PJloe46TN+rG2ULgBQ2aD0TUNFxqGHFf1wWKc0qQXry+rU0/zHx1DTLbzuM6mF5aKY6Hd6
Kyxx8DqnqbyfEugj6/UXk8f7SuGNwPk73QPk7iQB334AqS+lyq0sDmYyyx0QHwryli336ZmCPEdfAYR3uFNtSd8h0T9Z4oUh34ng
1uLPOJVhYhWgJPOzkELWZls6BeQsm1OYcIPqQehF43BCmM/hUPG1zI6jTcXJbV2SbX7ya8NMguCIlL5MB7Nvh7luCeeE5xALZ568
Bt6P9xuXUrrVJd7dOpC9a7PpyDThWCCcSzGdCo9TBSRXgQFZMK+PSHGLX/ozUx9qyYToHvbW0G6B33+Wg+ga3Y8/l075l1WE22Fq
54MxWnjtQzjA4crPm5ZAB4cdqmP+dc3qZY5pwFScM9N00HVwTTg65s/fr66+jpdN9UL06wXsEx5g8R2TO/ENG91HI28zCfcqL3Fp
sH+FsScOqO4GbUo0C2T1NYnW6Ne68JDR+uwAifrR0lzpGajaJd6lm9SaO8vFkuw+w/nhJ+hbRR4zjjPN7EW2c7y1fyQDKYEW2eyM
7NqYWV+Xlk6X2RqokreejqhkPbgy9MRRmW1Lzjn7tzAQY7ZcKoRCzksJl6AklTwTD3t3ARbBWnLp2Xjoz8+cLLbmuGVVxTNFFajV
ubCDkOAZD8rp+MucL1U9qytFnwcrw8FKp2HXYqEgijEItujelmsCa5gcmB+JOotW68KoasCptOV38YPzd5jumP6w41Y2ygFVb1Gj
/Lv44stZFNLajUl6i6lBe5l3bc+GUKhJObmOMzhml9F6ScsD+mkf67cIzxeV5A5qiQQq9btk5ynPGbPTeCiqHaWm5AnJI85rX4PC
T4tB5l3cegipODr1b3HP/y3+q0r9Bbq03t9W0Gnh9m07lAudaNQLzRGEN72b4+tcEtBUpCdYuwqqYoo8ussqDPpN4n5FNbhFsT2z
orcZyBlnNjOupqB0SNUWNj8DuI1AvonWaT4KO3dmLADwSErVE2uypd0pyBhWdWviOyWi3SjKn2I2sXKIA6W0wzNiE+fBH0GMwRKj
M7LwB47arh8geZCRCQZHjwiXNwOBtJ4TslYdSszIkVSpVvWlZqWGHxdZ+lW+42cOIKqhKs49RShX/f73hiOV1wZfYPNjTSjvtOu2
LMYjfnM/PHE4BWpVS9y3Qz2PtFsccG4nMnrQ6UmzQDq3cQ57m2r2fwYn7vOusCtaQmYrC06cA/FiB5wWPes8O2r4WiLCgSReQPbH
Vkf/OFw8WJaSWKVr4PzD1qEkHeKVlasW1Y+3JHGCElJHUWXs7G7QC0TH6MRIkyB4AlRe3ABiJAD1sL3rzht3gK+1tiq3QCWJrMJ4
3FA3f4+G0F/ihJHNY/vDIyiMOnDBvgR5vzlhIZEdJ8clko1Tt4pa6L9epEZdFa8ghe5/iSUuZuQMcU2lNByNJp8IbKifmU5hviRU
PPhA+WBcJs5IAfwNV/BxQCsfUAmUjV6B7Pa5h4ir0PiYfTC8dgzXBqoRR9bJu+0ajSiJWHfCgbpattp+PW2Ewn6+3lsXvxk8gGjG
0woB7jamKJpQd5dSErdpwpPGOrwnjL5S+OdlPuh7Jfegxc07Z995+av3Clr++1VYjiDiPMHchZpYnPhckyRlR8QRs3Hk0LzY48i5
6lHShAAIbT53s4Jl20vicfe7zqLLKeVAfugYubtevNL0AXyn4RyqG1Kua+F7H+OU2pvjufWuIGKD3a+kWurlz9NXejt14euwTu0w
SQiYPcMFpmtYmSMkSweWWIuTDD5iYF5lZbt5Vhj/OpmWiIXRXoGn9Qo1PqLRcbDhlL/bw2Glf1ps5lr9GTnnmtflk8CKR/F5xUQo
ODVQ+Dz/X48r5gtG1sYJ50oRIqZKoyHecD5DtWI222Aej8br3DctB3pSVvV3HsOfO9E8khJsXyUasOMjeHgkhGnYSVabv/8Bpvpx
LShftCI9kNsC7ALLDNL1VC0WeGTenIeKaayxqenwz/dJ2sLvhzz9ZogNHqcrShgdaquXRC2Obv0NX+Au/QL+H3wu9pfh7KwF336u
+2X4e5fw9jYAb99d+2e+1t9iAFVr/yrX9Fttr7HkUMOBcC7m3drraOgVp89N7Fz5lIxE6GY3VJmZA/bj/gifg2C9rgSj+tqatbdC
H+z7lxGSCF8x93wqpmmAzX2Uio04bNeagQX3zer1omRe/a0ceohjVikKQFwJ1V/G5zfoVfChAH7mZ8sl+l2xjHwlcyXale/DhSyF
xq/FTqYMKWn+UaSp3ixXPpkTvCYwOAO5F6sZKanRTljUDBytsarp3HpAtjpeQs6CT9HVbB3w10UVma0HuJZr5zdf8b8yA+eyQH8l
I2uiEclG1ZuDQPXCLM2AqvXETaNXOuIxzRzTqGoQii38KooqykZTcfxfiq1DTEyH013u0CJMg+3ZyE1F23IfuP5hw0/T9p4t6VqB
jSg7sOoMEd/qzqNb2D6+aLPtb7XW+xdiedBnTWHSKWlR17fbq2GqaPZWiLIpzxKp7jXKTohQn93YaWT42VhRYg/aZxF+ns9rq9mJ
otFbYgaaYVlkTRg7IetzSB5KGG2BY/I6wWvc4F9J7SN+swEoQi+D649QeSF+c1esMVK9gqC1O7D7C/bzmmxjfEnIJnO3ZkeRcjBe
oxBfLWwYI4VqGtX9MhIR6YT69SKyEtwucfG53ZaODNA+x/kIA8GX/Qwu5dlXNJgOkWjL/BHnHhhZoLjksK+e5PKxdvXWUkXjHgSP
BdH2EjXUlzqoK3+k7fLffhgKZZLmpp8TsncnZ1Mo3oMSZ9SdX7RsWodfLaFq52cvqvbeoxe467tHb/7cxXr9N1W9zEw6ZZ6GtooU
y6M9Ou0hCnQVvu9sy6q0DEc0aZlCBa6upqZX+2qS0wlZO2bEYFsONT037/Je4j0RMb56c1oynADe5jZP2M25Xk8chYf+s9dsROJP
hQZJYidy03bEpBy8/0mqdxpmsLSlww2xg/VvZB9bxdTxn9B100Jh1I6q4d8S/p2OQ5XU5SqSZbVPVFq3EMZu/H1RP6QBSfF3DeqZ
4rbH/FOKCV++gWb1DOADK3u7acl23/WUetxJxEP3in4oEYR6py7PeWKvDx45CBT3p9XgUAyhucKz1aD/c/sVm3gSLDwhXkrmQVcG
u7xoDoVaqaX8NyKTzuNeavE1pmnpeJcNcX8XlceQbPlsjwkekRZMvZq1n7SPkJ91y2mBXlJ3xXPaITaI09TEdbVEYukyZqfXXi8D
VcC8mBIwbyKxWY7WDjAEtnpIuyHBeBIJkOSe/zWH++/5hY44EX7cBhjnO0Qw+MQ66b9v1o1FHEuSfLgGN1JatUCwUZjY9gOoC3vA
HezTnv7Fdxx1kkJu5eXx9J80bJvH+3iUIt8tH6S1K9wrUFygepTf53C/Z+4dq5/Iyc0saFsnN0P7QmkjWj/Xtrsoy73nc6MVFTgL
FKRjVufIqYBrcvr6z+dynghdQAiqLmr2XEFMyyQiF+3hdZNcfbwZsqMoquYCOgQXWQgc5Qo5L+tyXhhoe9ZgiEjTqekdNk2Xo5mR
Sx9knjtGSptaMeqQjhKRIOWe0ZENYW1mE5SPXvHD4godzU5QfoiR+GSHd2ZX/jzvbyubqddz4SpPn0rYxe7SOWgBRdNUb2Cjmhk+
INePHy4qBmT6gd5vHT35Ll0ckkgK4pjh+D5A84jFECzaQYTRSC1yf4HDyBRDoKlbIXs+ofJG23jeTwwe/2a1iMb+AgFQ2XRphr12
9Zrn0KTjhhJuaAiEmWs0AQRn51E5EU80gQ2WfbMBQEe+uQKV0rYEIpUIMnstODqTLcZ6GaupmDFBTcZPp6xYOQc0Xo0JbbvHBshR
Sn/c5Nx2r1foplsNoB8Ni+7ocOfHHEt9BstAcvitbKDNyHN2/DTlsstqslwrI+/kUYRlYXPecudS7sxCk8HrswQjYzA+T5iASYlw
mDAcj33C++4xC+0Gu/tbKKIZZ6KAwmmEvYrT5pkRUGOtoHR8wlPualqldNvpDpXOWag2o9vUz6Qy8s7PBGUr4L2nht4amklwKu6B
Fle+ubEh4UsNicpwVKVX+ZZOjsJcQ2u58H7ilAZ9xTFr9K6vJmBAq9ByYV0ol1PSjWRSW1/YVXCD9WgGUMJkn/WZeRS5duPEr9ef
T5QG1+F1etmjizpc+/1VU1Ywnr73otqPN8yZ1fXg+zMKX0VSBd7N59ehoJXcBm+XKqCHu7XK+cxa2C6Qp4m8RDZUB3i2tICmHFwZ
3kdh2SG/aC2E2ND4EQqPO1UPBEnxCt1cI2bMpCMRGI+CpMF49+9WtIju5ZSWLcp1i83HlwG84GxbGs3wPVUBQnhymM8k/x/k2EF2
3d28kNzcsgxtjnARCa06A/X5/aX4cB2UGrdTxXiP4NHkeicPLR0jVJUY/CbpLEzD/qBXduVHknf8+EkbarzO0SsQh9+ig1MLVyr0
x9Md3gYBIJG2N2g0ImiDzjl35AxAKIJreMT8WqxD+e7owsSSj3aBgzWcb3krzPKunUayaihnN+XzMXO2DumPqIKE5ukvdg60uuWx
NDp29832eZUtvyqu1IKcMGhZmxVNIMLatFROp9Yttce1ZYr/EApxT52tmI8MFCh37X6lEPOiz+dhNOddYODMzsUhTZPOdrwPiggV
vGDTOV1qTnSJeuOw5SuWcm2GUWIRvS8mziSAaT4uolclxB8Sel2lM5uri0d59+w+mZecZ2rXTd4vpMO4jqxZWanYOxikUH800YZl
oKhimZ/mTcNAIR/TRhYzTku+975F4y1ZWGQGX5HCFkiMEG+jTBGHKiZf7EA7ioxeHoVduYvuqynTctdTgiAb+9Lr3ssZgvq7siRY
bMWSgtEU0f3yx0wJ4s2D977YKlNfOoFaWxcyAdb9g5HXVVElgTxL4zkLNusjwnIpKt4ao0vihiFsAMcAdktgXGuTD/qQ3qNZbtCe
rvpUsowKUwVmH3SeGTxzSNICCLnSwCqeBlVkVdssRZOqvXZQNOUtBlYWel8rKmxxhZJQiZTFFChOJRl6n+33S5ziOf1wGtYkmk5B
3GgV/Ijm6gA8pLG/SuaWcZCtGPT/aUxEfpoWwp9wrlLPkdkSItuGcqJzI7Xp2g2otUoz1O8DXNs740ItnqgfW7M4O2JArVGtkdLO
7IFrAB6N8BtuCxshg/9+h7G63sl8CrbTrkXjYC5PqJGRXqT3K9xxwYOPmnOlby3/eNRHddReDZ7L1n/46fk4vPwYWwJUphJOC9Fj
CA3+zhlh68EbqfnLYANtoTbKxlpgB2u96wrsVxyje1qhUMb2MREa/E0/hdh+1gwsP+EIQn7+yHEUIvfmwpD4JUEOG2e95en2KM9L
SZoPhmapZdhhMbaAY3ywp130ZnMM4twlzgVGiSAvVjYVCneJzpYb9rw2FaRxtiWiG7KuiXznsxPNcOEpGzmAa2iIRvXFUzrD1l0P
a8jFFM9u/xOalO+qHGqqJP7TFWAeNd+5+3zqxDVnzUWTN9NZsjbdHoJuFEFPjoMVK8idB+6X5HR2rFQDryA/+O9dm5Ep4YoADP9Y
27E5bEDJGaszloUQyuuaT8IXKqHspdJXdl/vpXyItdIFLGxVsnAI+ia+XjixULYj3q2ZvQKfeVrRrAAMNqL6SMCaSiHRBMUEWCiA
6aWgX7UgxAV+TVGWBmoFFNqaBHhft44y+B7rdy1VPvD/Nz6MbQrHR7idmH6GJl0e1AIaITCUsdRfTqkg9j3jhyVIYF9n93I9hbEi
JpT53oD/drOWyaC+HMO+NLDzeg80ciSfJz+cKeNQR/KJz8sPGXsHAGT3ytsnkp0FJvY2j8gXErDonNYBHdtP1tPXSNCej0RxMmjr
IXtCHTGBAN7c3Us5chDQhybDPdLLd55XtL3pcak9fwpkaFfniIcvpLWA7AG5F79fadTGNc7aq4ECegy1nFuLbaWt9NwEpBov8jSS
nB2j8w0a8qmS1AcQOCAnrhVoC8Cl7BgDnxL6CcIvPaHA3m5HcLMmM+cXNBNGwqgmx8Zokgk4I6UaDVVUYTkT5GQXRkXfrgzXkGnj
tSOwamnsIpFOxpvQcg494GTHEZqAIZwIqKc+JdQY8eRGzLTLQrxCI5iqqmnlE+3wjWUvsWaXJnKA590xj31E8MtT/0nMugZaAJ+r
VIpvAXYyxUlQ0wbQn1lTHSuD1zMyYRsqNnhd4FkEXct0bh0NkaO5FJDymBTmvWphOo1bbvTW1c4/TcBCIy14riwESSH0/2dSS8YC
bGDVJMp6yv6J74dr9NqiXHc8Y8qGPhULsfyCxtjmfDHiT+sD786qwg7zepKn3aw2aYdcyi1KjyPlzMDXJqjpDIqu8gu/6jhQ+xb7
YE4NikB2fWw4Wl41NZ1z0f20E959HFJKjsv45txHdxVaOyaQSLSVuYiyGWsAdIeRwqg0GjeWgQzPvXmKBH7i72GghZL/Xox8r2ds
gmvDGLNzZSEQWRpPIRIjmnyu8jvo9tfagwpTT9RHPqo7+HUZvEpBrg/gkUJz0JF0y8oEJnFQhjfqh+LqHfmR/T7SPZRd/cjGB8Uk
0PhcOPyeUJZh06jz0PUEcXKFVnchLaf2UWN0My8URtP94DNmMQ7QJsPQol72KcKKbtfFxJmX6pFeT6b8TLOYz+SoravNANjMJVAq
N+U+yCx9/IcOP+LYF2YKc4RBuyNrnhAaKoeJ4vVlkbFFnRFj4Xtbu5FFV6+aVTEwlXNNBR+j5KjNKUQjyZnBdKW4fsejHv8nrgwi
Qwi5J7cVijmjxz3e4HbimK7OWbQY8t7B/wjWz3BUnu2L2y+YNs6+J9IO3wWI4Ldo/4B0timDDYT59pwKbAExbCVGACrT0rcxMSxV
WaXGAMGjtS8xnPvwyOYohCX+mUFzUWsLyxwylRCe9F6ya+0ryV62zxbX0OPo+qh2NScFw4bKB21mv0kdnKwR+v2iBqH446kg85RB
DwFxBe6/HuF3ms6jz/cW5XFpanPQ3mBtFrylDkZgNmARBwQF3WpakdpBvWLUfrvQz5SMPVYdnIZw7IxjcD+T2SRYs3dFpaPHCW00
qg1vziQ/P3m1gWHJ+syZNo8Q32CDeOoRTxNN1Jj+TIx9FbtXUM+3XCalgfbPH7b6f2u3OJr5tVjEE9kehIiu2Z6OEex6EjevdtSC
Odtm+r7QKrVdhaePCZwDjOQyc/CYSPiQh1Wn+VuF/To81ucUEhpNsPM4GVSbcJOa3QWhYcF145WRrPDpCNfC0z0Hg6GZ3QQPE7RF
D8jOzlNw/AdqHMQVkUP4ah6zOlsdzPv3MZ021VlA/ckMLeKC/s96j8ZgavgNAXum7x/uGmr2qUaCefw/Xg7K3iWu263T8Fvc6VVg
7XC1UrKqz4a+pfDZ7viFhjqKvaOOd7Xr/qBW5aj62pzXez3YtRT1shr8hsoPc4nH2/iZKJP+T0Pwb94CO5vttlEACBbbdheZy/Ll
RY3ZdaHBlot1MkNeAYVcpu2GhznmLuIbkmTlJPgwGHvkluSdBZUFUSdAoOD/MK6qqYdg6zUGpE/bdyRUw/306Q4N97174l1TaBhx
NN6aQo9emugKnFofmLNdGdpcnifJzM8f4w7NIQtP1I//2Q==
""";
}
