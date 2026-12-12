# Font fallback chain (JPDFium)

Human fixture for `FontFallbackChain` / `FontNormalizer.subset(..., policy)`.

## Scenario

A document needs Latin + Arabic + emoji. No single bundled font covers all
three: Liberation Sans has no Arabic, Noto Sans Arabic has no Latin, and
neither has U+1F600. Classic pipelines fail silently here: pdf.js
`disableFontFace` forces an all-or-nothing embedded-vs-system choice, and
fontkit/pyftsubset-style subsetting maps uncovered codepoints onto `.notdef`
with no signal.

## Files

- `input.pdf`: one line mixing a Latin run (Liberation Sans) and an Arabic
  run (Noto Sans Arabic), both embedded Type0 fonts.
- `output/resolution.txt`: `FontFallbackChain.resolve([Liberation, NotoArabic],
  [U+0041, U+0627, U+0628, U+0042, U+1F600], ...)`:
  owners `[0, 1, 1, 0, -1]`, segments following ownership runs, and the
  `MissingGlyphException` message produced under `UncoveredPolicy.FAIL`.

## Try it

Open `input.pdf`: Latin and Arabic both render. Then subset with
`FontNormalizer.subset(latin, codepoints, false, FAIL)`: it refuses and names
U+1F600, instead of emitting a subset where the emoji is a silent `.notdef`.
The legacy 3-arg `subset` keeps the old silent behaviour.

Regression coverage: `FontFallbackChainTest` (5 tests, bundled fonts only).
