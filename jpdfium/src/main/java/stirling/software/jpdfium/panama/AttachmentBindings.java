package stirling.software.jpdfium.panama;

import java.lang.foreign.FunctionDescriptor;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * FFM bindings for PDFium embedded file attachments ({@code fpdf_attachment.h},
 * plus the EmbedPDF fork's {@code epdf_attachment.h} additions).
 *
 * <p>The standard {@code FPDFAttachment_*} symbols are required. The
 * {@code EPDF*} symbols (name-tree key lookup, integer params, subtype/name
 * setters) exist only in EmbedPDF-fork PDFium builds, so they are bound
 * optionally and callers degrade gracefully when the handle is {@code null}.
 * There is no {@code FPDFAttachment_SetAFRelationship} in upstream PDFium or
 * in the EmbedPDF fork: {@code /AFRelationship} is read-only through this API.
 */
public final class AttachmentBindings {

    private AttachmentBindings() {}

    private static MethodHandle downcall(String name, FunctionDescriptor desc) {
        return Symbols.downcall(name, desc);
    }

    private static MethodHandle downcallCritical(String name, FunctionDescriptor desc) {
        return Symbols.downcallCritical(name, desc);
    }

    private static MethodHandle downcallOptional(String name, FunctionDescriptor desc) {
        return Symbols.downcallOptional(name, desc);
    }

    public static final MethodHandle FPDFDoc_GetAttachmentCount = downcallCritical("FPDFDoc_GetAttachmentCount",
            FunctionDescriptor.of(JAVA_INT, ADDRESS));

    public static final MethodHandle FPDFDoc_AddAttachment = downcall("FPDFDoc_AddAttachment",
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));

    public static final MethodHandle FPDFDoc_GetAttachment = downcallCritical("FPDFDoc_GetAttachment",
            FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));

    public static final MethodHandle FPDFDoc_DeleteAttachment = downcall("FPDFDoc_DeleteAttachment",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));

    public static final MethodHandle FPDFAttachment_GetName = downcall("FPDFAttachment_GetName",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG));

    public static final MethodHandle FPDFAttachment_HasKey = downcall("FPDFAttachment_HasKey",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

    public static final MethodHandle FPDFAttachment_SetFile = downcall("FPDFAttachment_SetFile",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG));

    public static final MethodHandle FPDFAttachment_GetFile = downcall("FPDFAttachment_GetFile",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS));

    public static final MethodHandle FPDFAttachment_GetStringValue = downcall("FPDFAttachment_GetStringValue",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG));

    public static final MethodHandle FPDFAttachment_GetValueType = downcallOptional("FPDFAttachment_GetValueType",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

    public static final MethodHandle FPDFAttachment_SetStringValue = downcallOptional("FPDFAttachment_SetStringValue",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));

    public static final MethodHandle FPDFAttachment_GetDescription = downcallOptional("FPDFAttachment_GetDescription",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG));

    public static final MethodHandle FPDFAttachment_SetDescription = downcallOptional("FPDFAttachment_SetDescription",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

    public static final MethodHandle FPDFAttachment_GetSubtype = downcallOptional("FPDFAttachment_GetSubtype",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG));

    public static final MethodHandle FPDFAttachment_GetAFRelationship = downcallOptional("FPDFAttachment_GetAFRelationship",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG));

    public static final MethodHandle EPDFDoc_GetAttachmentKey = downcallOptional("EPDFDoc_GetAttachmentKey",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT, ADDRESS, JAVA_LONG));

    public static final MethodHandle EPDFDoc_GetAttachmentIndexByKey = downcallOptional("EPDFDoc_GetAttachmentIndexByKey",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

    public static final MethodHandle EPDFAttachment_GetIntegerValue = downcallOptional("EPDFAttachment_GetIntegerValue",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));

    public static final MethodHandle EPDFAttachment_SetSubtype = downcallOptional("EPDFAttachment_SetSubtype",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

    public static final MethodHandle EPDFAttachment_SetName = downcallOptional("EPDFAttachment_SetName",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

    public static final MethodHandle EPDFAttachment_SetDescription = downcallOptional("EPDFAttachment_SetDescription",
            FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

    public static final MethodHandle EPDFAttachment_GetDescription = downcallOptional("EPDFAttachment_GetDescription",
            FunctionDescriptor.of(JAVA_LONG, ADDRESS, ADDRESS, JAVA_LONG));

    public static final MethodHandle FPDFAnnot_GetFileAttachment = downcallOptional("FPDFAnnot_GetFileAttachment",
            FunctionDescriptor.of(ADDRESS, ADDRESS));

    public static final MethodHandle FPDFAnnot_AddFileAttachment = downcallOptional("FPDFAnnot_AddFileAttachment",
            FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));

    public static final MethodHandle EPDFAnnot_GetFileAttachmentForWrite = downcallOptional("EPDFAnnot_GetFileAttachmentForWrite",
            FunctionDescriptor.of(ADDRESS, ADDRESS));
}
