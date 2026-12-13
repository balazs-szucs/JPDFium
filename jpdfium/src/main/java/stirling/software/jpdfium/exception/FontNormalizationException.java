package stirling.software.jpdfium.exception;

import java.io.Serial;

/**
 * Font normalization was refused, or could not be completed, instead of
 * silently reporting that nothing was done.
 *
 * <p>Thrown by the live-document {@code FontNormalizer} entry points: the
 * native {@code jpdfium_font_normalize_page} bridge is a stub and
 * there is no native export that reloads a rewritten document into an open
 * {@code PdfDocument} handle, so page normalization cannot mutate the open
 * document from Java. Callers should use the byte-array normalization API,
 * which returns rewritten PDF bytes the caller can reopen.
 */
public class FontNormalizationException extends JPDFiumException {

    @Serial
    private static final long serialVersionUID = 1L;

    public FontNormalizationException(String msg) {
        super(msg);
    }

    public FontNormalizationException(String msg, Throwable cause) {
        super(msg, cause);
    }
}
