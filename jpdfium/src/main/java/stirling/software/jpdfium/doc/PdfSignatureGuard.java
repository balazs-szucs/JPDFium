package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.exception.JPDFiumException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Detects digital-signature material in raw PDF bytes so that whole-file
 * rewrites (metadata edits, structural sanitization) can refuse instead of
 * silently invalidating signatures.
 *
 * <p>A rewrite changes offsets and bytes inside a signature's {@code /ByteRange},
 * so the signature no longer matches the file even when the signature
 * dictionary itself is copied across unchanged. Detection is a conservative
 * byte scan: a {@code /ByteRange} array of four non-negative integers, a
 * {@code /Type/Sig} or {@code /Type /Sig} dictionary, or a
 * {@code /DocTimeStamp} token marks the document signed; {@code /DSS}
 * (Document Security Store, LTV data) and {@code /DocMDP} (certification
 * permission) name tokens are reported in {@link Presence}. The scan is
 * fail-safe: signature-like text inside a content stream also counts, which
 * can only make a rewrite refuse, never silently break a signature.
 */
public final class PdfSignatureGuard {

    /**
     * Signature material found in a document.
     *
     * @param signed    a signature or document-timestamp dictionary is present
     * @param hasDss    a {@code /DSS} Document Security Store entry is present
     * @param hasDocMdp a {@code /DocMDP} certification entry is present
     */
    public record Presence(boolean signed, boolean hasDss, boolean hasDocMdp) {

        /** No signature material found. */
        public static final Presence NONE = new Presence(false, false, false);

        /** True when any signature material is present. */
        public boolean any() {
            return signed || hasDss || hasDocMdp;
        }
    }

    private static final byte[] BYTE_RANGE = ascii("/ByteRange");
    private static final byte[] TYPE_SIG = ascii("/Type/Sig");
    private static final byte[] TYPE_SPACE_SIG = ascii("/Type /Sig");
    private static final byte[] DOC_TIME_STAMP = ascii("/DocTimeStamp");
    private static final byte[] DSS = ascii("/DSS");
    private static final byte[] DOC_MDP = ascii("/DocMDP");

    // Streaming scan parameters. PATH_TAIL keeps enough history behind each
    // chunk that a marker (or a /ByteRange array) straddling a chunk boundary
    // is seen whole in the next window.
    static final int PATH_CHUNK = 64 * 1024;
    private static final int PATH_TAIL = 8192;

    private PdfSignatureGuard() {}

    /** Inspect PDF bytes for signature material. */
    public static Presence inspect(byte[] pdf) {
        if (pdf == null || pdf.length == 0) {
            return Presence.NONE;
        }
        boolean signed = hasNameToken(pdf, TYPE_SIG)
                || hasNameToken(pdf, TYPE_SPACE_SIG)
                || hasNameToken(pdf, DOC_TIME_STAMP)
                || hasByteRangeArray(pdf);
        boolean hasDss = hasNameToken(pdf, DSS);
        boolean hasDocMdp = hasNameToken(pdf, DOC_MDP);
        return signed || hasDss || hasDocMdp
                ? new Presence(signed, hasDss, hasDocMdp) : Presence.NONE;
    }

    /** Inspect a PDF file for signature material without loading it whole. */
    public static Presence inspect(Path pdf) throws IOException {
        boolean signed = false;
        boolean hasDss = false;
        boolean hasDocMdp = false;
        byte[] tail = new byte[0];
        byte[] chunk = new byte[PATH_CHUNK];
        try (InputStream in = Files.newInputStream(pdf)) {
            int n;
            while ((n = in.read(chunk)) >= 0) {
                if (n == 0) {
                    continue;
                }
                byte[] window = new byte[tail.length + n];
                System.arraycopy(tail, 0, window, 0, tail.length);
                System.arraycopy(chunk, 0, window, tail.length, n);
                Presence p = inspect(window);
                signed |= p.signed();
                hasDss |= p.hasDss();
                hasDocMdp |= p.hasDocMdp();
                int keep = Math.min(PATH_TAIL, window.length);
                tail = Arrays.copyOfRange(window, window.length - keep, window.length);
            }
        }
        return signed || hasDss || hasDocMdp
                ? new Presence(signed, hasDss, hasDocMdp) : Presence.NONE;
    }

    /**
     * Refuse an operation on signed bytes.
     *
     * @throws JPDFiumException when a signature is present; the operation would
     *         rewrite the signed bytes and invalidate the signature
     */
    public static void requireUnsigned(byte[] pdf, String operation) {
        Presence p = inspect(pdf);
        if (p.signed()) {
            throw refused(operation, p);
        }
    }

    /** Path variant of {@link #requireUnsigned(byte[], String)}. */
    public static void requireUnsigned(Path pdf, String operation) throws IOException {
        Presence p = inspect(pdf);
        if (p.signed()) {
            throw refused(operation, p);
        }
    }

    private static JPDFiumException refused(String operation, Presence p) {
        StringBuilder detail = new StringBuilder("a digital signature");
        if (p.hasDocMdp()) {
            detail.append(" with /DocMDP certification");
        }
        if (p.hasDss()) {
            detail.append(" and a /DSS Document Security Store (LTV data)");
        }
        return new JPDFiumException(operation + " would rewrite the document and invalidate "
                + detail + "; remove the signature first or use a tool that appends"
                + " an incremental update");
    }

    private static boolean hasByteRangeArray(byte[] pdf) {
        int from = 0;
        while (true) {
            int at = indexOf(pdf, BYTE_RANGE, from);
            if (at < 0) {
                return false;
            }
            if (byteRangeArrayAt(pdf, at + BYTE_RANGE.length)) {
                return true;
            }
            from = at + BYTE_RANGE.length;
        }
    }

    /** A signature /ByteRange is a direct array of four non-negative integers. */
    private static boolean byteRangeArrayAt(byte[] pdf, int pos) {
        pos = skipPdfSpace(pdf, pos);
        if (pos >= pdf.length || pdf[pos] != '[') {
            return false;
        }
        pos++;
        for (int i = 0; i < 4; i++) {
            pos = skipPdfSpace(pdf, pos);
            if (pos >= pdf.length || pdf[pos] < '0' || pdf[pos] > '9') {
                return false;
            }
            long value = 0;
            while (pos < pdf.length && pdf[pos] >= '0' && pdf[pos] <= '9') {
                value = value * 10 + (pdf[pos++] - '0');
                if (value > Integer.MAX_VALUE) {
                    return false;
                }
            }
        }
        pos = skipPdfSpace(pdf, pos);
        return pos < pdf.length && pdf[pos] == ']';
    }

    /** True when the name token occurs with a delimiter (or EOF) after it. */
    private static boolean hasNameToken(byte[] pdf, byte[] token) {
        int from = 0;
        while (true) {
            int at = indexOf(pdf, token, from);
            if (at < 0) {
                return false;
            }
            int after = at + token.length;
            if (after >= pdf.length || isDelimiter(pdf[after])) {
                return true;
            }
            from = at + 1;
        }
    }

    private static boolean isDelimiter(byte b) {
        return b == ' ' || b == '\t' || b == '\r' || b == '\n' || b == '\f' || b == 0
                || b == '(' || b == ')' || b == '<' || b == '>' || b == '[' || b == ']'
                || b == '{' || b == '}' || b == '/' || b == '%';
    }

    private static int skipPdfSpace(byte[] pdf, int pos) {
        for (;;) {
            while (pos < pdf.length
                    && (pdf[pos] == ' ' || pdf[pos] == '\t' || pdf[pos] == '\r'
                            || pdf[pos] == '\n' || pdf[pos] == '\f')) {
                pos++;
            }
            if (pos >= pdf.length || pdf[pos] != '%') {
                return pos;
            }
            while (pos < pdf.length && pdf[pos] != '\n' && pdf[pos] != '\r') {
                pos++;
            }
        }
    }

    private static int indexOf(byte[] haystack, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static byte[] ascii(String s) {
        byte[] b = new byte[s.length()];
        for (int i = 0; i < s.length(); i++) {
            b[i] = (byte) s.charAt(i);
        }
        return b;
    }
}
