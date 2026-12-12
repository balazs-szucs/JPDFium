package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.OutputTransaction;
import stirling.software.jpdfium.panama.QpdfLib;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * In-process PDF document merging backed by QPDF.
 *
 * <p>Merges page object graphs directly. Semantics, verified against the
 * native assembler:
 *
 * <ul>
 *   <li>Pages are copied with their annotations and form widgets. Within one
 *       source document, shared objects are copied once; identical objects in
 *       <em>different</em> source documents are <strong>not</strong> content-deduplicated
 *       (unlike iText's smart mode) -- merging two files that embed the same
 *       image or font program yields two copies.
 *   <li>Form fields survive. When two sources declare a field with the same
 *       fully-qualified name, the later field is renamed by appending a numeric
 *       suffix ({@code name} becomes {@code name+1}) so both values stay
 *       independently addressable instead of aliasing one logical field.
 *   <li>Outlines keep their hierarchy with destinations remapped to merged
 *       page indices, normalized to {@code /Fit}. An item whose action is not
 *       an internal GoTo (URI/launch) keeps its title and hierarchy but loses
 *       its action on this direct-native path; {@link stirling.software.jpdfium.PdfMerge}
 *       restores URI actions on its document-returning paths.
 *   <li>The structure tree ({@code /StructTreeRoot}) and XFA forms are dropped,
 *       as is any document-level usage-rights signature ({@code /Perms}).
 * </ul>
 */
public final class PdfMerger {

    private PdfMerger() {}

    /**
     * Check if in-process QPDF merging is available.
     */
    public static boolean isSupported() {
        return QpdfLib.isMergeSupported();
    }

    /**
     * Merge multiple PDF files into a single output file.
     *
     * <p>File-backed first: the native merge streams each input, so the common
     * case never puts the inputs on the Java heap. The in-memory fallback only
     * materializes them when the native path is unavailable or fails.
     *
     * @param inputPaths list of input PDF file paths
     * @param outputPath destination PDF file path
     * @throws IOException on I/O error
     */
    public static void merge(List<Path> inputPaths, Path outputPath) throws IOException {
        if (inputPaths == null || inputPaths.isEmpty()) {
            throw new IllegalArgumentException("inputPaths must not be empty");
        }
        if (outputPath == null) {
            throw new IllegalArgumentException("outputPath must not be null");
        }

        if (QpdfLib.mergeFiles(inputPaths, outputPath)) {
            return;
        }

        // Native file merge unavailable or failed: only now pay for the bytes.
        List<byte[]> inputBytes = new ArrayList<>(inputPaths.size());
        for (Path p : inputPaths) {
            inputBytes.add(Files.readAllBytes(p));
        }

        byte[] merged = mergeBytes(inputBytes);
        if (merged == null) {
            throw new JPDFiumException("PDF merge failed or produced empty output");
        }

        try (OutputTransaction tx = OutputTransaction.begin(outputPath)) {
            Files.write(tx.staging(), merged);
            tx.publish(null);
        }
    }

    /**
     * Merge multiple PDF byte arrays into a single merged PDF byte array.
     *
     * @param inputs list of PDF byte arrays
     * @return merged PDF byte array, or {@code null} on failure
     */
    public static byte[] mergeBytes(List<byte[]> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            return null;
        }
        return QpdfLib.merge(inputs);
    }

    /**
     * Merge open PdfDocument instances into a new merged byte array.
     *
     * @param docs open documents to merge
     * @return merged PDF byte array
     */
    public static byte[] mergeDocuments(PdfDocument... docs) {
        if (docs == null || docs.length == 0) {
            return null;
        }
        List<byte[]> bytes = new ArrayList<>(docs.length);
        for (PdfDocument doc : docs) {
            if (doc != null) {
                bytes.add(doc.saveBytes());
            }
        }
        return mergeBytes(bytes);
    }
}
