Vertical TJ kerning / CID vertical metrics synth (FD566, follow-up to FD518)
===========================================================================

input.pdf is a hand-written two-page PDF. Page 0 uses rotated text matrices
(Tm [0 -1 1 0 e f], Helvetica) so the writing direction runs down the page;
page 1 uses CID vertical writing (Type0, /Encoding /Identity-V, /WMode 1 in
both the Type0 and CIDFont dictionaries, upright glyphs, no embedded font
program). Page 1 fonts differ only in vertical metrics:

  FV     /DW2 [880 -1000 0]   (1.0em vertical steps)
  FV600  /DW2 [880 -600 0]    (0.6em vertical steps)
  FSPEC  /DW2 [880 -200 0]    (spec-default form, 0.2em steps, ink overlaps)

DW2 probe findings (both MuPDF 1.28.6 and PDFium agree): with /DW2 [a b c]
and no /W2, the vertical step between glyph origins follows |b| (the second
element) when c == 0; [880 -200 0] therefore steps only 0.2em in both
engines, while [880 -1000 0] steps a full em. /WMode alone under
/Identity-H leaves both engines horizontal; the vertical /Identity-V
encoding (or a named *-V CMap) selects vertical writing. TJ adjustments
add to the vertical step in both engines (MuPDF origins at 12pt:
plain 12.0, TJ -50 -> 12.6, TJ -120 -> 13.44, TJ -200 -> 14.4,
TJ -450 -> 17.4), and PDFium inserts the same synthetic spaces
(unicode 32, width == height == 0) along the column, placed at the next
glyph's bottom edge.

Page 0 columns, left to right (12pt): the FD518 horizontal cases rotated:
  V1 [(A)200(V)100(a)100(n)100(c)100(e)] TJ        tight kerning -> "AVance"
  V2 [(H)-50(e)-50(l)-50(l)-50(o)] TJ              small intra-word -> "Hello"
  V3 [(H)-200(e)-200(l)-200(l)-200(o)] TJ          tracked (synthetic between
                                                   every letter) -> "Hello"
  V4 [(Hello)-300(world)] TJ                       word gap -> "Hello world"
  V5 [(Hello)-80( )-80(world)] TJ                  literal space -> "Hello world"
  V6 (Hello) Tj with 4 Tc                         Tc tracking -> "Hello"
  V7 [(S)-400(P)-400(A)-400(C)-400(E)-400(D)-300(o)-50(u)-50(t)] TJ
                                                  tracked + word -> "SPACED out"
  V8 [(one)-450(two)-450(three)] TJ                word gaps -> "one two three"

Page 1 columns, left to right (12pt, CID codes = ASCII):
  C1 FV plain "Hello"                             -> "Hello"
  C2 FV TJ -200 between every letter              tracked -> "Hello"
  C3 FV TJ -300 word gap                          -> "Hello world"
  C4 FV TJ -120 intra-word                        -> "Hello"
  C5 FV600 TJ -300 word gap (0.6em steps)         -> "Hello world"
  C6 FSPEC plain "Hello" (0.2em steps)            -> "Hello"
  C7 FV literal space CID, TJ -80                 -> "Hello world"

Before the FD566 fix, page 0 extracted one glyph per line (the horizontal
y-proximity line rule) and page 1 merged or split by horizontal x gaps.

MuPDF (1.28.6) on the same file, for reference: page 0 lines match the
columns but MuPDF over-splits the tracked/C4-style cases into single
letters ("H e l l o", "S P A C E D o u t"); page 1 MuPDF puts almost every
glyph on its own line/word (its substitute-font boxes touch exactly at
1em steps) and dedupes a glyph in the overlapping FSPEC column under TJ.
Origins/steps agree with PDFium; word/line grouping differs as documented
in subagents/fd566-jptjv/REPORT.md. Expected outputs here follow the
FD518 model (uniform tracking is one word), not MuPDF's grouping.

Vertical word-boundary details (PdfTextExtractor): gaps are measured along
y between ink boxes. Rotated ink gaps behave like horizontal ones (uniform
TJ -200 gaps ~0.30em, word gaps ~0.45em+). CID upright ink gaps from
non-embedded substitute glyphs vary per glyph pair (plain gaps 0.26-0.45em
at 12pt, TJ -200 tracked gaps 0.06-0.25em), so vertical tracking also
accepts uniform bottom-to-bottom steps, gated to boundaries whose ink
gap is not word-sized (< 0.30em). Known residual ambiguity mirrors FD518:
small TJ word gaps (<= ~0.10em of advance) remain indistinguishable from
bearings/tracking in either direction.

Regeneration: subagents/fd566-jptjv/gen_vertical_synth.py (imports the
probe generator in the same directory). output-p0.txt / output-p1.txt are
PageText.plainText() for pages 0 and 1, asserted by
TjKerningVerticalSynthTest.
