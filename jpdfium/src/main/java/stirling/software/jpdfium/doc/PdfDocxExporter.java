package stirling.software.jpdfium.doc;

import stirling.software.jpdfium.PdfDocument;
import stirling.software.jpdfium.exception.JPDFiumException;
import stirling.software.jpdfium.text.PageText;
import stirling.software.jpdfium.text.PdfTextExtractor;
import stirling.software.jpdfium.text.TextChar;
import stirling.software.jpdfium.text.TextLine;
import stirling.software.jpdfium.text.TextWord;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Minimal PDF-to-DOCX exporter: extracted text lines become DOCX paragraphs
 * and words become runs carrying the extracted font name and size.
 *
 * <p>The point of this exporter is character spacing. PDF text can
 * carry tracking (the {@code Tc} operator, also produced by letter-spaced
 * headings); DOCX carries the same idea as {@code <w:spacing w:val="..."/>}
 * on a run's {@code <w:rPr>}, valued in twentieths of a point (twips, so
 * 3&nbsp;pt of tracking is {@code val="60"}). When a run shows uniform
 * tracking, the spacing element is emitted; untracked runs emit none.
 *
 * <p><b>How tracking is detected.</b> This library exposes tight glyph
 * boxes, so the visible gap between two glyphs is
 * {@code next.x - (curr.x + curr.width) = rightBearing + leftBearing + Tc}:
 * a constant {@code Tc} shifts every gap in a run by the same amount, but
 * the natural bearing sum is not zero and is not directly observable
 * (no glyph-advance API is exposed). {@link #detectSpacingTwips} therefore
 * estimates {@code Tc} as the median intra-word gap minus a natural-gap
 * baseline of {@value #NATURAL_GAP_RATIO} of the font size (the median
 * bearing sum for ordinary Latin text fonts), and only reports a value
 * when the gaps are uniform (small interquartile range), at least
 * {@value #MIN_GAPS} gaps support the estimate, and the estimate clears
 * {@value #MIN_TRACKING_POINTS} pt in magnitude. Negative values (tight
 * tracking) are reported the same way. This is a heuristic recovery, not
 * an exact readback of {@code Tc}: on the synthetic fixtures
 * ({@code synth/docx-spacing/}) a true {@code Tc 3} recovers as 63 twips
 * (heading) / 71 twips (repeated glyphs) and {@code Tc -1} as -17 twips.
 *
 * <p><b>Honest scope.</b> Text, font name, font size and character spacing
 * only. No images, tables, columns, colour, bold/italic synthesis, or
 * layout beyond line/word order from {@link PdfTextExtractor}. The output
 * is a minimal three-part package ({@code [Content_Types].xml},
 * {@code _rels/.rels}, {@code word/document.xml}) that Word/LibreOffice
 * open, not a full fidelity converter.
 */
public final class PdfDocxExporter {

    /** Median natural bearing sum between glyphs, as a fraction of font size. */
    static final double NATURAL_GAP_RATIO = 0.10;

    /** Minimum intra-word gaps needed before tracking is reported. */
    static final int MIN_GAPS = 4;

    /** Minimum |tracking| in points before a spacing value is reported. */
    static final double MIN_TRACKING_POINTS = 0.70;

    private static final double MIN_TRACKING_RATIO = 0.045;
    private static final double MAX_IQR_POINTS = 1.5;
    private static final double MAX_IQR_RATIO = 0.30;

    private static final String CONTENT_TYPES_XML =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
            + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
            + "<Default Extension=\"rels\" "
            + "ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
            + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
            + "<Override PartName=\"/word/document.xml\" "
            + "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
            + "</Types>\n";

    private static final String RELS_XML =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
            + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
            + "<Relationship Id=\"rId1\" "
            + "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" "
            + "Target=\"word/document.xml\"/>"
            + "</Relationships>\n";

    private PdfDocxExporter() {}

    /**
     * Export an open PDF document as a DOCX package.
     *
     * @param doc open PDF document
     * @return DOCX file bytes (a zip archive)
     */
    public static byte[] export(PdfDocument doc) {
        return exportPages(PdfTextExtractor.extractAll(doc));
    }

    /**
     * Export already-extracted pages as a DOCX package.
     *
     * @param pages extracted text per page, in order
     * @return DOCX file bytes (a zip archive)
     */
    public static byte[] exportPages(List<PageText> pages) {
        String documentXml = buildDocumentXml(pages);
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
            addEntry(zip, "[Content_Types].xml", CONTENT_TYPES_XML);
            addEntry(zip, "_rels/.rels", RELS_XML);
            addEntry(zip, "word/document.xml", documentXml);
        } catch (IOException e) {
            throw new JPDFiumException("failed to build DOCX package", e);
        }
        return buffer.toByteArray();
    }

    /**
     * Build {@code word/document.xml} for the given pages: one paragraph per
     * extracted line, one run per contiguous same-font/same-size word group.
     *
     * @param pages extracted text per page, in order
     * @return the document XML, including the XML declaration
     */
    public static String buildDocumentXml(List<PageText> pages) {
        StringBuilder xml = new StringBuilder(1024);
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n");
        xml.append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">");
        xml.append("<w:body>");
        boolean firstPage = true;
        for (PageText page : pages) {
            if (!firstPage) {
                xml.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
            }
            firstPage = false;
            for (TextLine line : page.lines()) {
                appendLine(xml, line);
            }
        }
        xml.append("<w:sectPr><w:pgSz w:w=\"12240\" w:h=\"15840\"/></w:sectPr>");
        xml.append("</w:body></w:document>\n");
        return xml.toString();
    }

    /**
     * Estimate uniform character tracking over a word group, in twips
     * (twentieths of a point) for a DOCX {@code w:spacing} value.
     *
     * <p>Returns {@code 0} when no tracking should be emitted: fewer than
     * {@value #MIN_GAPS} usable intra-word gaps, wildly non-uniform gaps
     * (justified/columnar spacing, vertical text), or an estimated tracking
     * below {@value #MIN_TRACKING_POINTS} pt in magnitude. See the class
     * documentation for the estimator and its limits.
     *
     * @param words words of one run segment (same font/size in practice;
     *              mixed sizes are handled by normalising each gap)
     * @return spacing in twips, or {@code 0} for none
     */
    public static int detectSpacingTwips(List<TextWord> words) {
        if (words == null || words.isEmpty()) {
            return 0;
        }
        List<Double> estimates = new ArrayList<>();
        List<Double> sizes = new ArrayList<>();
        for (TextWord word : words) {
            List<TextChar> chars = word.chars();
            for (int i = 0; i + 1 < chars.size(); i++) {
                TextChar curr = chars.get(i);
                TextChar next = chars.get(i + 1);
                if (curr.fontSize() <= 0 || next.fontSize() <= 0
                        || curr.width() <= 0 || next.width() <= 0) {
                    continue;
                }
                // Same baseline: reject vertical/rotated neighbours and
                // line-break artefacts whose boxes do not advance in x.
                if (next.x() <= curr.x()) {
                    continue;
                }
                float yTolerance = Math.max(curr.height(), next.height()) * 0.5f;
                if (Math.abs(next.y() - curr.y()) > yTolerance) {
                    continue;
                }
                double gap = next.x() - (curr.x() + curr.width());
                estimates.add(gap - NATURAL_GAP_RATIO * curr.fontSize());
                sizes.add((double) curr.fontSize());
            }
        }
        if (estimates.size() < MIN_GAPS) {
            return 0;
        }
        Collections.sort(estimates);
        double median = percentile(estimates, 0.5);
        double iqr = percentile(estimates, 0.75) - percentile(estimates, 0.25);
        double medianSize = percentile(sortedCopy(sizes), 0.5);
        if (iqr > Math.max(MAX_IQR_POINTS, MAX_IQR_RATIO * medianSize)) {
            return 0;
        }
        double threshold = Math.max(MIN_TRACKING_POINTS, MIN_TRACKING_RATIO * medianSize);
        if (Math.abs(median) < threshold) {
            return 0;
        }
        return (int) Math.round(median * 20.0);
    }

    private static void appendLine(StringBuilder xml, TextLine line) {
        xml.append("<w:p>");
        List<TextWord> segment = new ArrayList<>();
        String segmentKey = null;
        for (TextWord word : line.words()) {
            String key = wordKey(word);
            if (segmentKey != null && !segmentKey.equals(key)) {
                appendRun(xml, segment, true);
                segment.clear();
            }
            segmentKey = key;
            segment.add(word);
        }
        if (!segment.isEmpty()) {
            appendRun(xml, segment, false);
        }
        xml.append("</w:p>");
    }

    private static void appendRun(StringBuilder xml, List<TextWord> words, boolean trailingSpace) {
        TextChar first = firstSizedChar(words);
        xml.append("<w:r><w:rPr>");
        String fontName = first != null ? cleanFontName(first.fontName()) : "";
        if (!fontName.isEmpty()) {
            xml.append("<w:rFonts w:ascii=\"").append(escapeXml(fontName, true))
                    .append("\" w:hAnsi=\"").append(escapeXml(fontName, true)).append("\"/>");
        }
        int spacingTwips = detectSpacingTwips(words);
        if (spacingTwips != 0) {
            xml.append("<w:spacing w:val=\"").append(spacingTwips).append("\"/>");
        }
        if (first != null && first.fontSize() > 0) {
            long halfPoints = Math.round(first.fontSize() * 2.0);
            if (halfPoints > 0) {
                xml.append("<w:sz w:val=\"").append(halfPoints).append("\"/>");
            }
        }
        xml.append("</w:rPr><w:t xml:space=\"preserve\">");
        for (int i = 0; i < words.size(); i++) {
            if (i > 0) {
                xml.append(' ');
            }
            xml.append(escapeXml(words.get(i).text(), false));
        }
        if (trailingSpace) {
            xml.append(' ');
        }
        xml.append("</w:t></w:r>");
    }

    private static String wordKey(TextWord word) {
        TextChar first = firstSizedChar(List.of(word));
        if (first == null) {
            return "";
        }
        // Bucket size to half-points so 11.99/12.01 from extraction group together.
        long halfPoints = Math.round(first.fontSize() * 2.0);
        return cleanFontName(first.fontName()) + '|' + halfPoints;
    }

    private static TextChar firstSizedChar(List<TextWord> words) {
        for (TextWord word : words) {
            for (TextChar ch : word.chars()) {
                if (ch.fontSize() > 0) {
                    return ch;
                }
            }
        }
        return null;
    }

    /** Strip a subset prefix ({@code ABCDEF+}) and surrounding whitespace. */
    static String cleanFontName(String fontName) {
        if (fontName == null) {
            return "";
        }
        String name = fontName.trim();
        int plus = name.indexOf('+');
        if (plus > 0 && plus <= 10 && name.substring(0, plus).chars().allMatch(c -> c >= 'A' && c <= 'Z')) {
            name = name.substring(plus + 1).trim();
        }
        return name;
    }

    private static double percentile(List<Double> sorted, double fraction) {
        if (sorted.isEmpty()) {
            return 0;
        }
        double position = fraction * (sorted.size() - 1);
        int lower = (int) Math.floor(position);
        int upper = (int) Math.ceil(position);
        if (lower == upper) {
            return sorted.get(lower);
        }
        double weight = position - lower;
        return sorted.get(lower) * (1.0 - weight) + sorted.get(upper) * weight;
    }

    private static List<Double> sortedCopy(List<Double> values) {
        List<Double> copy = new ArrayList<>(values);
        Collections.sort(copy);
        return copy;
    }

    private static void addEntry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static String escapeXml(String text, boolean attribute) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if ((cp < 0x20 && cp != '\t') || cp == 0xFFFE || cp == 0xFFFF) {
                continue;
            }
            switch (cp) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append(attribute ? "&quot;" : "\"");
                case '\'' -> out.append(attribute ? "&apos;" : "'");
                default -> out.appendCodePoint(cp);
            }
        }
        return out.toString();
    }
}
