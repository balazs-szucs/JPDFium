FreeText AP kerning synth (FD583)
=================================

input.pdf is a hand-written one-page PDF (612x792) with a single AP-less
FreeText annotation (no /AP key at all):

  /Rect     [50 500 312 560]        (262pt wide, 60pt high)
  /Contents (AVAVAVAVAV AVAVAVAVAV AVAVAVAVAV)
  /DA       (0 0 0 rg /Helv 12 Tf 0 Tf)
  /Q 0,  /BS << /W 1 /S /S >>,  /Border [0 0 1]

The test (stirling.software.jpdfium.doc.FreeTextKernSynthTest) opens the
file, registers the bundled DejaVu Serif (jpdfium/src/test/resources/
fonts/DejaVuSerif.ttf, upem 2048) as the FreeText font at 12pt, optionally
toggles the document-level typographic-features switch, generates the
appearance with EPDFAnnot_GenerateAppearance, saves, and inspects the
generated /AP /N content stream (via PDFBox): the word pieces per line
(one piece per word, starting with a Td) and the sum of the TJ
adjustments in thousandths of an em.

Measured DejaVu Serif widths (HarfBuzz, kern pair adjustments):

  A V : kern -102/2048 em (-49.805 thousandths)   V A : kern -139/2048 em
  word "AVAVAVAVAV"  kerned 80.41pt @12pt, unkerned 86.66pt @12pt
  full line (3 words + 2 spaces, space = 3.81pt @12pt):
      kerned   248.87pt
      unkerned 267.61pt

The plate is the Rect deflated by twice the 1pt border on every side
(2pt/side), i.e. 258pt wide: the kerned line fits with ~9pt slack, the
unkerned line overflows by ~10pt and the third word wraps. The ~18.7pt
kern gap is far above the layout snap tolerance (0.75 thousandths), so
the wrap decision is a clean kerned-vs-unkerned discriminator.

Expected generated appearances (output.txt):

  typographic features OFF (the default, Acrobat parity):
      line 1: words 1-2, line 2: word 3. No positive TJ adjustments at
      all; the only TJ numbers are -0.871 space-advance rounding
      residuals (HarfBuzz fractional advance vs integer /W width).
      => off,1,2,0 / off,2,1,0

  typographic features ON (EPDFDoc_SetTypographicFeatures):
      one line; each word is a TJ array carrying its kern adjustments
      (5x +49.637 for AV pairs, 4x +67.703 for VA pairs per word, plus
      the -0.871 space residual where a word carries its trailing
      space; 1555.2 thousandths in total). The emitted values differ
      from the raw kern pairs (49.805 / 67.871) by the fractional-vs-
      integer /W width rounding of the glyph advances.
      => on,1,3,1555.2

So yes: when typographic features are enabled, the word-wrap widths in
the generated FreeText AP use kerned advances, exactly as the TJ
adjustments in the stream do. With the switch off (default) wrap widths
are the plain /W advances and no kern adjustments are emitted. The gap
FD583 fixes is Java-side: EPDFDoc_SetTypographicFeatures /
EPDFDoc_GetTypographicFeatures existed natively but had no Java binding,
so the kerned layout was unreachable from Java.

output.txt rows are "mode,line,word_pieces,tj_adjustment_sum" and are
asserted against the generated AP stream by FreeTextKernSynthTest
(adjustment sum tolerance +/-6 thousandths for rounding).

Regeneration: input.pdf was produced by a small Python script writing
the objects above into a minimal xref-table PDF. Widths were measured
with HarfBuzz (uharfbuzz) over the bundled DejaVu Serif.
