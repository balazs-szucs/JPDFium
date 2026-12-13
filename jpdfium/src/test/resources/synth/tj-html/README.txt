TJ adjustment -> letter-spacing / word-spacing CSS synth (FD555)
=================================================================

input.pdf is a hand-written one-page PDF (base-14 Helvetica, no embedding)
whose content stream is a sequence of single-line text-showing operations.
Every line starts with "0 Tc 0 Tw" unless the line itself sets Tc/Tw,
because Tc/Tw persist across BT blocks in PDF text state. expected.html
is PdfHtmlConverter.toHtml() for page 0 and is asserted by
stirling.software.jpdfium.text.TjHtmlSynthTest, which also checks the
emitted CSS values against the TJ-derived expectations below.

PDF semantics: a TJ number is an adjustment in thousandths of an em,
subtracted from the following glyph's advance. At 12pt, adjustment N
changes the advance by -N/1000 * 12 pt: negative TJ loosens (tracking /
word gaps), positive TJ tightens (kerning). Tc adds a constant after
every glyph; Tw adds a constant after every space glyph (code 32).

Lines, top to bottom (12pt unless noted), expected CSS and emitted value:

  1  (Hello world) Tj                       none; plain spans
  2  [(H)-200(e)-200(l)-200(l)-200(o)] TJ   letter-spacing 2.40pt
                                             (emitted 2.51pt)
  3  [(S)-400(P)-400(A)-400(C)-400(E)-400(D)] TJ
                                             letter-spacing 4.80pt (emitted 5.10pt)
  4  [(A)150(V)150(a)150(n)150(c)150(e)] TJ letter-spacing -1.80pt (emitted -2.35pt)
  5  [(Hello)-450(world)] TJ                word-spacing 5.40pt - 3.336pt
                                             (one Helvetica space) = 2.06pt (emitted 2.23pt)
  6  [(Hello)-250(world)] TJ                word gap 3.00pt < one space -> no word-spacing
  7  6 Tw (Hello world again) Tj            word-spacing 6.00pt (emitted 6.43pt)
  8  2 Tc (Tracked) Tj                      letter-spacing 2.00pt (emitted 1.62pt)
  9  [(H)-120(e)-120(l)-120(l)-120(o)] TJ   letter-spacing 1.44pt (emitted 1.55pt)

Probe findings behind the writer model (chars dumped via
PdfTextExtractor on this PDF; char boxes are ink boxes, not advances):

* Normal intra-word ink gaps are 0.048-0.134em (side bearings); the
  normal word ink gap (real space, advance 3.336pt) is 3.924pt = 0.327em.
* TJ -200 gaps are 0.302-0.334em: each pair's gap grows by exactly the
  2.40pt TJ looseness over its normal bearing gap. TJ -400 reaches
  0.457-0.565em. TJ +150 gaps go negative (-0.117..-0.045em).
* PDFium inserts synthetic space glyphs (unicode 32, width 0, height 0)
  between every letter of a tracked run, so extraction yields
  single-letter words ("H e l l o", "S P A C E D"). The writer merges a
  uniform run back into one letter-spaced span; a width-bearing (real)
  space always breaks the run and the word.
* Recovery is therefore baseline-relative, not absolute: the writer
  takes the page median intra-word gap (<= 0.20em) as the bearing
  baseline and the page median word gap (<= 0.40em) as the word
  baseline, then emits median excess over baseline for runs whose
  excess is uniform (spread <= max(0.10em, 0.6 * median)) and at least
  0.09em. Emitted values track the TJ expectations above within 0.55pt;
  the residual is glyph-pair bearing variance (pair bearings are not
  stored in TextChar), so the test tolerance is 0.75pt at 12pt.

Known limits (documented, not fixed here):

* A page with no normal-bearing text falls back to 0.11em bearings and
  a 0.278em + bearing word baseline; estimates degrade accordingly.
* TJ word gaps <= ~0.10em merge in extraction (FD518 residual
  ambiguity) and stay merged in HTML.
* Non-uniform spacing inside one word (mixed kerning/tracking) emits
  the run median; per-pair TJ values are not reconstructed.

Scope note: this is writer-side only. TextChar and PdfTextExtractor
(the storage model) are unchanged; PdfHtmlConverter derives spacing
from extracted geometry. toXhtml()/toEpubXhtml() emit the same spans
as well-formed XHTML for EPUB 3 content documents.

Regeneration: input.pdf was produced by a small Python script writing
the content stream above into a minimal xref-table PDF (objects:
catalog, pages, page with Helvetica Type1 font, one content stream).
Every line is "BT /F1 12 Tf 0 Tc 0 Tw 72 <y> Td <op> ET" with y
descending 720, 690, ..., 480 (Tw/Tc lines append "0 Tw"/"0 Tc" reset
inside the same BT block).
