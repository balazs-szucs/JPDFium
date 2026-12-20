package stirling.software.jpdfium.doc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-JDK tests for {@link PdfSignaturePreflight}, including a minimal DER/X.509/CMS helper
 * that produces cryptographically valid signatures without external libraries or binaries.
 */
class PdfSignaturePreflightTest {

    private static final int CONTENTS_HEX_LEN = 4096;
    private static final String BYTE_RANGE_PLACEHOLDER =
            "0000000000 0000000000 0000000000 0000000000";

    private static SignerMaterial signer;

    @BeforeAll
    static void createSigner() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair pair = generator.generateKeyPair();
        byte[] commonName = der(0x30,
                der(0x31,
                        der(0x30, concat(
                                encodeOid("2.5.4.3"),
                                der(0x0C, "Preflight Test".getBytes(StandardCharsets.UTF_8))))));
        byte[] sha256Rsa = algorithmIdentifier("1.2.840.113549.1.1.11");
        byte[] version = der(0xA0, der(0x02, new byte[] {2}));
        byte[] serial = der(0x02, new byte[] {1});
        byte[] validity = der(0x30, concat(
                der(0x17, "250101000000Z".getBytes(StandardCharsets.US_ASCII)),
                der(0x17, "350101000000Z".getBytes(StandardCharsets.US_ASCII))));
        byte[] publicKeyInfo = pair.getPublic().getEncoded();
        byte[] tbsCertificate = der(0x30, concat(
                version, serial, sha256Rsa, commonName, validity, commonName, publicKeyInfo));
        Signature certSigner = Signature.getInstance("SHA256withRSA");
        certSigner.initSign(pair.getPrivate());
        certSigner.update(tbsCertificate);
        byte[] certSignature = certSigner.sign();
        byte[] signatureBitString = der(0x03, concat(new byte[] {0}, certSignature));
        byte[] certificate = der(0x30, concat(tbsCertificate, sha256Rsa, signatureBitString));
        signer = new SignerMaterial(pair.getPrivate(), certificate, commonName, BigInteger.ONE);
    }

    @Test
    void validDetachedSha256RsaSignaturePasses() throws Exception {
        byte[] pdf = buildSignedPdf();

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(pdf);

        assertFalse(report.hasTrailingBytesAfterEof());
        assertEquals(1, report.revisionCount());
        assertEquals(1, report.signatures().size());
        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertEquals("Signature1", signature.fieldName());
        assertEquals("adbe.pkcs7.detached", signature.subFilter());
        assertEquals("SHA-256", signature.digestAlgorithm());
        assertTrue(signature.byteRangeValid());
        assertTrue(signature.coversWholeRevision());
        assertFalse(signature.hasPostSignatureRevisions());
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.digestStatus());
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.embeddedKeySignatureStatus());
        assertEquals(PdfSignaturePreflight.ShadowRisk.NONE, signature.shadowRisk());
        assertTrue(hasFinding(
                signature.findings(),
                "TRUST_CHAIN_NOT_EVALUATED_EXTERNAL",
                PdfSignaturePreflight.CheckStatus.NOT_EVALUATED_EXTERNAL));
        assertEquals(1, signature.docMdpPermission());
    }

    @Test
    void tamperedByteInSignedRangeFailsDigest() throws Exception {
        byte[] pdf = buildSignedPdf();
        byte[] tampered = pdf.clone();
        int pageMarker = indexOf(tampered, "/MediaBox [0 0 200 200]".getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(pageMarker > 0);
        int digit = indexOf(tampered, "200 200".getBytes(StandardCharsets.ISO_8859_1));
        assertTrue(digit > 0);
        tampered[digit] = '3';

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(tampered);

        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertTrue(signature.byteRangeValid());
        assertEquals(PdfSignaturePreflight.CheckStatus.FAIL, signature.digestStatus());
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.embeddedKeySignatureStatus());
        assertEquals(PdfSignaturePreflight.ShadowRisk.NONE, signature.shadowRisk());
    }

    @Test
    void degenerateOverlappingByteRangeIsInvalid() throws Exception {
        byte[] pdf = buildSignedPdf();
        overwriteByteRange(pdf, 0, 1500, 1000, pdf.length - 1000);

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(pdf);

        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertFalse(signature.byteRangeValid());
        assertFalse(signature.coversWholeRevision());
        assertEquals(PdfSignaturePreflight.CheckStatus.FAIL, signature.digestStatus());
        assertTrue(hasFinding(
                signature.findings(),
                "BYTERANGE_INVALID",
                PdfSignaturePreflight.CheckStatus.FAIL));
    }

    @Test
    void nonZeroTrailingGarbageAfterDerWarns() throws Exception {
        byte[] pdf = buildSignedPdf();
        int contentsToken = findContentsTokenStart(pdf);
        pdf[contentsToken + CONTENTS_HEX_LEN] = 'f';

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(pdf);

        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.digestStatus());
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.embeddedKeySignatureStatus());
        assertTrue(hasFinding(
                signature.findings(),
                "CMS_TRAILING_NONZERO_PADDING",
                PdfSignaturePreflight.CheckStatus.WARNING));
    }

    @Test
    void postSignatureShadowUpdateTriggersDocMdpViolation() throws Exception {
        byte[] base = buildSignedPdf();
        byte[] shadowed = appendShadowUpdate(base);

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(shadowed);

        assertEquals(2, report.revisionCount());
        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertTrue(signature.byteRangeValid());
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.digestStatus());
        assertTrue(signature.hasPostSignatureRevisions());
        assertEquals(1, signature.docMdpPermission());
        assertTrue(hasFinding(
                signature.findings(),
                "POST_SIG_PAGE_OR_CONTENT_MODIFIED",
                PdfSignaturePreflight.CheckStatus.FAIL));
        assertTrue(hasFinding(
                signature.findings(),
                "DOCMDP_VIOLATION",
                PdfSignaturePreflight.CheckStatus.FAIL));
        assertEquals(PdfSignaturePreflight.ShadowRisk.HIGH, signature.shadowRisk());
    }

    @Test
    void trailingBytesAfterFinalEofWarn() throws Exception {
        byte[] pdf = buildSignedPdf();
        byte[] garbage = "trailing-garbage".getBytes(StandardCharsets.ISO_8859_1);
        byte[] extended = new byte[pdf.length + garbage.length];
        System.arraycopy(pdf, 0, extended, 0, pdf.length);
        System.arraycopy(garbage, 0, extended, pdf.length, garbage.length);

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(extended);

        assertTrue(report.hasTrailingBytesAfterEof());
        assertTrue(hasFinding(
                report.documentFindings(),
                "TRAILING_BYTES_AFTER_EOF",
                PdfSignaturePreflight.CheckStatus.WARNING));
        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.digestStatus());
        assertEquals(PdfSignaturePreflight.ShadowRisk.NONE, signature.shadowRisk());
    }

    @Test
    void unsignedPdfHasEmptySignaturesAndCleanReport() {
        byte[] pdf = buildUnsignedPdf();

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(pdf);

        assertEquals(1, report.revisionCount());
        assertFalse(report.hasTrailingBytesAfterEof());
        assertTrue(report.signatures().isEmpty());
        assertTrue(report.documentFindings().isEmpty());
    }

    @Test
    void malformedTruncatedDerFailsCleanly() throws Exception {
        byte[] pdf = buildSignedPdf();
        overwriteContentsHexPrefix(pdf, "30847fffffff");

        PdfSignaturePreflight.PreflightReport report = assertDoesNotThrow(
                () -> PdfSignaturePreflight.inspect(pdf));

        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertEquals(PdfSignaturePreflight.CheckStatus.FAIL, signature.digestStatus());
        assertEquals(PdfSignaturePreflight.CheckStatus.FAIL, signature.embeddedKeySignatureStatus());
        assertTrue(hasFinding(
                signature.findings(),
                "CMS_DER_INVALID",
                PdfSignaturePreflight.CheckStatus.FAIL));
        assertTrue(hasFinding(
                signature.findings(),
                "TRUST_CHAIN_NOT_EVALUATED_EXTERNAL",
                PdfSignaturePreflight.CheckStatus.NOT_EVALUATED_EXTERNAL));
    }

    @Test
    void syntheticFixtureMatchesExpectedReport() throws Exception {
        Path input = resourcePath("/synth/signature-preflight/input.pdf");
        Path expected = resourcePath("/synth/signature-preflight/expected.txt");
        Path readme = resourcePath("/synth/signature-preflight/README.txt");
        assertTrue(Files.size(input) > 0);
        assertTrue(Files.size(expected) > 0);
        assertTrue(Files.size(readme) > 0);

        PdfSignaturePreflight.PreflightReport report = PdfSignaturePreflight.inspect(input);
        String expectedText = Files.readString(expected, StandardCharsets.UTF_8);
        assertTrue(expectedText.contains(
                "digestStatus=" + report.signatures().get(0).digestStatus().name()));
        assertTrue(expectedText.contains(
                "embeddedKeySignatureStatus="
                        + report.signatures().get(0).embeddedKeySignatureStatus().name()));
        assertTrue(expectedText.contains("shadowRisk=" + report.signatures().get(0).shadowRisk().name()));

        assertEquals(1, report.revisionCount());
        assertFalse(report.hasTrailingBytesAfterEof());
        assertEquals(1, report.signatures().size());
        PdfSignaturePreflight.SignatureReport signature = report.signatures().get(0);
        assertTrue(signature.byteRangeValid());
        assertTrue(signature.coversWholeRevision());
        assertFalse(signature.hasPostSignatureRevisions());
        assertEquals("SHA-256", signature.digestAlgorithm());
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.digestStatus());
        assertEquals(PdfSignaturePreflight.CheckStatus.PASS, signature.embeddedKeySignatureStatus());
        assertTrue(hasFinding(
                signature.findings(),
                "TRUST_CHAIN_NOT_EVALUATED_EXTERNAL",
                PdfSignaturePreflight.CheckStatus.NOT_EVALUATED_EXTERNAL));
        assertEquals(PdfSignaturePreflight.ShadowRisk.NONE, signature.shadowRisk());
    }

    // ---------------------------------------------------------------------
    // PDF fixture builders
    // ---------------------------------------------------------------------

    private static byte[] buildSignedPdf() throws Exception {
        StringBuilder builder = new StringBuilder();
        builder.append("%PDF-1.7\n");
        int[] offsets = new int[7];
        appendObject(builder, offsets, 1,
                "<< /Type /Catalog /Pages 2 0 R "
                        + "/AcroForm << /Fields [6 0 R] /SigFlags 3 >> >>");
        appendObject(builder, offsets, 2,
                "<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        appendObject(builder, offsets, 3,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] "
                        + "/Contents 4 0 R /Resources << >> /Annots [6 0 R] >>");
        appendObject(builder, offsets, 4, "<< /Length 0 >>\nstream\n\nendstream");
        appendObject(builder, offsets, 5,
                "<< /Type /Sig /Filter /Adobe.PPKLite /SubFilter /adbe.pkcs7.detached "
                        + "/ByteRange [" + BYTE_RANGE_PLACEHOLDER + "] "
                        + "/Contents <" + "0".repeat(CONTENTS_HEX_LEN) + "> "
                        + "/Reference [ << /Type /SigRef /TransformMethod /DocMDP "
                        + "/TransformParams << /Type /TransformParams /P 1 /V /1.2 >> >> ] >>");
        appendObject(builder, offsets, 6,
                "<< /Type /Annot /Subtype /Widget /FT /Sig /T (Signature1) "
                        + "/Rect [0 0 0 0] /P 3 0 R /V 5 0 R >>");
        int xrefOffset = builder.length();
        builder.append("xref\n0 7\n");
        builder.append("0000000000 65535 f \n");
        for (int i = 1; i <= 6; i++) {
            builder.append(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[i]));
        }
        builder.append("trailer\n<< /Size 7 /Root 1 0 R >>\n");
        builder.append("startxref\n").append(xrefOffset).append("\n%%EOF\n");
        byte[] pdf = builder.toString().getBytes(StandardCharsets.ISO_8859_1);

        int contentsStart = findContentsTokenStart(pdf);
        int contentsEnd = contentsStart + 2 + CONTENTS_HEX_LEN;
        long b0 = 0;
        long b1 = contentsStart;
        long b2 = contentsEnd;
        long b3 = (long) pdf.length - contentsEnd;
        overwriteByteRange(pdf, b0, b1, b2, b3);

        byte[] signedContent = concat(
                Arrays.copyOfRange(pdf, 0, contentsStart),
                Arrays.copyOfRange(pdf, contentsEnd, pdf.length));
        byte[] cms = signDetached(signedContent, signer);
        String hex = toHex(cms);
        assertTrue(hex.length() <= CONTENTS_HEX_LEN);
        byte[] encoded = hex.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(encoded, 0, pdf, contentsStart + 1, encoded.length);
        return pdf;
    }

    private static byte[] buildUnsignedPdf() {
        StringBuilder builder = new StringBuilder();
        builder.append("%PDF-1.7\n");
        int[] offsets = new int[4];
        appendObject(builder, offsets, 1, "<< /Type /Catalog /Pages 2 0 R >>");
        appendObject(builder, offsets, 2, "<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        appendObject(builder, offsets, 3,
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Resources << >> >>");
        int xrefOffset = builder.length();
        builder.append("xref\n0 4\n");
        builder.append("0000000000 65535 f \n");
        for (int i = 1; i <= 3; i++) {
            builder.append(String.format(Locale.ROOT, "%010d 00000 n \n", offsets[i]));
        }
        builder.append("trailer\n<< /Size 4 /Root 1 0 R >>\n");
        builder.append("startxref\n").append(xrefOffset).append("\n%%EOF\n");
        return builder.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] appendShadowUpdate(byte[] base) {
        long previousXref = readLastStartxref(base);
        int baseOffset = base.length;
        StringBuilder update = new StringBuilder();
        update.append('\n');
        int pageOffset = baseOffset + update.length();
        update.append("3 0 obj\n")
                .append("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] ")
                .append("/Contents 7 0 R /Resources << >> >>\n")
                .append("endobj\n");
        int contentOffset = baseOffset + update.length();
        update.append("7 0 obj\n")
                .append("<< /Length 0 >>\nstream\n\nendstream\n")
                .append("endobj\n");
        int xrefOffset = baseOffset + update.length();
        update.append("xref\n");
        update.append("3 1\n")
                .append(String.format(Locale.ROOT, "%010d 00000 n \n", pageOffset));
        update.append("7 1\n")
                .append(String.format(Locale.ROOT, "%010d 00000 n \n", contentOffset));
        update.append("trailer\n")
                .append("<< /Size 8 /Root 1 0 R /Prev ")
                .append(previousXref)
                .append(" >>\n");
        update.append("startxref\n").append(xrefOffset).append("\n%%EOF\n");
        byte[] updateBytes = update.toString().getBytes(StandardCharsets.ISO_8859_1);
        return concat(base, updateBytes);
    }

    private static void appendObject(
            StringBuilder builder, int[] offsets, int number, String body) {
        offsets[number] = builder.length();
        builder.append(number).append(" 0 obj\n")
                .append(body)
                .append("\nendobj\n");
    }

    private static long readLastStartxref(byte[] pdf) {
        byte[] keyword = "startxref".getBytes(StandardCharsets.ISO_8859_1);
        int index = lastIndexOf(pdf, keyword);
        int pos = index + keyword.length;
        while (pos < pdf.length && isWhitespace(pdf[pos])) {
            pos++;
        }
        int start = pos;
        while (pos < pdf.length && pdf[pos] >= '0' && pdf[pos] <= '9') {
            pos++;
        }
        return Long.parseLong(new String(pdf, start, pos - start, StandardCharsets.ISO_8859_1));
    }

    private static int findContentsTokenStart(byte[] pdf) {
        byte[] marker = "/Contents <".getBytes(StandardCharsets.ISO_8859_1);
        int found = indexOf(pdf, marker, 0);
        assertTrue(found >= 0);
        return found + marker.length - 1;
    }

    private static void overwriteByteRange(byte[] pdf, long... values) {
        byte[] marker = "/ByteRange [".getBytes(StandardCharsets.ISO_8859_1);
        int found = indexOf(pdf, marker, 0);
        assertTrue(found >= 0);
        int pos = found + marker.length;
        while (pos < pdf.length && isWhitespace(pdf[pos])) {
            pos++;
        }
        for (long value : values) {
            String token = String.format(Locale.ROOT, "%010d", value);
            byte[] bytes = token.getBytes(StandardCharsets.ISO_8859_1);
            assertEquals(10, bytes.length);
            System.arraycopy(bytes, 0, pdf, pos, 10);
            pos += 10;
            while (pos < pdf.length && isWhitespace(pdf[pos])) {
                pos++;
            }
        }
    }

    private static void overwriteContentsHexPrefix(byte[] pdf, String prefix) {
        int contentsStart = findContentsTokenStart(pdf);
        int hexStart = contentsStart + 1;
        Arrays.fill(pdf, hexStart, hexStart + CONTENTS_HEX_LEN, (byte) '0');
        byte[] prefixBytes = prefix.getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(prefixBytes, 0, pdf, hexStart, prefixBytes.length);
    }

    // ---------------------------------------------------------------------
    // Minimal DER, X.509 certificate, and CMS SignedData builder
    // ---------------------------------------------------------------------

    private record SignerMaterial(
            PrivateKey privateKey,
            byte[] certificateDer,
            byte[] issuerNameDer,
            BigInteger serial) {}

    private static byte[] signDetached(byte[] content, SignerMaterial material) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] contentDigest = digest.digest(content);

        byte[] contentTypeAttribute = attribute(
                "1.2.840.113549.1.9.3", encodeOid("1.2.840.113549.1.7.1"));
        byte[] messageDigestAttribute = attribute(
                "1.2.840.113549.1.9.4", der(0x04, contentDigest));
        List<byte[]> attributes = new ArrayList<>();
        attributes.add(contentTypeAttribute);
        attributes.add(messageDigestAttribute);
        attributes.sort(Arrays::compareUnsigned);
        byte[] attributesContent = concat(attributes.toArray(new byte[0][]));
        byte[] signedAttributesDer = der(0x31, attributesContent);

        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(material.privateKey());
        signature.update(signedAttributesDer);
        byte[] signatureBytes = signature.sign();

        byte[] digestAlgorithm = algorithmIdentifier("2.16.840.1.101.3.4.2.1");
        byte[] signatureAlgorithm = algorithmIdentifier("1.2.840.113549.1.1.11");
        byte[] signerIdentifier = der(0x30, concat(
                material.issuerNameDer(),
                der(0x02, material.serial().toByteArray())));
        byte[] signerInfo = der(0x30, concat(
                der(0x02, new byte[] {1}),
                signerIdentifier,
                digestAlgorithm,
                der(0xA0, attributesContent),
                signatureAlgorithm,
                der(0x04, signatureBytes)));
        byte[] encapContentInfo = der(0x30, encodeOid("1.2.840.113549.1.7.1"));
        byte[] signedData = der(0x30, concat(
                der(0x02, new byte[] {1}),
                der(0x31, digestAlgorithm),
                encapContentInfo,
                der(0xA0, material.certificateDer()),
                der(0x31, signerInfo)));
        return der(0x30, concat(
                encodeOid("1.2.840.113549.1.7.2"),
                der(0xA0, signedData)));
    }

    private static byte[] attribute(String oid, byte[] value) {
        return der(0x30, concat(encodeOid(oid), der(0x31, value)));
    }

    private static byte[] algorithmIdentifier(String oid) {
        return der(0x30, concat(encodeOid(oid), der(0x05, new byte[0])));
    }

    private static byte[] encodeOid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long first = Long.parseLong(parts[0]);
        long second = Long.parseLong(parts[1]);
        writeBase128(out, first * 40 + second);
        for (int i = 2; i < parts.length; i++) {
            writeBase128(out, Long.parseLong(parts[i]));
        }
        return der(0x06, out.toByteArray());
    }

    private static void writeBase128(ByteArrayOutputStream out, long value) {
        int[] digits = new int[10];
        int count = 0;
        long remaining = value;
        do {
            digits[count++] = (int) (remaining & 0x7F);
            remaining >>>= 7;
        } while (remaining > 0);
        for (int i = count - 1; i >= 0; i--) {
            int digit = digits[i];
            if (i > 0) {
                digit |= 0x80;
            }
            out.write(digit);
        }
    }

    private static byte[] der(int tag, byte[] content) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 6);
        out.write(tag);
        int length = content.length;
        if (length < 0x80) {
            out.write(length);
        } else if (length <= 0xFF) {
            out.write(0x81);
            out.write(length);
        } else if (length <= 0xFFFF) {
            out.write(0x82);
            out.write((length >> 8) & 0xFF);
            out.write(length & 0xFF);
        } else {
            out.write(0x83);
            out.write((length >> 16) & 0xFF);
            out.write((length >> 8) & 0xFF);
            out.write(length & 0xFF);
        }
        out.writeBytes(content);
        return out.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        int total = 0;
        for (byte[] part : parts) {
            total += part.length;
        }
        byte[] result = new byte[total];
        int pos = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, result, pos, part.length);
            pos += part.length;
        }
        return result;
    }

    private static String toHex(byte[] data) {
        StringBuilder builder = new StringBuilder(data.length * 2);
        for (byte b : data) {
            int value = b & 0xFF;
            builder.append(Character.forDigit(value >>> 4, 16));
            builder.append(Character.forDigit(value & 0x0F, 16));
        }
        return builder.toString();
    }

    // ---------------------------------------------------------------------
    // Assertion and byte helpers
    // ---------------------------------------------------------------------

    private static boolean hasFinding(
            List<PdfSignaturePreflight.Finding> findings,
            String ruleId,
            PdfSignaturePreflight.CheckStatus status) {
        for (PdfSignaturePreflight.Finding finding : findings) {
            if (finding.ruleId().equals(ruleId) && finding.status() == status) {
                return true;
            }
        }
        return false;
    }

    private static int indexOf(byte[] data, byte[] needle) {
        return indexOf(data, needle, 0);
    }

    private static int indexOf(byte[] data, byte[] needle, int from) {
        int max = data.length - needle.length;
        for (int i = from; i <= max; i++) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOf(byte[] data, byte[] needle) {
        for (int i = data.length - needle.length; i >= 0; i--) {
            boolean match = true;
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    match = false;
                    break;
                }
            }
            if (match) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isWhitespace(byte b) {
        return b == ' ' || b == '\n' || b == '\r' || b == '\t' || b == '\f';
    }

    private static Path resourcePath(String resource) throws Exception {
        return Path.of(Objects.requireNonNull(
                PdfSignaturePreflightTest.class.getResource(resource)).toURI());
    }
}
