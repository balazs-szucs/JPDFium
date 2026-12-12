/**
 * Font inspection and repair.
 *
 * <p>{@link FontInfo} is the lightweight (name, type, embedded) view produced by
 * {@code PdfFontAuditor.listFonts}. {@link FontNormalizer} repairs fonts whose missing
 * {@code /ToUnicode} or {@code /W} data causes garbled text extraction and
 * failed redaction.
 *
 * @see FontNormalizer
 */
package stirling.software.jpdfium.fonts;
