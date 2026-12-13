Kern/GPOS preservation through font subsetting synth (FD557)
=============================================================

Question: when a kerned font is subset (FontNormalizer.subset, and the
qpdf embedder's subsetProgram, both backed by skera/hb-subset), are the
kern pairs between retained glyphs kept, dropped, or corrupted?

Fixtures
--------
input-kern-only.pdf and input-gpos-only.pdf are hand-written one-page
PDFs, each embedding a TrueType program derived from the bundled
LiberationSerif-Regular (jpdfium-fonts, OFL/Apache licensed), subset by
fontTools to the glyphs for A L T V W Y a e f o y space . , - with glyph
names retained. The two programs carry identical kern values for every
pair below, in exactly one mechanism each:

  * kern-only: GPOS 'kern' feature emptied; pairs live in the legacy
    'kern' table (54 pairs) only. This is the Times New Roman shape:
    GPOS present, but no GPOS kerning.
  * gpos-only: legacy 'kern' table deleted; pairs live in GPOS PairPos
    under the 'kern' feature (54 pairs) only. This is the Arial shape
    after its duplicate legacy table is removed.

input PDFs show each measured pair on its own line at 24pt. Widths are
the programs' true advances scaled to 1000 upem; /ToUnicode is identity
for the retained codes.

Probe findings (pre-fix, skera 0.10 with the wrapper's Plan: DSIG dropped,
so-called DEFAULT_LAYOUT_FEATURES retained, RETAIN_GIDS on/off)
----------------------------------------------------------------
Measured with fontTools on Arial.ttf (both mechanisms), Times New Roman
.ttf (legacy kern only), STIXGeneral.otf (CFF, GPOS kern only), before
and after subsetting to a handful of letters:

  * GPOS 'kern' PairPos values: KEPT exactly, glyf and CFF, renumbered
    or retained GIDs. A-V -152/-83 etc. identical pre/post.
  * Legacy 'kern' table: DROPPED entirely in every mode (skera has no
    kern-table subsetter; hb-subset drops it by default too). Harmless
    when GPOS duplicates it (Arial), a total loss when it is the only
    kerning (Times New Roman: 867 pairs -> 0; A-V -264 -> 0).

Fix
---
One implementation in Rust (jpdfium_rust_restore_legacy_kern), called from
every subset path. When (and only when) the source font has no GPOS
'kern' PairPos feature it parses format-0 horizontal kern subtables,
remaps both glyph IDs through the subset plan's old->new mapping, drops
pairs touching unretained glyphs, rebuilds one format-0 subtable sorted
by new IDs, and injects it into the subset SFNT with recomputed
directory checksums and head.checksumAdjustment. Fonts already kerned
by GPOS are untouched, so pairs are never applied twice. Any parse
anomaly falls back to the plain subset output.

  * skera path: subset_font_bytes_inner applies it directly.
  * hb-subset paths (the default build backend): jpdfium_font_subset
    (jpdfium_advanced.cpp) and the qpdf embedder's subsetProgram
    (jpdfium_qpdf.cpp) now run through hb_subset_plan_* so the exact
    mapping is available, then call the Rust restore via
    jpdfium_kern_restore.h. Two HarfBuzz lifetime rules matter here:
    the plan must outlive the subset face's blob, and the returned
    old->new map is borrowed from the plan (destroying it corrupts the
    heap; both were verified with a standalone loop probe).

Shaping note: HarfBuzz reports GPOS kern entirely as an advance cut on
the first glyph, but splits legacy kern values between that advance and
the next glyph's x-offset, so the test measures
(first advance + second offset) - solo advance.

output.txt
----------
Expected kern advance (font units, upem 2048) per pair per variant.
KernSubsetSynthTest asserts, for every pair: the extracted program's
value, the shaped advance adjustment (first glyph advance in the pair
minus its solo advance, measured at size == unitsPerEm) pre/post
FontNormalizer.subset with retainGids=false, and the legacy kern-table
value post-subset (kern-only variant, both retain modes).

Regeneration: python script using fontTools subset (legacy_kern=True),
emptying GPOS kern features for one variant and deleting the kern table
for the other, both embedded whole via FlateDecode FontFile2 streams in
minimal xref-table PDFs. Pair values above are from LiberationSerif.
