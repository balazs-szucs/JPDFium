package stirling.software.jpdfium.doc;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * Verification-oriented facts about a signature field, read from the EmbedPDF
 * signature model. Complements {@link Signature} with the /ByteRange coverage,
 * the revision the signature seals, and the DocMDP permission it carries.
 *
 * @param index               0-based signature field index
 * @param fieldName           fully qualified field name
 * @param signed              whether the field carries a /V dictionary with /Contents
 * @param kind                {@link #KIND_SIGNATURE} or {@link #KIND_DOC_TIMESTAMP}
 * @param coverage            0 = whole revision, 1 = partial, 2 = malformed
 * @param revisionIndex       revision the signature seals, -1 unless coverage is whole
 * @param byteRange           the four /ByteRange integers, or null when absent
 * @param docMdpPermission    DocMDP permission (1..3), 0 when none
 * @param catalogCertification whether /Perms /DocMDP points at this signature
 * @param revisionChainValid  whether the document's revision chain was valid
 * @param filter              /Filter text
 * @param subFilter           /SubFilter text
 * @param name                /Name text
 * @param reason              /Reason text
 * @param location            /Location text
 * @param contactInfo         /ContactInfo text
 * @param signingTime         /M text (see {@link #signingTimeOffsetDateTime()})
 * @param contentsLength      DER length of /Contents
 */
public record SignatureDetails(
        int index,
        String fieldName,
        boolean signed,
        int kind,
        int coverage,
        int revisionIndex,
        long[] byteRange,
        int docMdpPermission,
        boolean catalogCertification,
        boolean revisionChainValid,
        String filter,
        String subFilter,
        String name,
        String reason,
        String location,
        String contactInfo,
        String signingTime,
        long contentsLength) {

    /** /Type /Sig, or no /Type. */
    public static final int KIND_SIGNATURE = 0;
    /** /Type /DocTimeStamp: an RFC 3161 timestamp token sealing the revision. */
    public static final int KIND_DOC_TIMESTAMP = 1;

    /** /SubFilter of a document timestamp token. */
    public static final String SUBFILTER_ETSI_RFC3161 = "ETSI.RFC3161";
    /** /SubFilter of a PAdES (CAdES) signature. */
    public static final String SUBFILTER_ETSI_CADES_DETACHED = "ETSI.CAdES.detached";
    /** /SubFilter of a detached PKCS#7 signature. */
    public static final String SUBFILTER_ADBE_PKCS7_DETACHED = "adbe.pkcs7.detached";
    /** /SubFilter of a PKCS#7 signature over the SHA-1 digest only. */
    public static final String SUBFILTER_ADBE_PKCS7_SHA1 = "adbe.pkcs7.sha1";

    /** /ByteRange coverage is a whole revision prefix. */
    public static final int COVERAGE_WHOLE_REVISION = 0;
    /** /ByteRange is well-formed but does not describe a revision prefix. */
    public static final int COVERAGE_PARTIAL = 1;
    /** /ByteRange missing or not four valid integers. */
    public static final int COVERAGE_MALFORMED = 2;

    /** Whether this signature covers a complete revision. */
    public boolean coversWholeRevision() {
        return coverage == COVERAGE_WHOLE_REVISION;
    }

    /** /Filter as an Optional. */
    public Optional<String> filterOpt() {
        return filter == null || filter.isEmpty() ? Optional.empty() : Optional.of(filter);
    }

    /** /SubFilter as an Optional. */
    public Optional<String> subFilterOpt() {
        return subFilter == null || subFilter.isEmpty() ? Optional.empty() : Optional.of(subFilter);
    }

    /** /Reason as an Optional. */
    public Optional<String> reasonOpt() {
        return reason == null || reason.isEmpty() ? Optional.empty() : Optional.of(reason);
    }

    /** /M signing time as an Optional. */
    public Optional<String> signingTimeOpt() {
        return signingTime == null || signingTime.isEmpty() ? Optional.empty() : Optional.of(signingTime);
    }

    /**
     * Whether this entry is a document timestamp (an RFC 3161 token) rather
     * than a signature: its /Type is /DocTimeStamp, or its /SubFilter is
     * {@link #SUBFILTER_ETSI_RFC3161} (the token type by definition).
     */
    public boolean isDocumentTimestamp() {
        return kind == KIND_DOC_TIMESTAMP || SUBFILTER_ETSI_RFC3161.equals(subFilter);
    }

    /**
     * The /M signing time with its written zone applied. Empty when /M is
     * absent, garbled, or carries no zone (a zoneless /M is local time; see
     * {@link #signingTimeLocalDateTime()}).
     */
    public Optional<OffsetDateTime> signingTimeOffsetDateTime() {
        return PdfDateParser.toOffsetDateTime(signingTime);
    }

    /**
     * The wall-clock fields of /M exactly as written, with the specification
     * defaults for fields the text omitted (a truncated {@code D:2026} reads
     * as 2026-01-01 midnight). Empty when /M is absent or garbled.
     */
    public Optional<LocalDateTime> signingTimeLocalDateTime() {
        return PdfDateParser.toLocalDateTime(signingTime);
    }
}
