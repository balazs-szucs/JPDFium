package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.AttachmentBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Manage embedded file attachments in a PDF document.
 *
 * <p>Supports listing, reading, adding, and deleting catalog-level ({@code
 * /EmbeddedFiles} name tree) attachments, and reading/adding the embedded
 * files carried by {@code /FileAttachment} annotations ({@code /FS} file
 * specification + {@code /EF} stream). The two are distinct: an annotation
 * attachment does not appear in {@link #list} and a catalog attachment has
 * no annotation.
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
        MemorySegment attachmentSegment;
        try {
            attachmentSegment = (MemorySegment) AttachmentBindings.FPDFDoc_GetAttachment.invokeExact(rawDocSegment, index);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFDoc_GetAttachment failed", t);
        }

        if (attachmentSegment.equals(MemorySegment.NULL)) {
            throw new IndexOutOfBoundsException("Attachment index " + index + " not found");
        }

        return readAttachment(attachmentSegment, index);
    }

    /**
     * Get the embedded file carried by the {@code /FileAttachment} annotation
     * at {@code annotIndex} on a page: its {@code /FS} file specification
     * (name, {@code /Desc}, {@code /AFRelationship}) and decoded {@code /EF}
     * stream. The returned {@link Attachment#index()} is the annotation index.
     *
     * @param rawPageSegment    raw FPDF_PAGE segment
     * @param annotIndex        0-based annotation index on the page
     * @return the annotation's attachment, or empty if the index is out of
     *         range, the annotation is not a {@code /FileAttachment}, it has
     *         no usable {@code /FS}, or the running build lacks
     *         {@code FPDFAnnot_GetFileAttachment}. An {@code /FS} without an
     *         {@code /EF} stream still returns the attachment, with empty data.
     */
    public static Optional<Attachment> getFromAnnotation(MemorySegment rawPageSegment, int annotIndex) {
        MethodHandle getFileAttachment = AnnotationBindings.FPDFAnnot_GetFileAttachment;
        if (getFileAttachment == null) return Optional.empty();

        MemorySegment annot;
        try {
            annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(
                    rawPageSegment, annotIndex);
        } catch (Throwable t) { throw new JPDFiumException(t); }
        if (annot.equals(MemorySegment.NULL)) return Optional.empty();

        try {
            int subtype;
            try {
                subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (subtype != AnnotationType.FILE_ATTACHMENT.code()) return Optional.empty();

            MemorySegment attachmentSegment;
            try {
                attachmentSegment = (MemorySegment) getFileAttachment.invokeExact(annot);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (attachmentSegment.equals(MemorySegment.NULL)) return Optional.empty();

            return Optional.of(readAttachment(attachmentSegment, annotIndex));
        } finally {
            closeAnnot(annot);
        }
    }

    /**
     * List the embedded files carried by {@code /FileAttachment} annotations
     * on a page, in annotation order. Non-file annotations and file
     * annotations without a usable {@code /FS} contribute nothing.
     *
     * @param rawPageSegment raw FPDF_PAGE segment
     * @return annotation attachments; {@link Attachment#index()} is the
     *         annotation index on the page
     */
    public static List<Attachment> listFromAnnotations(MemorySegment rawPageSegment) {
        int n = PdfAnnotations.count(rawPageSegment);
        if (n <= 0) return Collections.emptyList();
        List<Attachment> result = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            getFromAnnotation(rawPageSegment, i).ifPresent(result::add);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Add an embedded file to the {@code /FileAttachment} annotation at
     * {@code annotIndex}.
     *
     * @param rawDocSegment  raw FPDF_DOCUMENT segment (for the EF stream)
     * @param rawPageSegment raw FPDF_PAGE segment
     * @param annotIndex     0-based annotation index on the page
     * @param name           filename for the attachment
     * @param contents       the file content
     * @return true if the attachment was successfully added; false if the
     *         annotation is not a {@code /FileAttachment} or the running
     *         build lacks {@code FPDFAnnot_AddFileAttachment}
     * @throws IndexOutOfBoundsException if {@code annotIndex} does not exist
     */
    public static boolean addToAnnotation(MemorySegment rawDocSegment, MemorySegment rawPageSegment,
                                          int annotIndex, String name, byte[] contents) {
        MethodHandle addFileAttachment = AnnotationBindings.FPDFAnnot_AddFileAttachment;
        if (addFileAttachment == null) return false;

        MemorySegment annot = openAnnot(rawPageSegment, annotIndex);
        try {
            int subtype;
            try {
                subtype = (int) AnnotationBindings.FPDFAnnot_GetSubtype.invokeExact(annot);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (subtype != AnnotationType.FILE_ATTACHMENT.code()) return false;

            try (Arena arena = Arena.ofConfined()) {
                MemorySegment wideNameSegment = FfmHelper.toWideString(arena, name);
                MemorySegment attachmentSegment;
                try {
                    attachmentSegment = (MemorySegment) addFileAttachment.invokeExact(
                            annot, wideNameSegment);
                } catch (Throwable t) { throw new JPDFiumException(t); }
                if (attachmentSegment.equals(MemorySegment.NULL)) return false;

                MemorySegment dataBufferSegment = arena.allocate(contents.length);
                dataBufferSegment.copyFrom(MemorySegment.ofArray(contents));
                int success;
                try {
                    success = (int) AttachmentBindings.FPDFAttachment_SetFile.invokeExact(
                            attachmentSegment, rawDocSegment, dataBufferSegment,
                            (long) contents.length);
                } catch (Throwable t) { throw new JPDFiumException(t); }
                return success != 0;
            }
        } finally {
            closeAnnot(annot);
        }
    }

    private static MemorySegment openAnnot(MemorySegment rawPageSegment, int annotIndex) {
        MemorySegment annot;
        try {
            annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(
                    rawPageSegment, annotIndex);
        } catch (Throwable t) { throw new JPDFiumException(t); }
        if (annot.equals(MemorySegment.NULL)) {
            throw new IndexOutOfBoundsException("Annotation index " + annotIndex + " not found");
        }
        return annot;
    }

    private static void closeAnnot(MemorySegment annot) {
        try {
            AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
        } catch (Throwable t) { throw new JPDFiumException(t); }
    }

    private static Attachment readAttachment(MemorySegment attachmentSegment, int index) {
        String name = getAttachmentName(attachmentSegment);
        byte[] data = getAttachmentFile(attachmentSegment);
        Optional<String> description =
                getWideStringValue(attachmentSegment, AttachmentBindings.FPDFAttachment_GetDescription);
        Optional<String> subtype =
                getWideStringValue(attachmentSegment, AttachmentBindings.FPDFAttachment_GetSubtype);
        Optional<String> afRelationship =
                getWideStringValue(attachmentSegment, AttachmentBindings.FPDFAttachment_GetAFRelationship);
        return new Attachment(index, name, data, description, subtype, afRelationship);
    }

    /** Two-call wide-string getter; empty when the getter is unbound or the value absent. */
    private static Optional<String> getWideStringValue(MemorySegment attachmentSegment, MethodHandle getter) {
        if (getter == null) return Optional.empty();
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) getter.invokeExact(attachmentSegment, MemorySegment.NULL, 0L);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            if (needed <= 2) return Optional.empty();
            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) getter.invokeExact(attachmentSegment, bufferSegment, needed);
            } catch (Throwable t) { throw new JPDFiumException(t); }
            String value = FfmHelper.fromWideString(bufferSegment, needed);
            return value.isEmpty() ? Optional.empty() : Optional.of(value);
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
