Type3 glyph spacing synth (FD577)
==================================

Three hand-written one-page PDFs (minimal xref tables, no compression),
each with a Type3 font whose CharProcs are filled rectangles. All text is
20pt unless noted. Glyph codes: space=32, A=65, B=66, C=67, D=68, G=71,
Q=81, T=84, mapped by /Differences and a /ToUnicode CMap.
FontMatrix is [0.001 0 0 0.001 0 0] (1000 units per em) except where noted.

kern.pdf — spacing operators against mismatched widths
--------------------------------------------------------
/Widths is uniformly 1000 for codes 32..68. CharProc wx disagrees on
purpose: A=600, B=400 (d1, sets `1 0 0 rg`), C=800, D=500, space=250.
Neither MuPDF nor PDFium uses wx when /Widths covers the code: every
glyph advances 20pt. Lines (top to bottom), each resetting Tc/Tw/Tz:

  1  (ABAB) Tj                    origins 100/120/140/160 -> "ABAB"
  2  [(A)-200(B)-200(A)-200(B)] TJ  +4pt per pair (0.2em loosen);
                                  PDFium inserts a synthetic space per gap
                                  -> origins 100/124/148/172, "A B A B"
  3  [(A)300(B)300(A)300(B)] TJ    -6pt per pair (tight kern)
                                  -> origins 100/114/128/142, "ABAB"
  4  (CAB) Tj                      -> "CAB"
  5  10 Tw (A B) Tj                real space glyph (advance 20) + Tw 10
                                  -> B at 150, "A B"
  6  5 Tc (ABAB) Tj                +5pt after every glyph:
                                  origins 100/125/150/175.
                                  MuPDF plain text inserts spaces between
                                  every glyph ("A B A B"); PDFium inserts
                                  none and the extractor keeps "ABAB".
                                  Tracking is not a word break (FD518).
  7  50 Tz (ABAB) Tj               advances and ink halve: 100/110/120/130
  8  200 Tz (ABAB) Tj              double: 100/140/180/220
  9  [(AB)-250(C)] TJ              0.25em TJ word gap -> "AB C"
 10  [(AB)-450(C)] TJ              0.45em TJ word gap -> "AB C"

PDFium char boxes are tight ink boxes (A: w=10 of 500 units, B: w=6 of
300, C: w=14 of 700 at 20pt); MuPDF reports advance-width boxes (w=20).
Origins agree exactly on every line; rendered ink runs at 72dpi also
agree exactly (asserted in Type3SpacingSynthTest.kernRenderInkRunsMatchMuPdf).

The d1 glyph B sets red inside its CharProc. PDFium, MuPDF and
Ghostscript all render it in the inherited black (probed centre pixel
(0,0,0) in all three). Spacing is unaffected; pinned as engine behaviour.

bbox-lines.pdf — tight boxes must not shred lines (the FD577 fix)
------------------------------------------------------------------
Consistent widths (space 250, A/G/T 600, Q 700; FontBBox [-100 -600
600 1400]) but extreme CharProc boxes:

  A  rect 0,0,500,700            (ordinary)
  G  rect 0,-600,500,700         (deep descender, d0 lly=-600)
  Q  rect -100,-200,700,1100     (overshoot both sides)
  T  rect 0,0,500,1400           (tall)

Lines: (AGQAT), (GAGA), ( A G), (TATA). MuPDF keeps each on one line.
PDFium tight boxes give G a bottom 12pt below its neighbours at 20pt,
so the old bottom-only rule in PdfTextExtractor.buildLines (> half the
line-start height = 7pt) split these into 10 lines. buildLines now also
joins when the candidate box strictly overlaps the previous glyph's box
vertically (bottom proximity retained for disjoint boxes). All four
lines now extract as written (line 3 as "A G": the leading space glyph
is a word separator for the Java word joiner, where MuPDF keeps it).
Note PDFium reports G's tight box as
h=14pt (y 688..702), not the full 1300-unit CharProc extent — Q and T
report their full extents. The fix does not depend on that quirk.

widths.pdf — missing widths, FontMatrix scaling, vertical writing
-------------------------------------------------------------------
Three Type3 fonts on one page, each line resetting Tc/Tw/Tz:

  /T3S  /Widths covers only code 65 (A=600); B/C/D codes are used with
        no Widths entry (invalid-but-common producer output).
        MuPDF: B/C/D advance 0 — all glyphs collapse onto x=112.
        PDFium: falls back to a CharProc-derived advance per glyph:
        d1 B by wx (400 -> 8pt), d0 C by bbox width (700 -> 14pt),
        d0 D by bbox width (400 -> 8pt). Lines: (ABCDABCD) Tj,
        [(A)-200(B)-200(C)] TJ (-> "A B C"),
        5 Tc (ABCD) Tj (-> "ABCD").
  /T3M  FontMatrix [0.01 0 0 0.01 0 0], CharProc coordinates and wx in
        0..100 glyph units, /Widths in em scale (600/400/800/500).
        Both engines compute advance = Widths * FontMatrix * fontsize
        (120/80/160pt here), so origins agree exactly while glyphs sit
        far inside their advances. TJ -200 still adds 4pt (thousandths
        of an em of text space, FontMatrix-independent) — but MuPDF
        inserts synthetic spaces for those gaps while PDFium does not
        (its space insertion compares the gap against the huge advance),
        giving "ABC" vs MuPDF "A B C". Tc 5 likewise: "ABCD" vs
        MuPDF "A B C D".
  /T3V  /WMode 1 in the font dict; CharProcs carry wy (A 900, B 700,
        C 1100, D 800) with /Widths uniformly 1000. Neither engine lays
        this out vertically: both advance horizontally by /Widths
        (20pt steps), TJ/Tc as in kern.pdf. wy is inert for simple
        Type3 fonts in both renderers.

Expected plain text is in kern.txt / bbox-lines.txt / widths.txt and is
asserted by Type3SpacingSynthTest (Java/PDFium values; run
`./gradlew :jpdfium:integrationTest --tests "*Type3SpacingSynthTest"`).

Regeneration: the three PDFs were produced by a small Python script
(deterministic, no timestamps/IDs) writing the objects above with a
plain xref table; re-running it reproduces the committed bytes.
