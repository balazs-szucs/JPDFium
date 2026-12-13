package stirling.software.jpdfium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import stirling.software.jpdfium.doc.Signature;
import stirling.software.jpdfium.doc.SignatureDetails;

/**
 * Signing-time (/M) parsing and timestamp classification on the signature
 * records: pure Java readings of the raw strings, no native library needed.
 * The PDFs behind these strings are covered by {@link PdfSignatureDetailsTest}.
 */
class PdfSignatureTimestampsTest {

    private static SignatureDetails details(String subFilter, int kind, String signingTime) {
        return new SignatureDetails(0, "Sig1", true, kind, 0, 0, new long[4], 0, false, true,
                "Adobe.PPKLite", subFilter, null, null, null, null, signingTime, 0);
    }

    private static Signature signature(String subFilter, String signingTime) {
        return new Signature(0, Optional.ofNullable(subFilter), Optional.empty(),
                Optional.ofNullable(signingTime), new byte[0], 0);
    }

    @Test
    void fullDateWithOffsetParsesBothReadings() {
        SignatureDetails d = details("ETSI.CAdES.detached", 0, "D:20261213120000+01'00'");

        assertEquals(OffsetDateTime.of(2026, 12, 13, 12, 0, 0, 0, ZoneOffset.ofHours(1)),
                d.signingTimeOffsetDateTime().orElseThrow());
        assertEquals(LocalDateTime.of(2026, 12, 13, 12, 0),
                d.signingTimeLocalDateTime().orElseThrow());

        Signature s = signature("ETSI.CAdES.detached", "D:20261213120000+01'00'");
        assertEquals(d.signingTimeOffsetDateTime(), s.signingTimeOffsetDateTime());
        assertEquals(d.signingTimeLocalDateTime(), s.signingTimeLocalDateTime());
    }

    @Test
    void zuluAndNegativeOffsetZonesParse() {
        assertEquals(ZoneOffset.UTC,
                details(null, 0, "D:20261213120000Z").signingTimeOffsetDateTime().orElseThrow().getOffset());
        assertEquals(ZoneOffset.UTC,
                details(null, 0, "D:20261213120000Z00'00'").signingTimeOffsetDateTime().orElseThrow().getOffset());

        OffsetDateTime negative = details(null, 0, "D:20261213120000-05'30'")
                .signingTimeOffsetDateTime().orElseThrow();
        assertEquals(ZoneOffset.ofTotalSeconds(-5 * 3600 - 30 * 60), negative.getOffset());
        assertEquals(LocalDateTime.of(2026, 12, 13, 12, 0), negative.toLocalDateTime(), "wall clock as written");
        assertEquals(OffsetDateTime.of(2026, 12, 13, 17, 30, 0, 0, ZoneOffset.UTC),
                negative.withOffsetSameInstant(ZoneOffset.UTC));
    }

    @Test
    void zonelessDatesHaveNoOffsetReading() {
        SignatureDetails d = details(null, 0, "D:20261213120000");

        assertTrue(d.signingTimeOffsetDateTime().isEmpty(), "a zoneless /M is local time, no invented zone");
        assertEquals(LocalDateTime.of(2026, 12, 13, 12, 0), d.signingTimeLocalDateTime().orElseThrow());
    }

    @Test
    void truncatedDatesTakeSpecificationDefaults() {
        assertEquals(LocalDateTime.of(2026, 1, 1, 0, 0),
                details(null, 0, "D:2026").signingTimeLocalDateTime().orElseThrow());
        assertEquals(LocalDateTime.of(2026, 12, 1, 0, 0),
                details(null, 0, "D:202612").signingTimeLocalDateTime().orElseThrow());
        assertEquals(OffsetDateTime.of(2026, 12, 13, 12, 0, 0, 0, ZoneOffset.ofHours(1)),
                details(null, 0, "D:2026121312+01'00'").signingTimeOffsetDateTime().orElseThrow());
    }

    @Test
    void looseZoneSpellingsParse() {
        ZoneOffset plusOne = ZoneOffset.ofHours(1);
        assertEquals(plusOne,
                details(null, 0, "D:20261213120000+01'00").signingTimeOffsetDateTime().orElseThrow().getOffset());
        assertEquals(plusOne,
                details(null, 0, "D:20261213120000+01").signingTimeOffsetDateTime().orElseThrow().getOffset());
        assertEquals(plusOne,
                details(null, 0, "D:20261213120000+0100").signingTimeOffsetDateTime().orElseThrow().getOffset());
    }

    @Test
    void absentOrGarbledDatesParseToEmpty() {
        for (String bad : new String[] {null, "", "not-a-date", "D:20261301000000+01'00'", "D:20261", "D:"}) {
            SignatureDetails d = details(null, 0, bad);
            assertTrue(d.signingTimeOffsetDateTime().isEmpty(), "offset reading of <" + bad + ">");
            assertTrue(d.signingTimeLocalDateTime().isEmpty(), "local reading of <" + bad + ">");
            Signature s = signature(null, bad);
            assertTrue(s.signingTimeOffsetDateTime().isEmpty(), "signature offset reading of <" + bad + ">");
            assertTrue(s.signingTimeLocalDateTime().isEmpty(), "signature local reading of <" + bad + ">");
        }
    }

    @Test
    void documentTimestampClassification() {
        // /Type /DocTimeStamp from the native model.
        assertTrue(details("ETSI.RFC3161", SignatureDetails.KIND_DOC_TIMESTAMP, null).isDocumentTimestamp());
        // The RFC 3161 token type alone (a /Sig-typed dictionary carrying one).
        assertTrue(details("ETSI.RFC3161", SignatureDetails.KIND_SIGNATURE, null).isDocumentTimestamp());
        assertTrue(details(null, SignatureDetails.KIND_DOC_TIMESTAMP, null).isDocumentTimestamp());
        // Ordinary signatures.
        assertFalse(details("ETSI.CAdES.detached", SignatureDetails.KIND_SIGNATURE, null).isDocumentTimestamp());
        assertFalse(details("adbe.pkcs7.detached", SignatureDetails.KIND_SIGNATURE, null).isDocumentTimestamp());
        assertFalse(details(null, SignatureDetails.KIND_SIGNATURE, null).isDocumentTimestamp());

        // The PDFium record has no /Type, so the subfilter is its only signal.
        assertTrue(signature("ETSI.RFC3161", null).isDocumentTimestamp());
        assertFalse(signature("ETSI.CAdES.detached", null).isDocumentTimestamp());
        assertFalse(signature(null, null).isDocumentTimestamp());
    }

    @Test
    void kindAndSubFilterConstantsMatchTheNativeModel() {
        assertEquals(0, SignatureDetails.KIND_SIGNATURE);
        assertEquals(1, SignatureDetails.KIND_DOC_TIMESTAMP);
        assertEquals("ETSI.RFC3161", SignatureDetails.SUBFILTER_ETSI_RFC3161);
        assertEquals("ETSI.CAdES.detached", SignatureDetails.SUBFILTER_ETSI_CADES_DETACHED);
        assertEquals("adbe.pkcs7.detached", SignatureDetails.SUBFILTER_ADBE_PKCS7_DETACHED);
        assertEquals("adbe.pkcs7.sha1", SignatureDetails.SUBFILTER_ADBE_PKCS7_SHA1);
    }
}
