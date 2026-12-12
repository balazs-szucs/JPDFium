package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.panama.FfmHelper;
import stirling.software.jpdfium.panama.JpdfiumLib;
import stirling.software.jpdfium.panama.SignatureBindings;
import stirling.software.jpdfium.util.NativeJsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.DocBindings;

/**
 * Inspect digital signatures in a PDF document.
 *
 * <p>PDFium provides read-only access to signatures - it cannot create or verify them.
 * For verification, extract the contents bytes and use a cryptographic library
 * (e.g., BouncyCastle) to validate the PKCS#7 data.
 *
 * <pre>{@code
 * try (var doc = PdfDocument.open(Path.of("signed.pdf"))) {
 *     MemorySegment rawDoc = JpdfiumLib.docRawHandle(doc.nativeHandle());
 *     List<Signature> sigs = PdfSignatures.list(rawDoc);
 *     for (Signature sig : sigs) {
 *         System.out.printf("  Signature %d: %s, time=%s%n",
 *             sig.index(), sig.subFilter().orElse("unknown"),
 *             sig.signingTime().orElse("unknown"));
 *     }
 * }
 * }</pre>
 */
public final class PdfSignatures {

    private PdfSignatures() {}

    /**
     * Returns the number of signatures in the document.
     */
    public static int count(MemorySegment rawDocSegment) {
        if (SignatureBindings.FPDF_GetSignatureCount == null) {
            return 0;
        }
        try {
            return (int) SignatureBindings.FPDF_GetSignatureCount.invokeExact(rawDocSegment);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDF_GetSignatureCount failed", t);
        }
    }

    /**
     * List all signatures in the document.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @return all signatures with their properties
     */
    public static List<Signature> list(MemorySegment rawDocSegment) {
        int signatureCount = count(rawDocSegment);
        if (signatureCount <= 0) return Collections.emptyList();

        List<Signature> result = new ArrayList<>(signatureCount);
        for (int i = 0; i < signatureCount; i++) {
            result.add(get(rawDocSegment, i));
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * Get a specific signature by index.
     *
     * @param rawDocSegment raw FPDF_DOCUMENT segment
     * @param index         0-based signature index
     * @return the signature
     */
    public static Signature get(MemorySegment rawDocSegment, int index) {
        MemorySegment signatureSegment;
        try {
            signatureSegment = (MemorySegment) SignatureBindings.FPDF_GetSignatureObject.invokeExact(rawDocSegment, index);
        } catch (Throwable t) {
            throw new JPDFiumException("FPDF_GetSignatureObject failed", t);
        }

        if (signatureSegment.equals(MemorySegment.NULL)) {
            throw new IndexOutOfBoundsException("Signature index " + index + " not found");
        }

        return new Signature(
                index,
                getSubFilter(signatureSegment),
                getReason(signatureSegment),
                getTime(signatureSegment),
                getContents(signatureSegment),
                getPermission(signatureSegment)
        );
    }

    private static Optional<String> getSubFilter(MemorySegment signatureSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) SignatureBindings.FPDFSignatureObj_GetSubFilter.invokeExact(signatureSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 1) return Optional.empty();

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) SignatureBindings.FPDFSignatureObj_GetSubFilter.invokeExact(signatureSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return Optional.of(FfmHelper.fromByteString(bufferSegment, needed));
        }
    }

    private static Optional<String> getReason(MemorySegment signatureSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) SignatureBindings.FPDFSignatureObj_GetReason.invokeExact(signatureSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 2) return Optional.empty();

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) SignatureBindings.FPDFSignatureObj_GetReason.invokeExact(signatureSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return Optional.of(FfmHelper.fromWideString(bufferSegment, needed));
        }
    }

    private static Optional<String> getTime(MemorySegment signatureSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) SignatureBindings.FPDFSignatureObj_GetTime.invokeExact(signatureSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 1) return Optional.empty();

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) SignatureBindings.FPDFSignatureObj_GetTime.invokeExact(signatureSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return Optional.of(FfmHelper.fromByteString(bufferSegment, needed));
        }
    }

    private static final byte[] EMPTY_BYTES = new byte[0];

    private static byte[] getContents(MemorySegment signatureSegment) {
        try (Arena arena = Arena.ofConfined()) {
            long needed;
            try {
                needed = (long) SignatureBindings.FPDFSignatureObj_GetContents.invokeExact(signatureSegment,
                        MemorySegment.NULL, 0L);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            if (needed <= 0) return EMPTY_BYTES;

            MemorySegment bufferSegment = arena.allocate(needed);
            try {
                long _ = (long) SignatureBindings.FPDFSignatureObj_GetContents.invokeExact(signatureSegment, bufferSegment, needed);
            } catch (Throwable t) {
                throw new JPDFiumException(t);
            }
            return bufferSegment.toArray(ValueLayout.JAVA_BYTE);
        }
    }

    private static int getPermission(MemorySegment signatureSegment) {
        if (SignatureBindings.FPDFSignatureObj_GetDocMDPPermission == null) {
            return 0;
        }
        try {
            return (int) SignatureBindings.FPDFSignatureObj_GetDocMDPPermission.invokeExact(signatureSegment);
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * Number of byte revisions in the loaded document. Each revision is a byte
     * prefix closed by an %%EOF; a signature that covers a whole revision seals
     * exactly that prefix. Returns -1 when the revision chain is indeterminate.
     */
    public static int revisionCount(long docHandle) {
        return JpdfiumLib.signatureRevisionCount(docHandle);
    }

    /**
     * Verification-oriented details for one signature field, including the
     * /ByteRange coverage and the revision the signature seals.
     *
     * @param docHandle bridge document handle ({@code doc.nativeHandle()})
     * @param index     0-based signature field index
     */
    public static SignatureDetails details(long docHandle, int index) {
        String json = JpdfiumLib.signatureInfo(docHandle, index);
        long[] range = null;
        if (NativeJsonParser.longField(json, "br0") >= 0) {
            range = new long[] {
                NativeJsonParser.longField(json, "br0"),
                NativeJsonParser.longField(json, "br1"),
                NativeJsonParser.longField(json, "br2"),
                NativeJsonParser.longField(json, "br3")
            };
        }
        return new SignatureDetails(
                index,
                NativeJsonParser.stringField(json, "fieldName"),
                NativeJsonParser.boolField(json, "signed"),
                NativeJsonParser.intField(json, "kind"),
                NativeJsonParser.intField(json, "coverage"),
                NativeJsonParser.intField(json, "revisionIndex"),
                range,
                NativeJsonParser.intField(json, "docMdpPermission"),
                NativeJsonParser.boolField(json, "catalogCertification"),
                NativeJsonParser.boolField(json, "revisionChainValid"),
                NativeJsonParser.stringField(json, "filter"),
                NativeJsonParser.stringField(json, "subFilter"),
                NativeJsonParser.stringField(json, "name"),
                NativeJsonParser.stringField(json, "reason"),
                NativeJsonParser.stringField(json, "location"),
                NativeJsonParser.stringField(json, "contactInfo"),
                NativeJsonParser.stringField(json, "signingTime"),
                NativeJsonParser.longField(json, "contentsLength"));
    }

    // ---- Signed-document guards for full-rewrite save routes ----
    //
    // A signature seals the exact bytes in its /ByteRange. Any save that
    // rewrites the whole file (full save, linearization, qpdf optimization,
    // version rewrite, encryption) moves those bytes and silently invalidates
    // the signature while leaving a well-formed PDF behind. Such routes must
    // refuse signed input; only an incremental append preserves it.
    //
    // Detection combines what the native signature model reports with a raw
    // byte scan: PDFium's model only enumerates signatures reachable through
    // the AcroForm, so a /Perms signature with no form field (observed on
    // signed IRS forms) is invisible to it but still seals /ByteRange bytes.
    // The byte scan mirrors PdfCompressor's established gate: /ByteRange
    // (exclusive to signature dictionaries) plus /Type/Sig, /Type /Sig, or
    // /SubFilter. A signature dictionary compressed inside an object stream
    // evades the byte scan; where a live handle is available the native
    // count is checked as well.

    private static final byte[] MARKER_BYTE_RANGE =
            "/ByteRange".getBytes(StandardCharsets.US_ASCII);
    private static final byte[][] MARKER_SIG = {
        "/Type/Sig".getBytes(StandardCharsets.US_ASCII),
        "/Type /Sig".getBytes(StandardCharsets.US_ASCII),
        "/SubFilter".getBytes(StandardCharsets.US_ASCII),
    };

    /** Refusal text shared by every full-rewrite guard (compressor fallback matches on it). */
    public static final String REFUSAL_MARKER = "would invalidate its digital signature";

    private static JPDFiumException refusal(String operation) {
        return new JPDFiumException(operation + " refuses a signed document: a full rewrite "
                + REFUSAL_MARKER + ". Use an incremental save to preserve it, or remove "
                + "the signature first.");
    }

    /** True when raw PDF bytes carry a signature dictionary (/ByteRange + /Type/Sig or /SubFilter). */
    public static boolean hasEmbeddedSignature(byte[] pdf) {
        return pdf != null && pdf.length > 0 && PdfCompressor.looksSignedByBytes(pdf);
    }

    /** Streaming form of {@link #hasEmbeddedSignature(byte[])} for file inputs. */
    public static boolean hasEmbeddedSignature(Path pdf) throws IOException {
        boolean byteRange = false;
        boolean sigMarker = false;
        byte[] carry = new byte[0];
        byte[] chunk = new byte[64 * 1024];
        try (InputStream in = Files.newInputStream(pdf)) {
            int n;
            while ((n = in.read(chunk)) >= 0) {
                if (n == 0) continue;
                byte[] window = new byte[carry.length + n];
                System.arraycopy(carry, 0, window, 0, carry.length);
                System.arraycopy(chunk, 0, window, carry.length, n);
                if (!byteRange) byteRange = indexOf(window, MARKER_BYTE_RANGE) >= 0;
                if (!sigMarker) {
                    for (byte[] marker : MARKER_SIG) {
                        if (indexOf(window, marker) >= 0) {
                            sigMarker = true;
                            break;
                        }
                    }
                }
                if (byteRange && sigMarker) return true;
                int keep = Math.min(window.length, 64);
                carry = java.util.Arrays.copyOfRange(window, window.length - keep, window.length);
            }
        }
        return byteRange && sigMarker;
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    /** Throw when {@code pdf} bytes carry a signature dictionary. */
    public static void assertNotSigned(byte[] pdf, String operation) {
        if (hasEmbeddedSignature(pdf)) throw refusal(operation);
    }

    /** Throw when the PDF at {@code pdf} carries a signature dictionary. */
    public static void assertNotSigned(Path pdf, String operation) throws IOException {
        if (hasEmbeddedSignature(pdf)) throw refusal(operation);
    }

    /**
     * Throw when a live document carries a signature. The native signature
     * count is checked first; because it can miss /Perms signatures with no
     * form field, a probe serialization is byte-scanned as well.
     */
    public static void assertNotSigned(MemorySegment rawDoc, String operation) {
        if (count(rawDoc) > 0) throw refusal(operation);
        ByteArrayOutputStream probe = new ByteArrayOutputStream();
        FileWriteSink.begin(probe);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment fileWrite = FileWriteSink.allocateStruct(arena);
            int ok;
            try {
                ok = (int) DocBindings.FPDF_SaveAsCopy.invokeExact(rawDoc, fileWrite, 0);
            } catch (Throwable t) {
                throw new JPDFiumException("signature probe failed", t);
            }
            IOException sinkFailure = FileWriteSink.failure();
            if (sinkFailure != null) throw new JPDFiumException("signature probe failed", sinkFailure);
            if (ok == 0) throw new JPDFiumException("signature probe failed");
        } finally {
            FileWriteSink.end();
        }
        if (hasEmbeddedSignature(probe.toByteArray())) throw refusal(operation);
    }

    /**
     * Digest of the signature's /ByteRange, computed over the document's own
     * bytes. Use it with the signature's CMS contents to verify the signature
     * in a cryptographic library.
     *
     * @param docHandle bridge document handle ({@code doc.nativeHandle()})
     * @param index     0-based signature field index
     * @param algorithm 0=SHA1, 1=SHA256, 2=SHA384, 3=SHA512
     */
    public static byte[] digest(long docHandle, int index, int algorithm) {
        return JpdfiumLib.signatureDigest(docHandle, index, algorithm);
    }
}
