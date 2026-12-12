package stirling.software.jpdfium.exception;

import java.io.Serial;

/**
 * A required codepoint has no glyph in any font offered for it.
 *
 * <p>Thrown only under an explicit fail-on-missing policy; the default
 * subsetting and shaping paths keep their historical silent behaviour.
 */
public class MissingGlyphException extends JPDFiumException {

    @Serial
    private static final long serialVersionUID = 1L;

    public MissingGlyphException(String msg) {
        super(msg);
    }
}
