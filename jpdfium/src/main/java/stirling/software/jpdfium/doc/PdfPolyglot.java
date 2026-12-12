package stirling.software.jpdfium.doc;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.EnumSet;
import java.util.Set;

/**
 * Detects PDF polyglots: files that are also readable as something else because
 * bytes precede the {@code %PDF-} header, a second header line is present, or a
 * payload follows the final {@code %%EOF} marker.
 *
 * <p>Detection is advisory only. {@link PdfPolyglot#inspect} never changes what
 * {@link stirling.software.jpdfium.PdfDocument} opens; callers that forward files
 * to other tools (sniffers, browsers, unzip) should surface the findings, because
 * those tools may classify the same bytes differently.
 *
 * <p>Bounds: the header is searched in the first {@value #HEADER_WINDOW_BYTES}
 * bytes (1 MiB). The native parser itself only scans the first
 * {@value #NATIVE_HEADER_WINDOW_BYTES} bytes, which is why a header beyond that
 * window is reported separately.
 */
public final class PdfPolyglot {

    /** How far into the file the header search looks. */
    public static final int HEADER_WINDOW_BYTES = 1 << 20;

    /** How far the native parser scans for {@code %PDF} (exclusive bound is 1025). */
    public static final int NATIVE_HEADER_WINDOW_BYTES = 1024;

    /** One way a file can be more than a plain PDF. */
    public enum Finding {
        /** Bytes before the header, within the native parser window. */
        HEADER_OFFSET,
        /** Header beyond the native parser window (the native open rejects it). */
        HEADER_BEYOND_NATIVE_WINDOW,
        /** The bytes before the header start with markup ({@code <}). */
        HTML_PREFIX,
        /** A second {@code %PDF-} line before the first object area. */
        DUAL_HEADER,
        /** {@code %PDF} without a well-formed {@code -}digit any digit version. */
        MALFORMED_HEADER,
        /** Non-whitespace data after the last {@code %%EOF} marker. */
        TRAILING_DATA,
        /** A zip local-file header ({@code PK\003\004}) right after {@code %%EOF}. */
        ZIP_APPENDAGE
    }

    /**
     * Outcome of an inspection.
     *
     * @param headerOffset offset of the first {@code %PDF}, or -1 when none was found in the window
     * @param findings every polyglot trait found (empty for a plain PDF)
     */
    public record Report(int headerOffset, Set<Finding> findings) {
        public Report {
            findings = findings.isEmpty() ? Set.of() : Set.copyOf(findings);
        }

        /** @return true when the file is more than a plain PDF */
        public boolean isPolyglot() {
            return !findings.isEmpty();
        }
    }

    private static final byte[] HEADER = "%PDF".getBytes(StandardCharsets.ISO_8859_1);

    private static final byte[] EOF = "%%EOF".getBytes(StandardCharsets.ISO_8859_1);

    private static final byte[] ZIP = {'P', 'K', 3, 4};

    private PdfPolyglot() {}

    /** Inspect in-memory PDF bytes (header window and whole-array EOF search). */
    public static Report inspect(byte[] data) {
        EnumSet<Finding> findings = EnumSet.noneOf(Finding.class);
        int header = indexOf(data, HEADER, 0, Math.min(data.length, HEADER_WINDOW_BYTES));
        classifyHeader(data, header, findings);
        int eof = lastIndexOf(data, EOF, 0, data.length);
        if (eof >= 0) {
            int tail = skipWhitespace(data, eof + EOF.length, data.length);
            if (tail < data.length) {
                findings.add(matches(data, tail, ZIP) ? Finding.ZIP_APPENDAGE : Finding.TRAILING_DATA);
            }
        }
        return new Report(header, findings);
    }

    /** Inspect a file, reading only the head and tail windows. */
    public static Report inspect(Path file) throws IOException {
        long size = Files.size(file);
        byte[] head;
        byte[] tail;
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ)) {
            head = read(channel, 0, (int) Math.min(size, HEADER_WINDOW_BYTES));
            long from = Math.max(0, size - HEADER_WINDOW_BYTES);
            tail = read(channel, from, (int) (size - from));
        }
        EnumSet<Finding> findings = EnumSet.noneOf(Finding.class);
        int header = indexOf(head, HEADER, 0, head.length);
        classifyHeader(head, header, findings);
        int eof = lastIndexOf(tail, EOF, 0, tail.length);
        if (eof < 0) {
            if (size > tail.length) {
                findings.add(Finding.TRAILING_DATA);
            }
        } else {
            int tailStart = skipWhitespace(tail, eof + EOF.length, tail.length);
            if (tailStart < tail.length) {
                findings.add(matches(tail, tailStart, ZIP) ? Finding.ZIP_APPENDAGE : Finding.TRAILING_DATA);
            }
        }
        return new Report(header, findings);
    }

    private static void classifyHeader(byte[] data, int header, EnumSet<Finding> findings) {
        if (header > NATIVE_HEADER_WINDOW_BYTES) {
            findings.add(Finding.HEADER_BEYOND_NATIVE_WINDOW);
        } else if (header > 0) {
            findings.add(Finding.HEADER_OFFSET);
        }
        if (header < 0) {
            return;
        }
        if (!wellFormedHeader(data, header)) {
            findings.add(Finding.MALFORMED_HEADER);
        }
        if (header > 0 && isHtml(data, header)) {
            findings.add(Finding.HTML_PREFIX);
        }
        if (secondHeader(data, header)) {
            findings.add(Finding.DUAL_HEADER);
        }
    }

    private static boolean wellFormedHeader(byte[] data, int at) {
        return at + 8 <= data.length && data[at + 4] == '-' && digit(data[at + 5]) && digit(data[at + 7]);
    }

    private static boolean digit(byte b) {
        return b >= '0' && b <= '9';
    }

    private static boolean isHtml(byte[] data, int header) {
        int at = skipWhitespace(data, 0, header);
        return at < header && data[at] == '<';
    }

    private static boolean secondHeader(byte[] data, int header) {
        for (int i = header + 1; i + 5 <= Math.min(data.length, HEADER_WINDOW_BYTES); i++) {
            if ((data[i - 1] == '\n' || data[i - 1] == '\r')
                    && data[i] == '%' && data[i + 1] == 'P' && data[i + 2] == 'D' && data[i + 3] == 'F'
                    && data[i + 4] == '-') {
                return true;
            }
        }
        return false;
    }

    private static byte[] read(FileChannel channel, long from, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        channel.position(from);
        while (buffer.hasRemaining() && channel.read(buffer) >= 0) {
            // fill the window
        }
        buffer.flip();
        byte[] bytes = new byte[buffer.remaining()];
        buffer.get(bytes);
        return bytes;
    }

    private static boolean whitespace(byte b) {
        return b == 0 || b == 9 || b == 10 || b == 12 || b == 13 || b == 32;
    }

    private static int skipWhitespace(byte[] data, int from, int to) {
        int at = from;
        while (at < to && whitespace(data[at])) {
            at++;
        }
        return at;
    }

    private static boolean matches(byte[] data, int at, byte[] word) {
        if (at + word.length > data.length) {
            return false;
        }
        for (int i = 0; i < word.length; i++) {
            if (data[at + i] != word[i]) {
                return false;
            }
        }
        return true;
    }

    private static int indexOf(byte[] data, byte[] word, int from, int to) {
        for (int i = Math.max(0, from); i + word.length <= to; i++) {
            if (matches(data, i, word)) {
                return i;
            }
        }
        return -1;
    }

    private static int lastIndexOf(byte[] data, byte[] word, int from, int to) {
        for (int i = Math.min(to, data.length) - word.length; i >= from; i--) {
            if (matches(data, i, word)) {
                return i;
            }
        }
        return -1;
    }
}
