# synth/readingorder — geometric reading order fixture

Branch: `fix/ghfeat-txt-readingorder` (GH-FEATURE 3/10, text extraction).

## Input (`input.pdf`, 1 page, hand-generated content stream)
Content order deliberately disagrees with geometry:
1. `FooterFirst` at y=40 drawn FIRST (content order would lead the page).
2. `HeadingLine` at y=700, `SecondLine` at y=660 drawn after it.
3. `NUM70` glyphs placed right-to-left (descending x) at y=620, one Tj per glyph.

## Expected (`expected.txt`)
Geometric reading order: lines top-to-bottom, glyphs left-to-right.
PDFium inserts space chars between separately positioned Tj runs, hence
`0 7 MUN` (words split at inserted spaces) rather than `07MUN`.

## Output (`output.txt`)
`PdfTextExtractor.extractPage(doc, 0).plainText()` from the patched jar.
Baseline (pre-fix) output leads with `FooterFirst` (content order).

## Verify
Unit-level: `PdfTextExtractorTest.buildLinesOrdersLinesTopToBottomRegardlessOfContentOrder`,
`buildLinesSortsDescendingXGlyphsLeftToRight` (fail on base, pass patched).
End-to-end: run any harness calling `plainText()` on `input.pdf` and diff
against `expected.txt`.
