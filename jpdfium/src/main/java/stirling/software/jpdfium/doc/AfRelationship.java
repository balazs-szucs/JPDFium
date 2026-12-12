package stirling.software.jpdfium.doc;

import java.util.Optional;

public enum AfRelationship {
    SOURCE("Source"),
    DATA("Data"),
    ALTERNATIVE("Alternative"),
    SUPPLEMENT("Supplement"),
    UNSPECIFIED("Unspecified"),
    /** A present but unrecognized relationship name (foreign/custom value) */
    UNKNOWN(null);

    private final String pdfName;

    AfRelationship(String pdfName) {
        this.pdfName = pdfName;
    }

    public String pdfName() {
        return pdfName;
    }

    public static Optional<AfRelationship> fromPdfName(String raw) {
        if (raw == null || raw.isEmpty()) {
            return Optional.empty();
        }
        for (AfRelationship rel : values()) {
            if (rel.pdfName != null && rel.pdfName.equals(raw)) {
                return Optional.of(rel);
            }
        }
        return Optional.of(UNKNOWN);
    }
}
