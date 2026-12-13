package stirling.software.jpdfium.doc;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.Optional;

/**
 * A digital signature in a PDF document.
 *
 * @param index       0-based index of the signature
 * @param subFilter   encoding (e.g., "adbe.pkcs7.detached"; see the
 *                    {@code SUBFILTER_*} constants on {@link SignatureDetails})
 * @param reason      signing reason, if present
 * @param signingTime signing time string as written in /M (a PDF date such as
 *                    {@code D:YYYYMMDDHHmmSS+HH'mm'}; fields after the year may
 *                    be truncated and the zone may be {@code Z}, an offset, or
 *                    absent - see {@link #signingTimeOffsetDateTime()})
 * @param contents    raw DER-encoded signature bytes
 * @param permission  DocMDP permission level (1=no changes, 2=fill/sign, 3=annotate)
 */
public record Signature(
        int index,
        Optional<String> subFilter,
        Optional<String> reason,
        Optional<String> signingTime,
        byte[] contents,
        int permission
) {
    /**
     * Whether this entry is a document timestamp (an RFC 3161 token) rather
     * than a signature, by its /SubFilter being
     * {@link SignatureDetails#SUBFILTER_ETSI_RFC3161}. PDFium reports no /Type
     * for a signature, so this is the only signal on this record; use
     * {@link SignatureDetails#isDocumentTimestamp()} for the /Type reading.
     */
    public boolean isDocumentTimestamp() {
        return subFilter.filter(SignatureDetails.SUBFILTER_ETSI_RFC3161::equals).isPresent();
    }

    /**
     * The /M signing time with its written zone applied. Empty when /M is
     * absent, garbled, or carries no zone (a zoneless /M is local time; see
     * {@link #signingTimeLocalDateTime()}).
     */
    public Optional<OffsetDateTime> signingTimeOffsetDateTime() {
        return PdfDateParser.toOffsetDateTime(signingTime.orElse(null));
    }

    /**
     * The wall-clock fields of /M exactly as written, with the specification
     * defaults for fields the text omitted (a truncated {@code D:2026} reads
     * as 2026-01-01 midnight). Empty when /M is absent or garbled.
     */
    public Optional<LocalDateTime> signingTimeLocalDateTime() {
        return PdfDateParser.toLocalDateTime(signingTime.orElse(null));
    }
}
