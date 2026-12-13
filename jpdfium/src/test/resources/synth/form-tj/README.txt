TJ kerning inside repeated Form XObjects synth (FD582)
=========================================================

input.pdf is a hand-written one-page PDF (base-14 Helvetica, no embedding).
Two Form XObjects carry TJ/Tc text in their own streams (own /Resources);
the same form is invoked (Do) repeatedly at different translations and
scales. Direct (non-form) text lines are the controls. The question,
from the FD107 replay path: is TJ spacing preserved per placement when a
Form is replayed, or corrupted by replay caching (first-parse state,
mutated text matrices, baked synthetic spaces)?

Form Fm1 (form space):
  line A (y=20): [(Hello)-200(e)-200(l)-200(l)-200(o)] TJ   tracked word
  line B (y=0):  [(Hello)-300(world)] TJ                    TJ word gap
Form Fm2 (form space):
  line A (y=20): (Tracked) Tj with 6 Tc                     Tc tracking
  line B (y=0):  [(Loose)-400(words)-400(here)] TJ          TJ word gaps
Form Fm3 (form space):
  BT ... 14 0 Td [(Form)-200(Word)] TJ ET                   Td-relative, no Tm
Form Fm4 (form space):
  (Placed) Tj / (Second) Tj, no Tc set inside the form at all

Page placements, in content order:
  direct controls (y=720 tracked TJ, y=700 TJ word gap)
  Fm1 at translate(72,660), translate(72,620), cm 2x at (72,540),
      translate(300,660)  (same baseline as placement 1, later in stream)
  Fm2 at translate(72,480), translate(72,440), cm 0.5x at (72,400)
  Fm3 at translate(72,360) TWICE (identical cm), then translate(300,360)
  Fm4 with page Tc=6 before Do #1 (y=300ish) and page Tc=0 before Do #2
  direct cm-2x control at the end: [(Hello)-300(world)] TJ, no form

Probe findings (origin/main e5b07775a, chars from PdfTextExtractor):

1. SPACING IS PRESERVED PER PLACEMENT. Every Fm1/Fm2 invocation is an
   exact translated copy of the first: same codepoints, same relative
   dx/dy/widths/heights, same PDFium synthetic spaces (unicode 32, zero
   box) at the same relative positions (4 per tracked word, 1 per TJ
   word gap). At cm 2x / 0.5x all boxes scale by exactly the cm factor.
   No first-parse caching, no baked-in absolute positions.

2. NO TEXT-MATRIX ACCUMULATION. Fm3 (Td-relative) invoked twice at the
   identical cm origin yields byte-identical char boxes both times
   (first glyph x=87.03 twice); the third invocation at x+228 shifts
   by exactly 228. Replaying a cached parsed form does not mutate it.

3. EXTERNAL TEXT STATE IS RE-EVALUATED PER Do. Fm4 sets no Tc: with
   page Tc=6 before Do #1, "Placed" is tracked (P->l ink gap ~7.3pt);
   with page Tc=0 before Do #2 it is normal (~1.3pt). PDFium inherits
   the graphics/text state at each invocation instead of freezing the
   state from the first replay.

4. TJ WORD GAPS AND Tc TRACKING EXTRACT CORRECTLY AT EVERY PLACEMENT
   on origin/main: "Hello world" x6 (direct, 4x Fm1, direct cm-2x),
   "Loose words here" x3, "Tracked" x3, "Placed"/"Second" x2 each.

5. KNOWN NON-FORM ISSUE A (FD518 domain, not replay): the TJ-tracked
   word [(Hello)-200(e)...] TJ extracts as "Hello e l l o" - in the
   form AND in the direct control, at every placement and scale.
   PDFium inserts a synthetic space per -200 gap and origin/main's
   buildWords splits on every whitespace glyph. FD518
   (fix/fd518-tj-kerning, not yet in main) fixes exactly this model;
   output.txt captures the pre-FD518 plainText for that reason and the
   FD582 test deliberately does not pin the tracked lines' word split.

6. KNOWN NON-FORM ISSUE B (general PDFium semantics): FPDFText_GetFontSize
   reports the Tf size (12) even when cm scales the placement 2x or
   0.5x, while char boxes scale fully (2x 'H': w=13.656 h=17.232,
   size still 12.00). The direct cm-2x control is identical to the
   Fm1 cm-2x placement, so this is not form replay either. Consequence
   worth FD518's attention: an em model dividing ink gaps by reported
   fontSize will double-count gaps at 2x placements and halve them at
   0.5x placements (form or direct), which can flip its tracking
   thresholds. Consumers of TextChar.fontSize (heading heuristics in
   structure/bookmark/TOC code) likewise see unscaled sizes.

7. READING ORDER: Fm1 placement 4 (translate(300,660), same baseline
   as placement 1 but later in the stream, after the 2x placement)
   extracts as its own lines after the 2x lines - content order, not
   visual order. Same behaviour as direct out-of-order text on
   origin/main (buildLines is sequential); not TJ- or form-specific
   and left alone here.

Regeneration: subagents/fd582-formtj/gen.py writes input.pdf above.
output.txt is PageText.plainText() for page 0 on origin/main and is
documentation of the probe capture; FormTjSynthTest asserts the
char-level per-placement properties (findings 1-4, B) rather than a
plainText equality, so the test stays valid when FD518 lands.
