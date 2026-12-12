package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.panama.OutputTransaction;
import stirling.software.jpdfium.panama.QpdfLib;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Rewrites the {@code /Info} dictionary through {@code QPDFWriter}. Values use
 * PDFDocEncoding when possible and UTF-16 otherwise; XMP metadata is untouched.
 * Existing digital signatures are not preserved.
 *
 * <p>Standard keys are canonicalized case-insensitively ({@code "title"}
 * writes {@code /Title}); leading {@code /}s on any key are dropped, so
 * {@code "/MyCustom"} and {@code "MyCustom"} name the same key. Validation
 * runs before the native call: null/empty/all-slash/NUL keys, NUL or
 * unpaired-surrogate values (they would silently truncate or be replaced
 * at the C string boundary), non-PDF-grammar
 * {@code CreationDate}/{@code ModDate} values, and {@code /Trapped} values
 * other than {@code True}/{@code False}/{@code Unknown} are rejected with
 * {@link IllegalArgumentException}. A {@code null} value removes the key.
 * A native failure (corrupt input, wrong password, unsupported build)
 * throws instead of returning {@code null} bytes.
 */
public final class PdfMetadataEditor {

    /** Standard {@code /Title} key. */
    public static final String TITLE = "Title";
    /** Standard {@code /Author} key. */
    public static final String AUTHOR = "Author";
    /** Standard {@code /Subject} key. */
    public static final String SUBJECT = "Subject";
    /** Standard {@code /Keywords} key. */
    public static final String KEYWORDS = "Keywords";
    /** Standard {@code /Creator} key. */
    public static final String CREATOR = "Creator";
    /** Standard {@code /Producer} key. */
    public static final String PRODUCER = "Producer";
    /** Standard {@code /CreationDate} key. */
    public static final String CREATION_DATE = "CreationDate";
    /** Standard {@code /ModDate} key. */
    public static final String MOD_DATE = "ModDate";

    private PdfMetadataEditor() {}

    /** True when the native /Info editing entry points are available. */
    public static boolean isSupported() {
        return QpdfLib.isSetDocInfoSupported();
    }

    /** Update or remove {@code /Info} entries; a {@code null} value removes a key. */
    public static byte[] update(byte[] input, Map<String, String> fields) {
        return update(input, fields, null);
    }

    /** Update or remove {@code /Info} entries in an encrypted document. */
    public static byte[] update(byte[] input, Map<String, String> fields, String password) {
        if (input == null || input.length == 0) {
            throw new IllegalArgumentException("input PDF bytes must not be null or empty");
        }
        byte[] result = QpdfLib.setDocInfo(input, validate(fields), password);
        if (result == null) {
            throw new JPDFiumException("qpdf metadata update failed"
                    + " (unsupported native build, invalid input, or wrong password)");
        }
        return result;
    }

    /** Update or remove {@code /Info} entries file-to-file. */
    public static void update(Path input, Path output, Map<String, String> fields)
            throws IOException {
        update(input, output, fields, null);
    }

    /** Update or remove {@code /Info} entries file-to-file with a password. */
    public static void update(Path input, Path output, Map<String, String> fields,
            String password) throws IOException {
        Map<String, String> validated = validate(fields);
        if (QpdfLib.isSetDocInfoFileSupported()) {
            if (!QpdfLib.setDocInfoToFile(input, output, validated, password)) {
                throw new JPDFiumException("qpdf metadata update failed for " + input);
            }
            return;
        }
        byte[] result = update(Files.readAllBytes(input), validated, password);
        if (result == null) {
            throw new JPDFiumException("qpdf metadata update produced no output");
        }
        try (OutputTransaction tx = OutputTransaction.begin(output)) {
            Files.write(tx.staging(), result);
            tx.publish(null);
        }
    }

    private static Map<String, String> validate(Map<String, String> fields) {
        if (fields == null) {
            throw new IllegalArgumentException("metadata fields must not be null");
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : fields.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.isEmpty() || key.indexOf('\0') >= 0
                    || MetadataTag.containsUnpairedSurrogate(key)) {
                throw new IllegalArgumentException(
                        "metadata key must not be null, empty, contain NUL, or hold an unpaired surrogate");
            }
            if (value != null && (value.indexOf('\0') >= 0
                    || MetadataTag.containsUnpairedSurrogate(value))) {
                throw new IllegalArgumentException(
                        "metadata value for " + key + " must not contain NUL or an unpaired surrogate");
            }
            String bareKey = MetadataTag.stripLeadingSlashes(key);
            if (bareKey.isEmpty()) {
                throw new IllegalArgumentException("metadata key must not consist only of '/'");
            }
            String canonical = MetadataTag.canonicalKey(bareKey);
            if (value != null && MetadataTag.isDateKey(canonical) && !MetadataTag.isValidPdfDate(value)) {
                throw new IllegalArgumentException(
                        "invalid PDF date for " + canonical + ": " + value
                                + " (expected D:YYYYMMDDHHmmSS with optional zone, e.g. D:20240101120000+01'00')");
            }
            if (MetadataTag.isTrappedKey(bareKey)) {
                canonical = "Trapped";
                if (value != null) {
                    value = canonicalTrapped(value);
                }
            }
            out.put(canonical, value);
        }
        return out;
    }

    private static String canonicalTrapped(String value) {
        String normalized = MetadataTag.canonicalTrapped(value);
        if (normalized == null) {
            throw new IllegalArgumentException(
                    "invalid /Trapped value: " + value + " (expected True, False, or Unknown)");
        }
        return normalized;
    }
}
