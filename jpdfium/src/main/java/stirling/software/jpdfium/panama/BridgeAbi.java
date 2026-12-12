package stirling.software.jpdfium.panama;

import stirling.software.jpdfium.exception.JPDFiumException;

import java.lang.foreign.Linker;

 /**
  * Bridge ABI handshake. NativeLoader verifies the ABI while holding its
  * load lock; this class must not reference JpdfiumLib, whose static init
  * calls back into NativeLoader and would deadlock on the same monitor.
  * Probing through JpdfiumH only avoids that cycle.
  */
final class BridgeAbi {

    private BridgeAbi() {}

    /** Probes the loaded bridge and throws {@link JPDFiumException} on any mismatch. */
    static void verify() {
        check(JpdfiumH.jpdfium_abi_version(), JpdfiumH.jpdfium_abi_query(0),
                JpdfiumH.jpdfium_abi_query(1), JpdfiumH.jpdfium_abi_query(2),
                JpdfiumH.jpdfium_abi_query(3), JpdfiumH.jpdfium_abi_query(4),
                JpdfiumH.jpdfium_abi_query(5), JpdfiumH.jpdfium_abi_query(6),
                JpdfiumH.jpdfium_abi_query(7), JpdfiumH.jpdfium_abi_query(8),
                JpdfiumH.jpdfium_abi_query(9), JpdfiumH.jpdfium_abi_query(10),
                JpdfiumH.jpdfium_abi_query(11));
    }

    static void check(int version, long ptrSize, long rectfSize, long rightOff,
            long ulongSize, long leftOff, long bottomOff, long topOff, long matrixSize,
            long fileWriteSize, long fileWriteVersion, long hasSkia, long hasQpdf) {
        if (version != JpdfiumLib.EXPECTED_ABI_VERSION) {
            throw new JPDFiumException(
                    "Unsupported native bridge ABI version " + version + " (expected "
                            + JpdfiumLib.EXPECTED_ABI_VERSION + " on " + NativeLoader.detectPlatform() + ")");
        }
        if (ptrSize != JpdfiumLib.EXPECTED_PTR_SIZE) {
            throw new JPDFiumException("Unsupported native pointer width " + ptrSize + " (expected "
                    + JpdfiumLib.EXPECTED_PTR_SIZE + " on " + NativeLoader.detectPlatform() + ")");
        }
        if (rectfSize != JpdfiumLib.EXPECTED_RECTF_SIZE) {
            throw new JPDFiumException("Unsupported FS_RECTF size " + rectfSize + " (expected "
                    + JpdfiumLib.EXPECTED_RECTF_SIZE + " on " + NativeLoader.detectPlatform() + ")");
        }
        if (rightOff != JpdfiumLib.EXPECTED_RECTF_RIGHT_OFFSET) {
            throw new JPDFiumException("Unsupported FS_RECTF.right offset " + rightOff + " (expected "
                    + JpdfiumLib.EXPECTED_RECTF_RIGHT_OFFSET + " on " + NativeLoader.detectPlatform() + ")");
        }
        // Unsigned long is platform-dependent (LP64 vs LLP64); PDFium uses it in
        // FPDF_FILEACCESS/FPDF_FILEWRITE, so probe its size.
        long expectedUlong = Linker.nativeLinker().canonicalLayouts().get("long").byteSize();
        if (ulongSize != expectedUlong) {
            throw new JPDFiumException("Unsupported native unsigned long width " + ulongSize
                    + " (expected " + expectedUlong + " on " + NativeLoader.detectPlatform() + ")");
        }
        if (leftOff != 0) {
            throw new JPDFiumException("Unsupported FS_RECTF.left offset " + leftOff
                    + " (expected 0 on " + NativeLoader.detectPlatform() + ")");
        }
        if (topOff != 4) {
            throw new JPDFiumException("Unsupported FS_RECTF.top offset " + topOff
                    + " (expected 4 on " + NativeLoader.detectPlatform() + ")");
        }
        if (bottomOff != 12) {
            throw new JPDFiumException("Unsupported FS_RECTF.bottom offset " + bottomOff
                    + " (expected 12 on " + NativeLoader.detectPlatform() + ")");
        }
        if (matrixSize != 24) {
            throw new JPDFiumException("Unsupported FS_MATRIX size " + matrixSize
                    + " (expected 24 on " + NativeLoader.detectPlatform() + ")");
        }
        if (fileWriteVersion != 1) {
            throw new JPDFiumException("Unsupported FPDF_FILEWRITE version " + fileWriteVersion
                    + " (expected 1 per fpdf_save.h on " + NativeLoader.detectPlatform() + ")");
        }
        if (fileWriteSize != JpdfiumLib.EXPECTED_FILEWRITE_SIZE) {
            throw new JPDFiumException("Unsupported FPDF_FILEWRITE size " + fileWriteSize
                    + " (expected " + JpdfiumLib.EXPECTED_FILEWRITE_SIZE + " on "
                    + NativeLoader.detectPlatform() + ")");
        }
        // Feature identity is informational: absence surfaces at use time as
        // ERR_NOT_FOUND or renderer fallback.
        if (hasSkia < 0 || hasSkia > 1 || hasQpdf < 0 || hasQpdf > 1) {
            throw new JPDFiumException("Unsupported feature-identity probe hasSkia=" + hasSkia
                    + " hasQpdf=" + hasQpdf + " on " + NativeLoader.detectPlatform()
                    + " (bridge predates feature probes; rebuild natives)");
        }
    }
}
