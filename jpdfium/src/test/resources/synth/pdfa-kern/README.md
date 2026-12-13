# pdfa-kern synth trio resources

`DejaVuSerif-kernonly.ttf` is `../fonts/DejaVuSerif.ttf` with the `GPOS`
table and the non-Unicode `(1,0)` cmap removed (fontTools), leaving the
legacy format-0 `kern` table (1367 pairs) as the font's only kerning data.
The cmap strip matters for the PDF arm: with `(1,0)` present the embedder's
`reachesSameGlyphs` guard rejects hb-subset output and falls back to
embedding the whole font, hiding the kern loss. The DejaVu OFL licence in
`../fonts/DejaVu-LICENSE.txt` applies.

Trio arms exercised by `PdfaKernSubsetTest`:

1. Control: the unmodified `../fonts/DejaVuSerif.ttf` (GPOS kern + legacy
   kern) subsets without changing shaped advances.
2. Damaged source: `DejaVuSerif-kernonly.ttf` shaped directly kerns
   `AVAVA ToYo` through the legacy table (non-zero x offsets).
3. Repaired: a subset of the kern-only font (directly, or embedded into a
   PDF by `PdfFontEmbedder.embedMissing`) must retain a pruned `kern`
   table for the retained glyphs and shape identically to the source.
