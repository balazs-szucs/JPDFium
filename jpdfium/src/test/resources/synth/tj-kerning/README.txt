TJ kerning / tracking reconstruction synth (FD518)
====================================================

input.pdf is a hand-written one-page PDF (base-14 Helvetica, no embedding)
whose content stream is a sequence of single-line text-showing operations.
Every line starts with "0 Tc 0 Tw" unless the line itself sets Tc, because
Tc/Tw persist across BT blocks in PDF text state.

Lines, top to bottom, and the behaviour they pin (12pt unless noted):

  1  [(A)150(V)80(a)60(n)40(c)50(e)] TJ     positive TJ = tight kerning -> one word "AVance"
  2  [(H)-50(e)-50(l)-50(l)-50(o)] TJ       small negative TJ inside a word -> "Hello"
  3  [(H)-120(e)-120(l)-120(l)-120(o)] TJ   larger negative TJ inside a word -> "Hello"
  4  [(H)-200(e)-200(l)-200(l)-200(o)] TJ   letterspaced word: PDFium inserts a
                                            synthetic space between every letter;
                                            word reconstruction must merge them -> "Hello"
  5  [(Hello)-180(world)] TJ                TJ word gap 0.18em -> "Hello world"
  6  [(Hello)-250(world)] TJ                TJ word gap 0.25em -> "Hello world"
  7  [(Hello)-300(world)] TJ                TJ word gap 0.30em -> "Hello world"
  8  [(Hello)-80( )-80(world)] TJ           literal space glyph -> "Hello world"
  9  (Hello) Tj then Tm x=102.7 (world) Tj  separate fragments, one space-width gap -> "Hello world"
 10  (Hello) Tj then Tm x=125   (world) Tj  separate fragments, wide gap -> "Hello world"
 11  [(S)-400(P)-400(A)-400(C)-400(E)-400(D)] TJ
                                            letterspaced heading -> one word "SPACED"
 12  same as 11 but (D)-300(out)            tracked run + normal word -> "SPACED out"
 13  (Tracked) Tj with 2 Tc                 loose tracking 2pt/char -> one word "Tracked"
 14  (Spread) Tj with 4 Tc                  loose tracking 4pt/char -> one word "Spread"
 15  (Tracked) Tj with 6 Tc                 loose tracking 6pt/char (ink gaps ~0.59em)
                                            -> one word "Tracked"
 16  [(one)-450(two)-450(three)] TJ         TJ word gaps 0.45em -> "one two three"
 17  [(Big)-300(gaps)] TJ at 20pt           TJ word gap scales with font size -> "Big gaps"
 18  [(Small)-300(gaps)] TJ at 8pt          TJ word gap scales with font size -> "Small gaps"

Probe findings behind the word-boundary model in PdfTextExtractor.buildWords:

* PDFium inserts synthetic space glyphs (unicode 32, width 0, height 0;
  size = current font size inside TJ, size 1 / no font between text
  operations). Real space glyphs report their advance width (> 0). The
  synthetic-space decision is advance-based: a TJ word gap of -100
  thousandths of an em merges ("Helloworld", ink gap ~0.15em, indistinguishable
  from side bearings) while -150 already splits.
* PDFium's synthetic spaces over-split uniformly letterspaced text
  (lines 4 and 11 above extracted as "H e l l o" / "S P A C E D" before the
  fix) and never split Tc tracking (lines 13-15 extracted correctly).
* Char boxes are ink boxes, not advances: a normal intra-word ink gap is
  ~0.10-0.19em (side bearings), TJ -120 inside a word reaches ~0.24em, and
  Tc 6pt tracking reaches ~0.59em. Absolute point thresholds therefore
  cannot separate kerning/tracking from word gaps; the model uses em
  ratios plus the neighbouring-gap context (see buildWords constants):
  a synthetic gap flanked by similar word-sized gaps is tracking, and a
  separator-less gap breaks only above 0.5em and above twice the line's
  median plain gap.

Known residual ambiguity (not in this synth): a TJ word gap of -100 or
smaller (0.10em) is geometrically indistinguishable from intra-word
bearings/kerning and still merges. Real space glyphs always break, even
between single letters.

Regeneration: input.pdf was produced by a small Python script writing the
content stream above into a minimal xref-table PDF (objects: catalog,
pages, page with Helvetica Type1 font, one content stream). output.txt is
PageText.plainText() for page 0 and is asserted by
stirling.software.jpdfium.text.TjKerningSynthTest.
