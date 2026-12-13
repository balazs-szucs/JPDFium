CIDFont vertical metrics synth (FD561)
=======================================

input.pdf is a hand-written one-page PDF with two Type0 fonts over
CIDFontType2 descendants (no embedded program; glyph origins come from the
PDF metrics, boxes are the substitute font's). CIDs 1..6 map via ToUnicode
to U+65E5 U+672C U+8A9E U+30C6 U+30B9 U+30C8. The vertical font (/FV,
/Identity-V) carries /DW 1000, /W [1 6 1000], /DW2 [880 -1000] and:

  /W2 [ 1 [ -800 300 880  -1200 350 880 ]   (format 1: CID1, CID2)
        5 6 -1000 320 880                   (format 2: CID5..CID6)
        4 [ -800 300 880 ] ]                (format 1: CID4)

W2 triples are (w1y, vx, vy); DW2 is [vy w1y]. CID3 has no W2 entry and
falls back to DW2 (vy=880, w1y=-1000, vx = W/2). vy is uniform at 880 =
the DW2 vy, so box-bottom steps equal the advances exactly. vx values are
varied per entry on purpose (see the PDFium note below).

Content (20pt, Tm y=700), columns right to left as written:
  x=520  <000100020003> Tj              steps -16pt (CID1 w1y=-800),
                                       -24pt (CID2 w1y=-1200)
  x=470  <000400050006> Tj              steps -16pt (CID4), -20pt (CID5,
                                       format-2 range w1y=-1000)
  x=420  [<0001><0002>250<0003>] TJ     steps -16pt, -29pt: TJ 250 loosens
                                       the vertical advance by 5pt
  x=100  /FH Identity-H <000100020003> horizontal control, +20pt steps
                                       from /W, unaffected by W2

PDFium returns the chars left-to-right by box (horizontal, x=420, x=470,
x=520), inserting box-less synthetic spaces between text objects.
output.txt is PageText.plainText() for page 0 and is asserted by
stirling.software.jpdfium.text.CidVerticalMetricsSynthTest, which also
asserts the y steps above from the extracted char boxes.

Probe findings (measured with the pinned PDFium build via FPDFText_*,
cross-checked against MuPDF on an earlier probe PDF):

* Advances are correct: W2 format 1, format 2, DW2 fallback, and TJ in
  vertical mode all move glyph origins by exactly (w1y + TJ effect) *
  fontsize/1000 down the column. Tc behaves as the mirror image (a Tc of
  5pt tightened a probe column's step by 5pt). TJ/Tc signs agree between
  PDFium and MuPDF, i.e. they follow the spec's text-space subtraction.
  There is no GPOS 'vkrn' application in the PDF text-showing path (Tj/TJ
  never shape); TJ is the PDF-level vertical kern and it works.
* PDFium quirk (non-embedded vertical fonts): if every W2 entry carries
  the same vx -- in particular the textbook default vx=500 with vy=880 --
  whole vertical text objects vanished from FPDFText_CountChars in this
  build (bisected: vx=499/501 work, vx=500 alone drops the font; uniform
  vx=480/450 drops the second column). Varied vx per entry works. This is
  an upstream substitute-font/text-page quirk, not a metric error: MuPDF
  and poppler extract the same files fully. Real producers mostly omit
  W2 entries that equal the DW2 default (relying on the computed
  vx=W/2), and predefined vertical CMaps (e.g. 90ms-RKSJ-V in
  pdfs/general/cjk-dual-writing-mode.pdf) extract fine.
* The Java extractor grouped chars into lines purely by y proximity, so
  every vertical column shredded into one line per glyph (plainText had a
  newline per glyph). PdfTextExtractor.buildLines now also continues a
  line on a vertical step (centre moves >= 0.3em vertically, more than
  horizontally, x drift <= 0.75em), and buildWords drops PDFium's
  synthetic (box-less) spaces inside vertical lines instead of splitting
  the column into words. Horizontal grouping is unchanged.

Regeneration: input.pdf was produced by a small Python script writing the
objects above into a minimal xref-table PDF (catalog, pages, page, content
stream, two Type0 fonts with CIDFontType2 descendants, two font
descriptors, one shared ToUnicode CMap). output.txt is the expected
PageText.plainText().
