Ligature x kerning extraction synth (FD563)
============================================

input.pdf is a hand-written one-page PDF (base-14 Helvetica, no embedding)
whose content stream is a sequence of single-line text-showing operations.
Every line starts with "0 Tc 0 Tw" unless the line itself sets Tc, because
Tc/Tw persist across BT blocks in PDF text state.

The font carries ligature glyphs through an Encoding/Differences array:
codes 1..5 map to /fi /fl /ffi /ffl /ff with /Widths 500/500/1000/1000/556
(per 1000 em), and a ToUnicode CMap maps them to U+FB01..U+FB04/U+FB00.
PDFium ignores the FBxx mapping for these glyph names and instead expands
each merged ligature glyph into its component characters (f,i / f,f,i ...),
each component char carrying the ligature's full ink box: identical x,
width and height for every component. That expansion is the "ligature
merge" this synth probes: with a TJ adjustment on either side of the
ligature code, does the following/preceding glyph land at the merged
glyph's advance plus the kern, and does extraction keep the word whole?

Lines, top to bottom (12pt; TJ numbers are thousandths of an em, positive
tightens the kern):

  1  (o<ff>ice) Tj                          plain ligature word -> "office"
  2  [(o)150(<ff>)150(ice)] TJ              tight kern both sides -> "office"
  3  [(o)-80(<ff>)-80(i)-80(ce)] TJ         mild negative TJ -> "office"
  4  [(o)-120(<ff>)-120(i)-120(ce)] TJ      -120 TJ across boundaries -> "office"
  5  [(<fi>)150(le)] TJ                     tight kern after line-start ligature -> "file"
  6  [(<fi>)-120(le)] TJ                    -120 after line-start ligature -> "file"
  7  [(<ffi>)-120(ce)] TJ                   ffi at line start, -120 kern -> "ffice"
  8  [(<ffi>)150(ce)] TJ                    ffi at line start, tight kern -> "ffice"
  9  [(wa<ffl>e)-300(next)] TJ              word gap after waffle -> "waffle next"
 10  [(the)-250(<ffi>ce)] TJ                word gap before ffice -> "the ffice"
 11  [(di)200(<ff>)200(icult)] TJ           tight kern into and out of ff -> "difficult"
 12  [(o)-200(<ff>)-200(i)-200(ce)] TJ      uniformly tracked chunks -> "o ff i ce" (residual, below)
 13  (wa<ffl>e next) Tj                     real space glyph -> "waffle next"
 14  (wa<ffl>e) Tj with 6 Tc                Tc tracking -> "waffle"

Probe findings (chars dumped via PdfTextExtractor):

* Kern pairs across ligature boundaries are applied correctly by the
  renderer/extractor: line 6 places 'l' exactly 1.44pt (0.12em) past its
  line-5/line-1 position relative to the +150 case (line 5 is 1.80pt
  tighter), i.e. the following glyph advances from the merged ligature
  glyph's single advance (500/1000em for /fi), not from the sum of the
  expanded components and not from the last component's box alone.
  Lines 2-4 and 11 likewise land at the expected positions on both sides
  of the ligature. No position fix is needed in Java for the kern itself.
* The merged glyph is expanded into component chars sharing one box
  (f and i both x=78.84 w=5.04 h=8.72 at 12pt for /fi). Word text and
  word width (max-min over boxes) are unaffected on origin/main because
  buildWords splits only on whitespace; a geometric gap computed between
  the two components would be -width (a bogus -0.42em gap), so any future
  geometric word model must merge same-box components first (see FD518).
* Clear gap found and fixed: PDFium reports the base-14 /ffi and /ffl
  glyphs with a degenerate ink box (full advance width, height 0.01).
  When such a glyph starts a line (lines 7-8), PdfTextExtractor.buildLines
  derived its line-splitting threshold from that first char's height
  (0.01 * 0.5 = 0.005pt), so the following kerned glyph - whose ink bottom
  differs by ~0.17pt of overshoot - started a new line and the word split
  across lines ("ffi" / "ce"). buildLines now floors the reference height
  at half the font size (lineThresholdFor); ordinary glyphs already exceed
  that floor, so their thresholds are unchanged.

Known residuals (not fixed here):

* Line 12: uniformly tracked text (-200 TJ between every chunk) still
  splits into per-chunk words, including at ligature boundaries. A single
  -200 gap after a ligature (e.g. [(<fi>)-200(le)] TJ) is geometrically
  indistinguishable from a word gap, so this is the general TJ-tracking
  reconstruction problem addressed separately by FD518's geometric word
  model, not a ligature-specific gap.
* Lines 7-8 still report a near-zero box height for the ffi glyph itself
  (base-14 Helvetica has no ffi outline in PDFium), so TextLine/TextWord
  height for a line consisting only of ffi components is degenerate.
  Embedded fonts with a real glyph outline report a proper box. Java does
  not fabricate ink geometry.

Regeneration: input.pdf was produced by a small Python script writing the
content stream above into a minimal xref-table PDF (objects: catalog,
pages, page with Helvetica Type1 font + Differences/Widths/ToUnicode, one
content stream). output.txt is PageText.plainText() for page 0 and is
asserted by stirling.software.jpdfium.text.LigKernSynthTest.
