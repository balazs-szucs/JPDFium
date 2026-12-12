package stirling.software.jpdfium.exception;

import java.io.Serial;

/**
 * Thrown when an incremental save is attempted on a signed document that was
 * modified after it was opened. The appended revision would change objects
 * the existing signature covers, invalidating it for viewers that enforce
 * the signature's certification or permissions.
 */
public class SignedSaveException extends JPDFiumException {
    @Serial
    private static final long serialVersionUID = 1L;

    public SignedSaveException(String msg) {
        super(msg);
    }
}
