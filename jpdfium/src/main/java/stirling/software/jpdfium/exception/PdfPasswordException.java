package stirling.software.jpdfium.exception;

import java.io.Serial;

public class PdfPasswordException extends JPDFiumException {
    @Serial
    private static final long serialVersionUID = 1L;
    public PdfPasswordException(String msg) { super(msg); }
    public PdfPasswordException(String msg, Throwable cause) { super(msg, cause); }
    public PdfPasswordException(String msg, int nativeCode) { super(msg, nativeCode); }
    public PdfPasswordException(String msg, Throwable cause, int nativeCode) { super(msg, cause, nativeCode); }
}
