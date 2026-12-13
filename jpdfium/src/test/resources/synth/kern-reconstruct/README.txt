Kern reconstruction from pooled subset copies (FD565)
======================================================

Problem
-------
Subset fonts in produced PDFs commonly have their kern and GPOS tables stripped
(by the subsetter, not by glyph removal). Anything that shapes text with such a
program then uses unkerned advance widths. Probe with HarfBuzz (uharfbuzz,
font scale = units per em), full font vs kern+GPOS deleted:

  Arial           "AVAToTy"    7967 kerned vs 8763 stripped  (+10.0%)
                  "WaY To AVA" 11270 kerned vs 12064 stripped (+7.0%)
  Times New Roman "AVAToTy"    7946 kerned vs 8987 stripped  (+13.1%)
  DejaVu Serif    "AVAToTy"    9047 kerned vs 9559 stripped  (+5.7%)
                  "WaY To AVA" 12438 kerned vs 13016 stripped (+4.6%)
                  "Hello 123" 10101 both (no kern pairs: control string)

Deleting only the kern table changes nothing when GPOS keeps its kern feature;
deleting only GPOS also changes no tested total, because the kern table mirrors
the same values (per-glyph advance distribution differs, totals match). A
producer-style fontTools subset that drops both tables shapes exactly like the
hand-stripped font, with fresh subset glyph ids. Impact on DOCX->PDF style
layout: measured line widths grow 5-13% on kern-heavy headings, so paragraphs
break earlier, justified lines spread wider, and table cells overflow or wrap
where the source document did not. Viewer-side PDF rendering is unaffected
either way (Tj/TJ operators carry their own adjustments); kerning matters at
authoring/layout time, which is exactly the FontLib.shapeText path.

Fix
---
stirling.software.jpdfium.fonts.KernReconstructor (pure Java, no native call):

* hasKerning(font): a kern table with pairs, or a GPOS kern feature. Wider than
  FontNormalizer.classify().hasKerning(), which is FreeType FT_HAS_KERNING and
  counts only the kern table (GPOS-only fonts report false there).
* reconstruct(font, donors...): rebuilds a kern format 0 table in the stripped
  font from donor kern pairs, remapping glyph ids by codepoint through each
  font's Unicode cmap (format 4 or 12). Donors pool only when names match
  (PostScript name ignoring the six-letter subset prefix, or family+subfamily).
  Values rescale between differing unitsPerEm; first donor wins a conflict.
  Directory checksums and head.checkSumAdjustment are recomputed.
* reconstructAll(fonts[]): pools across every embedded copy in a document.

Residuals, deliberately out of scope: GPOS PairPos donor data is not read (a
GPOS-only donor contributes nothing, so CFF donors usually pool zero pairs);
class-based kern format 2 and GPOS class kerning are not reconstructed; a
target whose GPOS still has a kern feature is left alone even if its kern table
is empty; TTC input is returned unchanged.

Trio
----
shaping.txt holds 12pt shaped totals for the intact DejaVu Serif fixture
(already in jpdfium/src/test/resources/fonts/), a producer-style stripped
copy (kern table removed, GPOS kern feature tag renamed, GPOS
skeleton kept, checksums repaired), and the reconstructed font.
KernReconstructorTest.dejavuSerifShapingMatchesTrioTotals asserts all three
against the file within 0.05pt when the full native bridge is present, and
dejavuSerifKernTableRebuiltFromIntactCopy pins the transferred pair set
(1367 pairs) without native code. Probe numbers above were produced with a
throwaway uharfbuzz/fontTools script shaping Arial, Times New Roman and
DejaVu Serif full / no-kern / no-GPOS / stripped / producer-subset variants;
no probe script or generated font is committed.
