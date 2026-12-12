package stirling.software.jpdfium.doc;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.OptionalInt;

/**
 * Record representing an embedded file attachment in a PDF document.
 *
 * <p>The first three components are the original record shape. {@code info}
 * carries the file-specification and embedded-file-stream parameter snapshot
 * reported by {@link PdfAttachments} (empty optionals when the underlying
 * dictionary entries are absent or the native build cannot read them); it is
 * not populated by the three-argument constructor.
 *
 * @param index the 0-based index of this attachment in the document's
 *              EmbeddedFiles name tree, or -1 when the file is reached through
 *              a FileAttachment annotation instead of the name tree
 * @param name  the name (filename) of the attachment: the filespec /UF entry
 * @param data  the attachment file content, empty if retrieval failed
 * @param info  parameter snapshot (dates, size, checksum, description, MIME
 *              type, AFRelationship, name-tree key); never {@code null}
 */
public record Attachment(
        int index,
        String name,
        byte[] data,
        Info info
) {
    public Attachment {
        if (info == null) {
            info = Info.EMPTY;
        }
    }

    public Attachment(int index, String name, byte[] data) {
        this(index, name, data, Info.EMPTY);
    }

    public record Info(
            Optional<String> key,
            Optional<String> description,
            Optional<String> mimeType,
            Optional<String> creationDate,
            Optional<String> modDate,
            OptionalInt paramSize,
            Optional<String> checkSum,
            Optional<String> afRelationshipName
    ) {
        public static final Info EMPTY = new Info(
                Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(),
                Optional.empty(), OptionalInt.empty(), Optional.empty(), Optional.empty());

        public Info {
            key = key == null ? Optional.empty() : key;
            description = description == null ? Optional.empty() : description;
            mimeType = mimeType == null ? Optional.empty() : mimeType;
            creationDate = creationDate == null ? Optional.empty() : creationDate;
            modDate = modDate == null ? Optional.empty() : modDate;
            paramSize = paramSize == null ? OptionalInt.empty() : paramSize;
            checkSum = checkSum == null ? Optional.empty() : checkSum;
            afRelationshipName = afRelationshipName == null ? Optional.empty() : afRelationshipName;
        }
    }

    public Optional<String> key() {
        return info.key();
    }

    /** Filespec /Desc, if present */
    public Optional<String> description() {
        return info.description();
    }

    /** Embedded-file stream /Subtype (MIME type), if present */
    public Optional<String> mimeType() {
        return info.mimeType();
    }

    /** /Params /CreationDate raw PDF date string, if present */
    public Optional<String> creationDate() {
        return info.creationDate();
    }

    /** /Params /ModDate raw PDF date string, if present */
    public Optional<String> modDate() {
        return info.modDate();
    }

    public OptionalInt paramSize() {
        return info.paramSize();
    }

    /** /Params /CheckSum normalized to lowercase hex (MD5), if recoverable */
    public Optional<String> checkSumHex() {
        return info.checkSum().flatMap(Attachment::normalizeCheckSum);
    }

    /** Filespec /AFRelationship name, raw, if present and non-empty */
    public Optional<String> afRelationshipName() {
        return info.afRelationshipName().filter(s -> !s.isEmpty());
    }

    public Optional<AfRelationship> afRelationship() {
        return afRelationshipName().flatMap(AfRelationship::fromPdfName);
    }

    /** True when the stored /Params /Size equals the decoded data length */
    public boolean paramSizeMatchesData() {
        return info.paramSize().isPresent() && data != null
                && info.paramSize().getAsInt() == data.length;
    }

    /** True when the stored /Params /CheckSum (MD5) matches the decoded data */
    public boolean checkSumMatchesData() {
        Optional<String> expected = checkSumHex();
        if (expected.isEmpty() || data == null) {
            return false;
        }
        try {
            String actual = HexFormat.of().formatHex(
                    MessageDigest.getInstance("MD5").digest(data));
            return actual.equals(expected.get());
        } catch (NoSuchAlgorithmException e) {
            return false;
        }
    }

    private static Optional<String> normalizeCheckSum(String raw) {
        String s = raw.trim();
        if (s.length() == 34 && s.startsWith("<") && s.endsWith(">")) {
            s = s.substring(1, s.length() - 1);
        }
        if (s.length() == 32 && s.chars().allMatch(c ->
                (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F'))) {
            return Optional.of(s.toLowerCase(java.util.Locale.ROOT));
        }
        if (s.length() == 16 && s.chars().allMatch(c -> c <= 0xFF)) {
            byte[] bytes = new byte[16];
            for (int i = 0; i < 16; i++) {
                bytes[i] = (byte) s.charAt(i);
            }
            return Optional.of(HexFormat.of().formatHex(bytes));
        }
        return Optional.empty();
    }

    /**
     * Returns the file extension of the attachment name, if present.
     */
    public Optional<String> extension() {
        int dot = name.lastIndexOf('.');
        if (dot >= 0 && dot < name.length() - 1) {
            return Optional.of(name.substring(dot + 1));
        }
        return Optional.empty();
    }

    /**
     * Returns true if this attachment has non-empty data.
     */
    public boolean hasData() {
        return data.length > 0;
    }

}
