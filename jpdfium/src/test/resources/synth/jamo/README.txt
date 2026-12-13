Hangul Jamo shaping clusters synth (FD674)
============================================

input.pdf is a hand-written one-page PDF with an Identity-H CID font whose
ToUnicode CMap maps sequential CIDs to exact codepoints (no embedded font
program; the probe is about the Unicode values PDFium reports, not glyph
outlines). Regenerate with gen_synth.py (Python 3, stdlib only); output.txt
is the expected NFC-composed extraction.

Lines, top to bottom, and the behaviour they pin (20pt):

  1  U+1112 U+1161 U+11AB        decomposed L+V+T          -> 한
  2  U+1100 U+1161               decomposed L+V            -> 가
  3  U+AC00 U+D55C               composed syllables        -> 가한
  4  U+1161 U+11AB U+1112        orphan V,T,L jamo         -> unchanged
  5  U+1112 U+1161 U+11AB U+1100 U+1173 U+11AF
                                  decomposed word 한글      -> 한글
  6  U+1100 U+1161 U+11A8 U+11A8 L+V+T+T (2nd T orphan)    -> 각 + U+11A8
  7  U+1100 U+1100 U+1161        L+L+V (1st L orphan)      -> U+1100 + 가
  8  U+1112 U+1161 U+11AB U+0020 U+1100 U+1161 U+11A8
                                  decomposed, space, decomp -> 한 각
  9  U+AC00 U+11A8               LV syllable + trailing    -> 각
 10  U+0041 U+1112 U+1161 U+11AB U+0042
                                  ASCII around decomposed  -> A한B
 11  U+A960 U+D7B0               extended jamo (no canonical
                                  composition)              -> unchanged
 12  U+1100 U+1161 U+11A8 U+11AF shown as TJ fragments,
                                  L+V+T+T2                  -> 각 + U+11AF

Probe findings (before the fix):

* PDFium returns the jamo codepoints as-is: PageText.plainText(),
  word/line text and PdfPage.extractText() all yielded the decomposed
  sequence, so copy/search for the composed syllable failed.
* PdfTextSearcher with a composed query found nothing in decomposed text
  (and vice versa); only exact-form matches were reported.
* Writing decomposed jamo via PdfPageEditor.setText passed the jamo
  codepoints to the native text object unchanged. Korean fonts commonly
  provide syllable glyphs without conjoining-jamo glyphs (verified for the
  bundled DroidSansFallbackFull: covers U+D55C, not U+1112), so decomposed
  input renders as missing glyphs there.
* Synth artifact: in this no-embedded-font CID synth, PDFium drops
  single-syllable Tj lines entirely (a lone U+D55C or U+AC00 line extracted
  as nothing, while the same syllables in multi-char lines extract
  normally). Every trio line therefore uses at least two characters.

Fixes:

* text.HangulComposer.composeHangul implements the Unicode composition
  algorithm for Hangul only (L+V, then LV+T); orphans and extended jamo
  pass through; no general NFC is applied. TextWord.text() (hence line and
  page plain text), PdfPage.extractText() and PdfBoundedText compose with
  it. TextChar lists keep the raw codepoints/positions.
* PdfPageEditor.setText and PdfTocGenerator's text objects compose before
  handing text to PDFium; PdfPageEditor also gains createTextObject with a
  loaded font (FPDFPageObj_CreateTextObj) for non-standard-font scripts.
* PdfTextSearcher tries the query as-is, Hangul-composed and NFD, merging
  matches (page char indexes preserved).

output.txt is asserted by
stirling.software.jpdfium.text.HangulJamoSynthTest, which also covers the
write direction with the bundled DroidSansFallbackFull font.
