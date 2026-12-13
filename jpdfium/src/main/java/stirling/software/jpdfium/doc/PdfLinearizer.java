package stirling.software.jpdfium.doc;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.QpdfLib;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PDF linearization (fast web view).
 *
 * <p>Linearized PDFs let the first page render before the whole file downloads.
 * Uses the bundled qpdf library in-process (FFM), no external qpdf binary.
 */
public final class PdfLinearizer {

    private PdfLinearizer() {}

    /**
     * Linearize a PDF file for fast web view. Uses the native file route when available (peak heap
     * stays flat); otherwise falls back to the buffered path in {@link PdfOptimizer}.
     *
     * @param input  path to the input PDF
     * @param output path for the linearized output PDF
     * @throws JPDFiumException if linearization fails
     */
    public static void linearize(Path input, Path output) {
        try {
            PdfOptimizer.optimize(input, output,
                    PdfOptimizer.LINEARIZE,
                    PdfOptimizer.DEFAULT,
                    PdfOptimizer.OBJECT_STREAMS_GENERATE,
                    PdfOptimizer.DEFAULT,
                    PdfOptimizer.DEFAULT);
        } catch (IOException e) {
            throw new JPDFiumException("qpdf linearization failed", e);
        }
    }

    /** Check if the in-process qpdf library is available in the current environment. */
    public static boolean isSupported() {
        return QpdfLib.isSupported();
    }

    // The linearization dictionary's file-length entry, searched only after
    // the /Linearized key so /Length and friends cannot shadow it.
    private static final Pattern LINEARIZED_LENGTH = Pattern.compile("/L\\s+(\\d+)");

    /**
     * Check if a PDF is linearized by examining the first bytes.
     *
     * <p>A file counts as linearized only when a {@code /Linearized} dictionary
     * appears within the first 1024 bytes <em>and</em> its {@code /L} entry equals
     * the actual byte length, matching how qpdf decides
     * ({@code qpdf --check-linearization}). An incremental update appended to a
     * linearized file leaves the stale dictionary in place with the old {@code /L};
     * such output is valid but no longer linearized, and this method returns
     * {@code false} for it.
     *
     * @param pdfBytes the PDF file bytes, or {@code null}
     * @return true if the PDF is linearized
     */
    public static boolean isLinearized(byte[] pdfBytes) {
        if (pdfBytes == null || pdfBytes.length == 0) {
            return false;
        }
        String header = new String(pdfBytes, 0, Math.min(pdfBytes.length, 2048),
                StandardCharsets.US_ASCII);
        int dictStart = header.indexOf("/Linearized");
        if (dictStart < 0 || dictStart >= 1024) {
            return false;
        }
        Matcher length = LINEARIZED_LENGTH.matcher(header);
        if (!length.find(dictStart + "/Linearized".length())) {
            return false;
        }
        try {
            return Long.parseLong(length.group(1)) == pdfBytes.length;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}
