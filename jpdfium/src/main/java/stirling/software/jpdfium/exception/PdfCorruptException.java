package stirling.software.jpdfium.exception;

import java.io.Serial;

public class PdfCorruptException extends JPDFiumException {
    @Serial
    private static final long serialVersionUID = 1L;
    public PdfCorruptException(String msg) { super(msg); }
    public PdfCorruptException(String msg, Throwable cause) { super(msg, cause); }
    public PdfCorruptException(String msg, int nativeCode) { super(msg, nativeCode); }
    public PdfCorruptException(String msg, Throwable cause, int nativeCode) { super(msg, cause, nativeCode); }
}
