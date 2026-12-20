package stirling.software.jpdfium.text;

import stirling.software.jpdfium.PdfDocument;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Extracts tables from PDF pages using geometric clustering of text positions.
 *
 * <p>The algorithm works by:
 * <ol>
 *   <li>Extracting all words with bounding boxes from a page</li>
 *   <li>Detecting vertical column boundaries by clustering X intervals</li>
 *   <li>Detecting horizontal row boundaries by clustering Y positions</li>
 *   <li>Assigning words to grid cells based on their position</li>
 * </ol>
 *
 * <pre>{@code
 * try (PdfDocument doc = PdfDocument.open(Path.of("report.pdf"))) {
 *     List<Table> tables = PdfTableExtractor.extract(doc, 0);
 *     for (Table t : tables) {
 *         System.out.printf("Table: %d rows x %d cols%n", t.rowCount(), t.colCount());
 *         System.out.println(t.toCsv());
 *     }
 * }
 * }</pre>
 */
public final class PdfTableExtractor {

    /** Minimum number of columns for a region to be classified as a table. */
    private static final int MIN_COLUMNS = 2;
    /** Minimum number of data rows for a region to be classified as a table. */
    private static final int MIN_ROWS = 2;
    /** Tolerance for grouping words into the same row (fraction of typical line height). */
    private static final float ROW_TOLERANCE = 0.4f;
    /** Tolerance for merging word intervals into a cell (fraction of typical char width). */
    private static final float COL_TOLERANCE_FACTOR = 1.5f;

    private PdfTableExtractor() {}

    /**
     * Extract tables from a specific page.
     *
     * @param doc       open PDF document
     * @param pageIndex zero-based page index
     * @return list of detected tables (may be empty)
     */
    public static List<Table> extract(PdfDocument doc, int pageIndex) {
        Objects.requireNonNull(doc, "doc");
        PageText pageText = PdfTextExtractor.extractPage(doc, pageIndex);
        return extractFromPageText(pageText);
    }

    /**
     * Extract tables from all pages.
     *
     * @param doc open PDF document
     * @return map of page index to list of tables on that page
     */
    public static Map<Integer, List<Table>> extractAll(PdfDocument doc) {
        Objects.requireNonNull(doc, "doc");
        Map<Integer, List<Table>> results = new LinkedHashMap<>();
        for (int i = 0; i < doc.pageCount(); i++) {
            List<Table> tables = extract(doc, i);
            if (!tables.isEmpty()) {
                results.put(i, tables);
            }
        }
        return results;
    }

    /**
     * Extract tables from pre-extracted page text.
     */
    static List<Table> extractFromPageText(PageText pageText) {
        Objects.requireNonNull(pageText, "pageText");
        List<TextWord> allWords = new ArrayList<>(pageText.wordCount());
        for (TextLine line : pageText.lines()) {
            for (TextWord word : line.words()) {
                if (isUsableWord(word)) {
                    allWords.add(word);
                }
            }
        }
        if (allWords.size() < MIN_COLUMNS * MIN_ROWS) {
            return List.of();
        }

        float typicalHeight = medianHeight(allWords);
        if (typicalHeight <= 0f) {
            return List.of();
        }

        float typicalCharWidth = medianCharWidth(allWords);
        if (typicalCharWidth <= 0f) {
            return List.of();
        }

        List<WordRow> wordRows = groupIntoRows(allWords, typicalHeight * ROW_TOLERANCE);
        if (wordRows.size() < MIN_ROWS) {
            return List.of();
        }

        float[] boundaries = detectColumnBoundaries(wordRows, typicalCharWidth);
        if (boundaries.length + 1 < MIN_COLUMNS) {
            return List.of();
        }

        return buildTables(wordRows, boundaries);
    }

    private static boolean isUsableWord(TextWord word) {
        float x = word.x();
        float y = word.y();
        float width = word.width();
        float height = word.height();
        if (!Float.isFinite(x) || !Float.isFinite(y)
                || !Float.isFinite(width) || !Float.isFinite(height)) {
            return false;
        }
        if (width <= 0f || height < 0f) {
            return false;
        }
        for (TextChar c : word.chars()) {
            if (!Character.isWhitespace(c.unicode())) {
                return true;
            }
        }
        return false;
    }

    private static float medianHeight(List<TextWord> words) {
        float[] heights = new float[words.size()];
        int count = 0;
        for (TextWord word : words) {
            float height = word.height();
            if (Float.isFinite(height) && height > 0f) {
                heights[count++] = height;
            }
        }
        if (count == 0) {
            return 0f;
        }
        Arrays.sort(heights, 0, count);
        return heights[count / 2];
    }

    private static float medianCharWidth(List<TextWord> words) {
        float[] charWidths = new float[words.size()];
        int charWidthCount = 0;
        float[] wordWidths = new float[words.size()];
        int wordWidthCount = 0;
        for (TextWord word : words) {
            float width = word.width();
            if (!Float.isFinite(width) || width <= 0f) {
                continue;
            }
            wordWidths[wordWidthCount++] = width;
            int charCount = word.chars().size();
            if (charCount > 0) {
                charWidths[charWidthCount++] = width / charCount;
            }
        }
        if (charWidthCount > 0) {
            Arrays.sort(charWidths, 0, charWidthCount);
            return charWidths[charWidthCount / 2];
        }
        if (wordWidthCount > 0) {
            Arrays.sort(wordWidths, 0, wordWidthCount);
            return wordWidths[wordWidthCount / 2];
        }
        return 0f;
    }

    /**
     * Group words into rows by anchoring each row to its running mean Y position.
     * Returns rows sorted top-to-bottom (descending Y in PDF coordinates).
     */
    private static List<WordRow> groupIntoRows(List<TextWord> words, float tolerance) {
        List<TextWord> sorted = new ArrayList<>(words);
        sorted.sort((a, b) -> {
            int byY = Float.compare(b.y(), a.y());
            return byY != 0 ? byY : Float.compare(a.x(), b.x());
        });

        List<WordRow> rows = new ArrayList<>();
        List<TextWord> currentRow = new ArrayList<>();
        double sumY = 0.0;

        for (TextWord word : sorted) {
            if (!currentRow.isEmpty()) {
                float anchorY = (float) (sumY / currentRow.size());
                if (Math.abs(word.y() - anchorY) > tolerance) {
                    rows.add(toWordRow(currentRow, sumY));
                    currentRow = new ArrayList<>();
                    sumY = 0.0;
                }
            }
            currentRow.add(word);
            sumY += word.y();
        }
        if (!currentRow.isEmpty()) {
            rows.add(toWordRow(currentRow, sumY));
        }
        return rows;
    }

    private static WordRow toWordRow(List<TextWord> words, double sumY) {
        List<TextWord> ordered = new ArrayList<>(words);
        ordered.sort((a, b) -> Float.compare(a.x(), b.x()));
        return new WordRow(List.copyOf(ordered), (float) (sumY / words.size()));
    }

    /**
     * Detect column boundaries from vertical gutters in word X intervals.
     * Returns boundary X positions; column count is boundaries.length + 1.
     */
    private static float[] detectColumnBoundaries(List<WordRow> rows, float typicalCharWidth) {
        float tolerance = typicalCharWidth * COL_TOLERANCE_FACTOR;

        int maxIntervals = 0;
        for (WordRow row : rows) {
            maxIntervals += row.words.size();
        }
        float[] intervalStarts = new float[maxIntervals];
        float[] intervalEnds = new float[maxIntervals];
        int intervalCount = 0;
        for (WordRow row : rows) {
            intervalCount = mergeRowIntervals(
                    row.words, tolerance, intervalStarts, intervalEnds, intervalCount);
        }
        if (intervalCount == 0) {
            return new float[0];
        }

        long[] events = new long[intervalCount * 2];
        for (int i = 0; i < intervalCount; i++) {
            events[2 * i] = encodeEvent(intervalStarts[i], true);
            events[2 * i + 1] = encodeEvent(intervalEnds[i], false);
        }
        Arrays.sort(events);

        CoreSegments strict = sweep(events, Math.min(2, rows.size()), tolerance, intervalCount);
        CoreSegments loose = sweep(events, 1, tolerance, intervalCount);
        CoreSegments segments = loose.count > strict.count ? loose : strict;
        if (segments.count < MIN_COLUMNS) {
            return new float[0];
        }

        float[] boundaries = new float[segments.count - 1];
        for (int i = 0; i < boundaries.length; i++) {
            boundaries[i] = findBoundary(
                    rows, segments.starts[i], segments.ends[i],
                    segments.starts[i + 1], segments.ends[i + 1]);
        }
        return boundaries;
    }

    private static int mergeRowIntervals(
            List<TextWord> words, float tolerance,
            float[] starts, float[] ends, int count) {
        if (words.isEmpty()) {
            return count;
        }
        float currentStart = words.getFirst().x();
        float currentEnd = currentStart + words.getFirst().width();
        for (int i = 1; i < words.size(); i++) {
            TextWord word = words.get(i);
            float start = word.x();
            float end = start + word.width();
            if (start - currentEnd <= tolerance) {
                if (end > currentEnd) {
                    currentEnd = end;
                }
            } else {
                starts[count] = currentStart;
                ends[count] = currentEnd;
                count++;
                currentStart = start;
                currentEnd = end;
            }
        }
        starts[count] = currentStart;
        ends[count] = currentEnd;
        return count + 1;
    }

    private static CoreSegments sweep(
            long[] events, int threshold, float mergeTolerance, int maxSegments) {
        float[] starts = new float[maxSegments];
        float[] ends = new float[maxSegments];
        int count = 0;
        int coverage = 0;
        int i = 0;
        while (i < events.length) {
            long key = events[i] & ~1L;
            float x = eventX(key);
            while (i < events.length && (events[i] & ~1L) == key) {
                coverage += (events[i] & 1L) == 0L ? -1 : 1;
                i++;
            }
            if (i < events.length) {
                float nextX = eventX(events[i] & ~1L);
                if (coverage >= threshold && nextX > x) {
                    if (count > 0 && x - ends[count - 1] <= mergeTolerance) {
                        ends[count - 1] = nextX;
                    } else {
                        starts[count] = x;
                        ends[count] = nextX;
                        count++;
                    }
                }
            }
        }
        return new CoreSegments(starts, ends, count);
    }

    private static long encodeEvent(float x, boolean start) {
        int bits = Float.floatToIntBits(x);
        int sortable = bits ^ ((bits >> 31) & 0x7fffffff);
        return ((sortable & 0xffffffffL) << 32) | (start ? 1L : 0L);
    }

    private static float eventX(long event) {
        int sortable = (int) (event >>> 32);
        int bits = sortable ^ ((sortable >> 31) & 0x7fffffff);
        return Float.intBitsToFloat(bits);
    }

    private static float findBoundary(
            List<WordRow> rows, float leftStart, float leftEnd,
            float rightStart, float rightEnd) {
        float leftExtent = leftEnd;
        float rightExtent = rightStart;
        for (WordRow row : rows) {
            for (TextWord word : row.words) {
                float x = word.x();
                float end = x + word.width();
                boolean overlapsLeft = x < leftEnd && end > leftStart;
                boolean overlapsRight = x < rightEnd && end > rightStart;
                if (overlapsLeft && !overlapsRight) {
                    leftExtent = Math.max(leftExtent, end);
                } else if (overlapsRight && !overlapsLeft) {
                    rightExtent = Math.min(rightExtent, x);
                }
            }
        }
        if (leftExtent <= rightExtent) {
            return (leftExtent + rightExtent) / 2f;
        }
        return (leftEnd + rightStart) / 2f;
    }

    /**
     * Build tables from rows and column boundaries.
     */
    private static List<Table> buildTables(List<WordRow> wordRows, float[] boundaries) {
        int numCols = boundaries.length + 1;
        List<List<String>> tableRows = new ArrayList<>();

        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        boolean hasAcceptedRows = false;

        for (WordRow row : wordRows) {
            String[] cells = new String[numCols];
            Arrays.fill(cells, "");
            StringBuilder[] builders = null;

            // row.words are already ordered left-to-right by X position.
            for (TextWord word : row.words) {
                float centerX = word.x() + word.width() / 2f;
                int col = findColumn(boundaries, centerX);
                String text = word.text();
                if (text.isEmpty()) {
                    continue;
                }
                if (builders != null && builders[col] != null) {
                    builders[col].append(' ').append(text);
                } else if (cells[col].isEmpty()) {
                    cells[col] = text;
                } else {
                    if (builders == null) {
                        builders = new StringBuilder[numCols];
                    }
                    builders[col] = new StringBuilder(cells[col]).append(' ').append(text);
                }
            }
            if (builders != null) {
                for (int c = 0; c < numCols; c++) {
                    if (builders[c] != null) {
                        cells[c] = builders[c].toString();
                    }
                }
            }

            int filledCols = 0;
            for (String cell : cells) {
                if (!cell.isEmpty()) {
                    filledCols++;
                }
            }
            if (filledCols < MIN_COLUMNS) {
                continue;
            }

            tableRows.add(List.of(cells));
            hasAcceptedRows = true;
            for (TextWord word : row.words) {
                minX = Math.min(minX, word.x());
                minY = Math.min(minY, word.y());
                maxX = Math.max(maxX, word.x() + word.width());
                maxY = Math.max(maxY, word.y() + word.height());
            }
        }

        if (tableRows.size() < MIN_ROWS) {
            return List.of();
        }
        if (!hasAcceptedRows) {
            return List.of();
        }
        float width = maxX - minX;
        float height = maxY - minY;
        if (!Float.isFinite(width) || !Float.isFinite(height)) {
            return List.of();
        }
        return List.of(new Table(tableRows, minX, minY, width, height));
    }

    private static int findColumn(float[] boundaries, float x) {
        int position = Arrays.binarySearch(boundaries, x);
        return position >= 0 ? position + 1 : -position - 1;
    }

    private record WordRow(List<TextWord> words, float y) {}

    private record CoreSegments(float[] starts, float[] ends, int count) {}
}
