package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.AnnotationBindings;
import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.AttachmentBindings;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import stirling.software.jpdfium.exception.JPDFiumException;

/**
 * Manage embedded file attachments in a PDF document.
 *
 * <p>Supports listing (with file-specification and {@code /EF/F} stream
 * parameter snapshots: name-tree key, description, MIME type, creation/mod
 * dates, stored size, checksum, AFRelationship), reading, adding, replacing
 * content in place, deleting, and FileAttachment-annotation linkage.
 *
 * <p>{@code /AFRelationship} is read-only: neither upstream PDFium nor the
 * EmbedPDF fork exposes a setter for it, so {@link Attachment#afRelationship()}
 * reports the stored value but this class cannot change it.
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

    public static final int PARAM_TYPE_UNKNOWN = 0;
    public static final int PARAM_TYPE_BOOLEAN = 1;
    public static final int PARAM_TYPE_NUMBER = 2;
    public static final int PARAM_TYPE_STRING = 3;
    public static final int PARAM_TYPE_NAME = 4;

    private static final DateTimeFormatter PDF_DATE =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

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
     * List all attachments in the document, in EmbeddedFiles name-tree order
     * (sorted by name-tree key, not insertion order).
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @return all attachments with name, data and parameter snapshot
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
     * @return the attachment with name, data and parameter snapshot
     */
    public static Attachment get(MemorySegment rawDocSegment, int index) {
        MemorySegment attachmentSegment = attachmentAt(rawDocSegment, index);
        return snapshot(index, attachmentSegment, rawDocSegment);
    }

    private static MemorySegment attachmentAt(MemorySegment rawDocSegment, int index) {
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

    private static Attachment snapshot(int index, MemorySegment attachmentSegment,
                                       MemorySegment rawDocSegment) {
        String name = getAttachmentName(attachmentSegment);
        byte[] data = getAttachmentFile(attachmentSegment);
        Attachment.Info info = readInfo(attachmentSegment, rawDocSegment, index);
        return new Attachment(index, name, data, info);
    }

    private static Attachment.Info readInfo(MemorySegment att, MemorySegment rawDoc, int index) {
        Optional<String> key = Optional.empty();
        if (rawDoc != null && index >= 0) {
            key = readAttachmentKey(rawDoc, index);
        }
        return new Attachment.Info(
                key,
                readWideNoKey(att, AttachmentBindings.FPDFAttachment_GetDescription),
                readWideNoKey(att, AttachmentBindings.FPDFAttachment_GetSubtype),
                getParamString(att, "CreationDate"),
                getParamString(att, "ModDate"),
                getParamInt(att, "Size"),
                getParamString(att, "CheckSum"),
                readWideNoKey(att, AttachmentBindings.FPDFAttachment_GetAFRelationship));
    }

    /**
     * Add a new attachment to the document.
     *
     * <p>PDFium's {@code FPDFAttachment_SetFile} stamps /CreationDate, /Size
     * and /CheckSum but no /ModDate; this method additionally stamps /ModDate
     * (same local-time PDF format) so a freshly added file carries the full
     * parameter set qpdf/pikepdf write. Fails (returns {@code false}) when the
     * name is empty or a file with that name-tree key already exists.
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
            return setFileAndModDate(attachmentSegment, rawDocSegment, arena, contents, null);
        }
    }

    public static boolean replaceFile(MemorySegment rawDocSegment, int index, byte[] contents) {
        MemorySegment att = attachmentAt(rawDocSegment, index);
        Optional<String> oldModDate = getParamString(att, "ModDate");
        Optional<String> oldSubtype = readWideNoKey(att, AttachmentBindings.FPDFAttachment_GetSubtype);
        try (Arena arena = Arena.ofConfined()) {
            boolean ok = setFile(att, rawDocSegment, arena, contents);
            if (!ok) {
                return false;
            }
            if (oldSubtype.isPresent() && AttachmentBindings.EPDFAttachment_SetSubtype != null) {
                setSubtype(att, oldSubtype.get());
            }
            setParamString(att, "ModDate", oldModDate.orElseGet(PdfAttachments::nowPdfDate));
            return true;
        }
    }

    private static boolean setFileAndModDate(MemorySegment att, MemorySegment rawDoc,
                                             Arena arena, byte[] contents, String modDate) {
        if (!setFile(att, rawDoc, arena, contents)) {
            return false;
        }
        setParamString(att, "ModDate", modDate != null ? modDate : nowPdfDate());
        return true;
    }

    private static boolean setFile(MemorySegment att, MemorySegment rawDoc,
                                   Arena arena, byte[] contents) {
        MemorySegment dataBufferSegment;
        if (contents.length == 0) {
            dataBufferSegment = arena.allocate(1);
        } else {
            dataBufferSegment = arena.allocate(contents.length);
            dataBufferSegment.copyFrom(MemorySegment.ofArray(contents));
        }
        int success;
        try {
            success = (int) AttachmentBindings.FPDFAttachment_SetFile.invokeExact(
                    att, rawDoc, dataBufferSegment, (long) contents.length);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFAttachment_SetFile failed", t);
        }
        return success != 0;
    }

    static String nowPdfDate() {
        return "D:" + LocalDateTime.now().format(PDF_DATE);
    }

    /**
     * Delete an attachment by index.
     *
     * <p>Note (upstream semantics): this removes only the EmbeddedFiles
     * name-tree entry. The embedded-file bytes are not scrubbed from the
     * file: an incremental save keeps the original bytes, and a full rewrite
     * still carries the data while any FileAttachment annotation references
     * the same file specification. Remove such annotations too, then save
     * with a full rewrite, to purge the bytes.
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

    public static int indexOfKey(MemorySegment rawDocSegment, String key) {
        if (AttachmentBindings.EPDFDoc_GetAttachmentIndexByKey == null || key == null) {
            return -1;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment keySeg = FfmHelper.toWideString(arena, key);
            return (int) AttachmentBindings.EPDFDoc_GetAttachmentIndexByKey.invokeExact(rawDocSegment, keySeg);
        } catch (Throwable t) {
            throw new JPDFiumException("EPDFDoc_GetAttachmentIndexByKey failed", t);
        }
    }

    /** Find an attachment by name-tree key */
    public static Optional<Attachment> findByKey(MemorySegment rawDocSegment, String key) {
        if (key == null) {
            return Optional.empty();
        }
        int idx = indexOfKey(rawDocSegment, key);
        if (idx >= 0) {
            return Optional.of(get(rawDocSegment, idx));
        }
        for (Attachment a : list(rawDocSegment)) {
            if (a.key().map(key::equals).orElseGet(() -> a.name().equals(key))) {
                return Optional.of(a);
            }
        }
        return Optional.empty();
    }

    public static boolean hasParam(MemorySegment rawDocSegment, int index, String paramKey) {
        return hasParam(attachmentAt(rawDocSegment, index), paramKey);
    }

    public static int paramType(MemorySegment rawDocSegment, int index, String paramKey) {
        return paramType(attachmentAt(rawDocSegment, index), paramKey);
    }

    public static Optional<String> paramString(MemorySegment rawDocSegment, int index, String paramKey) {
        return getParamString(attachmentAt(rawDocSegment, index), paramKey);
    }

    /** Integer /Params value (e.g */
    public static OptionalInt paramInt(MemorySegment rawDocSegment, int index, String paramKey) {
        return getParamInt(attachmentAt(rawDocSegment, index), paramKey);
    }

    /** Set a string /Params value */
    public static boolean setParam(MemorySegment rawDocSegment, int index, String paramKey, String value) {
        return setParamString(attachmentAt(rawDocSegment, index), paramKey, value);
    }

    public static boolean setDescription(MemorySegment rawDocSegment, int index, String value) {
        return setDescription(attachmentAt(rawDocSegment, index), value);
    }

    /** Set the embedded-file stream /Subtype (MIME type); empty removes it */
    public static boolean setMimeType(MemorySegment rawDocSegment, int index, String mimeType) {
        return setSubtype(attachmentAt(rawDocSegment, index), mimeType);
    }

    /** Set the filespec /UF and /F name */
    public static boolean setName(MemorySegment rawDocSegment, int index, String name) {
        if (AttachmentBindings.EPDFAttachment_SetName == null || name == null || name.isEmpty()) {
            return false;
        }
        MemorySegment att = attachmentAt(rawDocSegment, index);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment wide = FfmHelper.toWideString(arena, name);
            return (int) AttachmentBindings.EPDFAttachment_SetName.invokeExact(att, wide) != 0;
        } catch (Throwable t) {
            throw new JPDFiumException("EPDFAttachment_SetName failed", t);
        }
    }

    /** The file carried by a FileAttachment annotation, if any */
    public static Optional<Attachment> fileAttachment(MemorySegment annotSegment) {
        if (AttachmentBindings.FPDFAnnot_GetFileAttachment == null || annotSegment == null) {
            return Optional.empty();
        }
        MemorySegment att;
        try {
            att = (MemorySegment) AttachmentBindings.FPDFAnnot_GetFileAttachment.invokeExact(annotSegment);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFAnnot_GetFileAttachment failed", t);
        }
        if (att.equals(MemorySegment.NULL)) {
            return Optional.empty();
        }
        return Optional.of(snapshot(-1, att, null));
    }

    public static Optional<Attachment> fileAttachment(MemorySegment pageSegment, int annotIndex) {
        MemorySegment annot;
        try {
            annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(pageSegment, annotIndex);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFPage_GetAnnot failed", t);
        }
        if (annot.equals(MemorySegment.NULL)) {
            return Optional.empty();
        }
        try {
            return fileAttachment(annot);
        } finally {
            closeAnnot(annot);
        }
    }

    /** Attach new file data to a FileAttachment annotation */
    public static boolean addFileAttachment(MemorySegment rawDocSegment, MemorySegment annotSegment,
                                            String name, byte[] contents) {
        if (AttachmentBindings.FPDFAnnot_AddFileAttachment == null) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment wideName = FfmHelper.toWideString(arena, name);
            MemorySegment att;
            try {
                att = (MemorySegment) AttachmentBindings.FPDFAnnot_AddFileAttachment.invokeExact(annotSegment, wideName);
            } catch (Throwable t) {
                throw new JPDFiumException("FPDFAnnot_AddFileAttachment failed", t);
            }
            if (att.equals(MemorySegment.NULL)) {
                return false;
            }
            return setFileAndModDate(att, rawDocSegment, arena, contents, null);
        }
    }

    public static boolean addFileAttachment(MemorySegment rawDocSegment, MemorySegment pageSegment,
                                            int annotIndex, String name, byte[] contents) {
        MemorySegment annot;
        try {
            annot = (MemorySegment) AnnotationBindings.FPDFPage_GetAnnot.invokeExact(pageSegment, annotIndex);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDFPage_GetAnnot failed", t);
        }
        if (annot.equals(MemorySegment.NULL)) {
            return false;
        }
        try {
            return addFileAttachment(rawDocSegment, annot, name, contents);
        } finally {
            closeAnnot(annot);
        }
    }

    private static void closeAnnot(MemorySegment annot) {
        if (AnnotationBindings.FPDFPage_CloseAnnot != null) {
            try {
                AnnotationBindings.FPDFPage_CloseAnnot.invokeExact(annot);
            } catch (Throwable ignored) {
            }
        }
    }


    private static boolean hasParam(MemorySegment att, String paramKey) {
        if (AttachmentBindings.FPDFAttachment_HasKey == null) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            return (int) AttachmentBindings.FPDFAttachment_HasKey.invokeExact(att, utf8Z(arena, paramKey)) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int paramType(MemorySegment att, String paramKey) {
        if (AttachmentBindings.FPDFAttachment_GetValueType == null) {
            return PARAM_TYPE_UNKNOWN;
        }
        try (Arena arena = Arena.ofConfined()) {
            return (int) AttachmentBindings.FPDFAttachment_GetValueType.invokeExact(att, utf8Z(arena, paramKey));
        } catch (Throwable t) {
            return PARAM_TYPE_UNKNOWN;
        }
    }

    private static Optional<String> getParamString(MemorySegment att, String paramKey) {
        if (AttachmentBindings.FPDFAttachment_GetStringValue == null || !hasParam(att, paramKey)) {
            return Optional.empty();
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment keySeg = utf8Z(arena, paramKey);
            long needed = (long) AttachmentBindings.FPDFAttachment_GetStringValue.invokeExact(
                    att, keySeg, MemorySegment.NULL, 0L);
            if (needed <= 2) {
                return Optional.empty();
            }
            MemorySegment buf = arena.allocate(needed);
            long got = (long) AttachmentBindings.FPDFAttachment_GetStringValue.invokeExact(
                    att, keySeg, buf, needed);
            if (got <= 2) {
                return Optional.empty();
            }
            String v = FfmHelper.fromWideString(buf, got);
            return v.isEmpty() ? Optional.empty() : Optional.of(v);
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    private static OptionalInt getParamInt(MemorySegment att, String paramKey) {
        if (AttachmentBindings.EPDFAttachment_GetIntegerValue == null) {
            return OptionalInt.empty();
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(ValueLayout.JAVA_INT);
            int ok = (int) AttachmentBindings.EPDFAttachment_GetIntegerValue.invokeExact(
                    att, utf8Z(arena, paramKey), out);
            return ok != 0 ? OptionalInt.of(out.get(ValueLayout.JAVA_INT, 0)) : OptionalInt.empty();
        } catch (Throwable t) {
            return OptionalInt.empty();
        }
    }

    private static boolean setParamString(MemorySegment att, String paramKey, String value) {
        if (AttachmentBindings.FPDFAttachment_SetStringValue == null || value == null) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment keySeg = utf8Z(arena, paramKey);
            MemorySegment wide = FfmHelper.toWideString(arena, value);
            return (int) AttachmentBindings.FPDFAttachment_SetStringValue.invokeExact(att, keySeg, wide) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean setDescription(MemorySegment att, String value) {
        String v = value == null ? "" : value;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment wide = FfmHelper.toWideString(arena, v);
            if (AttachmentBindings.EPDFAttachment_SetDescription != null) {
                return (int) AttachmentBindings.EPDFAttachment_SetDescription.invokeExact(att, wide) != 0;
            }
            if (AttachmentBindings.FPDFAttachment_SetDescription != null) {
                return (int) AttachmentBindings.FPDFAttachment_SetDescription.invokeExact(att, wide) != 0;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean setSubtype(MemorySegment att, String mimeType) {
        if (AttachmentBindings.EPDFAttachment_SetSubtype == null) {
            return false;
        }
        try (Arena arena = Arena.ofConfined()) {
            return (int) AttachmentBindings.EPDFAttachment_SetSubtype.invokeExact(
                    att, utf8Z(arena, mimeType == null ? "" : mimeType)) != 0;
        } catch (Throwable t) {
            return false;
        }
    }

    private static Optional<String> readWideNoKey(MemorySegment att, java.lang.invoke.MethodHandle handle) {
        if (handle == null) {
            return Optional.empty();
        }
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) handle.invokeExact(att, MemorySegment.NULL, 0L);
            if (needed <= 2) {
                return Optional.empty();
            }
            MemorySegment buf = arena.allocate(needed);
            long got = (long) handle.invokeExact(att, buf, needed);
            if (got <= 2) {
                return Optional.empty();
            }
            String v = FfmHelper.fromWideString(buf, got);
            return v.isEmpty() ? Optional.empty() : Optional.of(v);
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    private static Optional<String> readAttachmentKey(MemorySegment rawDoc, int index) {
        if (AttachmentBindings.EPDFDoc_GetAttachmentKey == null) {
            return Optional.empty();
        }
        try (Arena arena = Arena.ofConfined()) {
            long needed = (long) AttachmentBindings.EPDFDoc_GetAttachmentKey.invokeExact(
                    rawDoc, index, MemorySegment.NULL, 0L);
            if (needed <= 2) {
                return Optional.empty();
            }
            MemorySegment buf = arena.allocate(needed);
            long got = (long) AttachmentBindings.EPDFDoc_GetAttachmentKey.invokeExact(
                    rawDoc, index, buf, needed);
            if (got <= 2) {
                return Optional.empty();
            }
            String v = FfmHelper.fromWideString(buf, got);
            return v.isEmpty() ? Optional.empty() : Optional.of(v);
        } catch (Throwable t) {
            return Optional.empty();
        }
    }

    private static MemorySegment utf8Z(Arena arena, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        MemorySegment seg = arena.allocate(b.length + 1L);
        seg.copyFrom(MemorySegment.ofArray(b));
        return seg;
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
            long actual = lengthSegment.get(ValueLayout.JAVA_LONG, 0);
            if (success == 0) return EMPTY_BYTES;
            if (actual < bufferSegment.byteSize()) {
                return bufferSegment.asSlice(0, Math.max(0, actual)).toArray(ValueLayout.JAVA_BYTE);
            }
            return bufferSegment.toArray(ValueLayout.JAVA_BYTE);
        }
    }
}
