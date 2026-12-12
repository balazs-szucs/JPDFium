# synth/mathtext — TeX-math script grouping fixture

Branch: `fix/tx06-mathtext-scripts` (TX06), stacked on
`fix/ghfeat-txt-readingorder` (geometric reading order).

## Input (hand-generated content streams, 10pt base / 7pt scripts)
- `m01-sup.pdf` — `x` + raised `2`, then `+ y`.
- `m03-both-supfirst.pdf` — `x` + sup `2` + sub `i` stacked in one column.
- `m12-subsup-long.pdf` — `a` + sub `max` + sup `2` stacked in one column.

## Expected (`expected.txt`)
`PdfTextExtractor.extractPage(doc, 0).plainText()` keeps each script on
its host line, in x order with content-order tiebreaks inside a script
column: `x 2 + y`, `x 2i + y`, `amax 2 + b`. (Spaces are the zero-height
space chars PDFium inserts between separately positioned runs.)

## Baseline defects
- On `ecc36904e` (content-order grouping): every script splits onto its
  own line (`x\n2\n+ y`, `a\nmax\n2\n\n+ b`).
- On `134834c4b` (ghfeat geometric sort): superscripts sort above the
  host and split (`2\nx + y`), subscripts below (`a+ b\ni`).

## Verify
Unit-level: `PdfTextExtractorTest` — `buildLinesKeepsSuperscriptOnHostLine`,
`buildLinesKeepsSubscriptOnHostLine`, `buildLinesKeepsStackedSubAndSupOnHostLine`,
`buildLinesKeepsNestedScriptOnHostLine`, `buildLinesKeepsPrimeOnHostLine`
(fail on both bases, pass patched); `buildLinesKeepsFractionRowsSeparate`
guards fraction rows. End-to-end: `plainText()` on each input vs `expected.txt`.
