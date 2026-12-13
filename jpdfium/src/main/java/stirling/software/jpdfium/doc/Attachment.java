package stirling.software.jpdfium.doc;

import java.util.Optional;

/**
 * Record representing an embedded file attachment in a PDF document.
 *
 * <p>Applies both to catalog-level embedded files (the {@code /EmbeddedFiles}
 * name tree) and to the {@code /FS} + {@code /EF} file specification carried
 * by a {@code /FileAttachment} annotation; only the lookup differs.
 *
 * @param index the 0-based index of this attachment in the document, or the
 *              0-based annotation index on its page for annotation attachments
 * @param name  the name (filename) of the attachment
 * @param data  the attachment file content, empty if retrieval failed or the
 *              file specification has no {@code /EF} stream
 * @param description the file-spec {@code /Desc} entry, if present
 * @param subtype the embedded file's MIME type (the {@code /Subtype} entry of
 *                its {@code /EF} stream), if present
 * @param afRelationship the file-spec {@code /AFRelationship} name
 *                       (e.g. {@code Source}, {@code Data}), if present
 */
public record Attachment(
        int index,
        String name,
        byte[] data,
        Optional<String> description,
        Optional<String> subtype,
        Optional<String> afRelationship
) {
    /** Compatibility constructor: metadata unknown/absent. */
    public Attachment(int index, String name, byte[] data) {
        this(index, name, data, Optional.empty(), Optional.empty(), Optional.empty());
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
