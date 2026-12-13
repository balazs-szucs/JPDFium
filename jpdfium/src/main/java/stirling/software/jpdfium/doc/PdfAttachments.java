package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.AttachmentBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Manage embedded file attachments in a PDF document.
 *
 * <p>Supports listing, reading, adding, and deleting attachments.
 *
 * <pre>{@code
 * try (var doc = PdfDocument.open(Path.of("with-attachments.pdf"))) {
 *     MemorySegment rawDoc = JpdfiumLib.docRawHandle(doc.nativeHandle());
 *     List<Attachment> atts = PdfAttachments.list(rawDoc);
 *     for (Attachment a : atts) {
 *         System.out.printf("  %s (%d bytes)%n", a.name(), a.data().length);
 *     }
 * }
 * }</pre>
 */
public final class PdfAttachments {

    private PdfAttachments() {}

    /**
     * Returns the number of attachments in the document.
     */
    public static int count(MemorySegment rawDocSegment) {
        if (AttachmentBindings.FPDFDoc_GetAttachmentCount == null) {
            return 0;
        }
        try {
            return (int) AttachmentBindings.FPDFDoc_GetAttachmentCount.invokeExact(rawDocSegment);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFDoc_GetAttachmentCount failed", t);
        }
    }

    /**
     * List all attachments in the document.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @return all attachments with name and file data
     */
    public static List<Attachment> list(MemorySegment rawDocSegment) {
        int attachmentCount = count(rawDocSegment);
        if (attachmentCount <= 0) return Collections.emptyList();

        List<Attachment> result = new ArrayList<>(attachmentCount);
        for (int i = 0; i < attachmentCount; i++) {
            result.add(get(rawDocSegment, i));
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Get a specific attachment by index.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @param index         0-based attachment index
     * @return the attachment with name and data
     */
    public static Attachment get(MemorySegment rawDocSegment, int index) {
        MemorySegment attachmentSegment = attachmentSegment(rawDocSegment, index);

        String name = getAttachmentName(attachmentSegment);
        byte[] data = getAttachmentFile(attachmentSegment);
        return new Attachment(index, name, data);
    }

    private static MemorySegment attachmentSegment(MemorySegment rawDocSegment, int index) {
        MemorySegment attachmentSegment;
        try {
            attachmentSegment = (MemorySegment) AttachmentBindings.FPDFDoc_GetAttachment.invokeExact(rawDocSegment, index);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFDoc_GetAttachment failed", t);
        }

        if (attachmentSegment.equals(MemorySegment.NULL)) {
            throw new IndexOutOfBoundsException("Attachment index " + index + " not found");
        }
        return attachmentSegment;
    }

    /**
     * The {@code /AFRelationship} name of an embedded file (for example
     * {@code Source}, {@code Data}, or {@code Alternative}), if the file
     * specification carries one. Empty when the key is absent, when this
     * PDFium build lacks {@code FPDFAttachment_GetAFRelationship}, or when the
     * index is out of range.
     */
    public static Optional<String> afRelationship(MemorySegment rawDocSegment, int index) {
        return wideValue(AttachmentBindings.FPDFAttachment_GetAFRelationship, rawDocSegment, index);
    }

    /**
     * The {@code /Desc} text of an embedded file, if present. Empty when the
     * key is absent, the accessor is unavailable in this PDFium build, or the
     * index is out of range.
     */
    public static Optional<String> description(MemorySegment rawDocSegment, int index) {
        return wideValue(AttachmentBindings.FPDFAttachment_GetDescription, rawDocSegment, index);
    }

    /**
     * The MIME subtype ({@code /Subtype} on the embedded-file stream, for
     * example {@code text/xml}) of an embedded file, if present. Empty when
     * absent, unavailable, or the index is out of range.
     */
    public static Optional<String> subtype(MemorySegment rawDocSegment, int index) {
        return wideValue(AttachmentBindings.FPDFAttachment_GetSubtype, rawDocSegment, index);
    }

    // Buffer for the FPDF_BOOL wide-string getters: 4096 wide chars. Values
    // longer than that are reported absent instead of growing without bound.
    private static final long WIDE_VALUE_BUFFER_BYTES = 8192;

    private static Optional<String> wideValue(MethodHandle getter, MemorySegment rawDocSegment, int index) {
        if (getter == null || rawDocSegment == null
                || rawDocSegment.equals(MemorySegment.NULL)
                || index < 0 || index >= count(rawDocSegment)) {
            return Optional.empty();
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment attachmentSegment = attachmentSegment(rawDocSegment, index);
            MemorySegment buffer = arena.allocate(WIDE_VALUE_BUFFER_BYTES);
            int ok = (int) getter.invokeExact(attachmentSegment, buffer, WIDE_VALUE_BUFFER_BYTES);
            if (ok == 0) {
                return Optional.empty();
            }
            for (long at = 0; at + 1 < WIDE_VALUE_BUFFER_BYTES; at += 2) {
                if (buffer.get(ValueLayout.JAVA_BYTE, at) == 0
                        && buffer.get(ValueLayout.JAVA_BYTE, at + 1) == 0) {
                    String value = FfmHelper.fromWideString(buffer, at + 2);
                    return value.isEmpty() ? Optional.empty() : Optional.of(value);
                }
            }
            return Optional.empty();
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFAttachment wide-value getter failed", t);
        }
    }

    /**
     * Copy every embedded file that the destination does not already have (by
     * name) from the source document, preserving file name, content, and
     * {@code /Desc} text where the native setters exist.
     *
     * <p>Page import ({@code FPDF_ImportPages}) copies page objects and
     * annotations but not the document-level {@code /EmbeddedFiles} name
     * tree, so rebuilding a document page-by-page otherwise drops every
     * attachment that no annotation references. {@code /AFRelationship} and
     * the embedded-file {@code /Subtype} cannot be recreated through the
     * stock PDFium setters (no set-AFRelationship entry point exists in this
     * build), so relationship names on carried-over copies are lost even
     * though the file content survives; read them on the source with
     * {@link #afRelationship} before importing if they matter.
     *
     * @return the number of attachments added to the destination
     */
    public static int copyMissingAttachments(MemorySegment sourceRawDoc, MemorySegment destRawDoc) {
        if (sourceRawDoc == null || destRawDoc == null
                || sourceRawDoc.equals(MemorySegment.NULL)
                || destRawDoc.equals(MemorySegment.NULL)
                || sourceRawDoc.address() == destRawDoc.address()) {
            return 0;
        }
        List<Attachment> source = list(sourceRawDoc);
        if (source.isEmpty()) {
            return 0;
        }
        Set<String> existing = new HashSet<>();
        for (Attachment a : list(destRawDoc)) {
            existing.add(a.name());
        }
        int added = 0;
        for (Attachment att : source) {
            if (existing.contains(att.name())) {
                continue;
            }
            if (!add(destRawDoc, att.name(), att.data())) {
                continue;
            }
            existing.add(att.name());
            added++;
            Optional<String> desc = description(sourceRawDoc, att.index());
            MethodHandle setDesc = AttachmentBindings.FPDFAttachment_SetDescription;
            if (desc.isPresent() && setDesc != null) {
                for (Attachment copy : list(destRawDoc)) {
                    if (copy.name().equals(att.name())) {
                        setDescription(destRawDoc, copy.index(), desc.get());
                        break;
                    }
                }
            }
        }
        return added;
    }

    private static void setDescription(MemorySegment rawDocSegment, int index, String description) {
        MethodHandle setDesc = AttachmentBindings.FPDFAttachment_SetDescription;
        if (setDesc == null) {
            return;
        }
        try (Arena arena = Arena.ofConfined()) {
            int ok = (int) setDesc.invokeExact(attachmentSegment(rawDocSegment, index),
                    FfmHelper.toWideString(arena, description));
            if (ok == 0) {
                throw new JPDFiumException("FPDFAttachment_SetDescription failed");
            }
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFAttachment_SetDescription failed", t);
        }
    }

    /**
     * Add a new attachment to the document.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @param name          filename for the attachment
     * @param contents      the file content
     * @return true if the attachment was successfully added
     */
    public static boolean add(MemorySegment rawDocSegment, String name, byte[] contents) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment wideNameSegment = FfmHelper.toWideString(arena, name);
            MemorySegment attachmentSegment;
            try {
                attachmentSegment = (MemorySegment) AttachmentBindings.FPDFDoc_AddAttachment.invokeExact(rawDocSegment, wideNameSegment);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFDoc_AddAttachment failed", t);
            }

            if (attachmentSegment.equals(MemorySegment.NULL)) {
                return false;
            }

            MemorySegment dataBufferSegment = arena.allocate(contents.length);
            dataBufferSegment.copyFrom(MemorySegment.ofArray(contents));

            int success;
            try {
                success = (int) AttachmentBindings.FPDFAttachment_SetFile.invokeExact(
                        attachmentSegment, rawDocSegment, dataBufferSegment, (long) contents.length);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFAttachment_SetFile failed", t);
            }
            return success != 0;
        }
    }

    /**
     * Delete an attachment by index.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @param index         0-based attachment index
     * @return true if the attachment was successfully deleted
     */
    public static boolean delete(MemorySegment rawDocSegment, int index) {
        try {
            int success = (int) AttachmentBindings.FPDFDoc_DeleteAttachment.invokeExact(rawDocSegment, index);
            return success != 0;
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFDoc_DeleteAttachment failed", t);
        }
    }

    private static String getAttachmentName(MemorySegment attachmentSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) AttachmentBindings.FPDFAttachment_GetName.invokeExact(attachmentSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 2) return "";

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) AttachmentBindings.FPDFAttachment_GetName.invokeExact(attachmentSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return FfmHelper.fromWideString(bufferSegment, needed);
        }
    }

    private static final byte[] EMPTY_BYTES = new byte[0];

    private static byte[] getAttachmentFile(MemorySegment attachmentSegment) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment lengthSegment = arena.allocate(ValueLayout.JAVA_LONG);

            int success;
            try {
                success = (int) AttachmentBindings.FPDFAttachment_GetFile.invokeExact(attachmentSegment,
                        MemorySegment.NULL, 0L, lengthSegment);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }

            long len = lengthSegment.get(ValueLayout.JAVA_LONG, 0);
            if (success == 0 || len <= 0) return EMPTY_BYTES;

            MemorySegment bufferSegment = arena.allocate(len);
            try {
                success = (int) AttachmentBindings.FPDFAttachment_GetFile.invokeExact(attachmentSegment,
                        bufferSegment, len, lengthSegment);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return success != 0 ? bufferSegment.toArray(ValueLayout.JAVA_BYTE) : EMPTY_BYTES;
        }
    }
}
