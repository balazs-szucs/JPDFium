Differences glyph-name -> Unicode synth (FD613)
================================================

input.pdf is a hand-written one-page PDF with 22 non-embedded Type1 fonts
(/BaseFont /DejaVuSans, empty descriptor). Font Fi has one /Differences entry
[233 /<name>] (code 0xE9) and draws byte 0xE9 on its own line. The test runs
PdfFontEmbedder.embedMissing (bundled DejaVu substitute + qpdf writer), then
asserts PdfTextExtractor plain text equals output.txt and spot-checks the
generated /ToUnicode entries.

Lines, top to bottom (name -> expected Unicode):

  1  uni0041        -> A                    uniXXXX control
  2  u00E9          -> U+00E9               uXXXX control
  3  ff             -> U+FB00               ligature name, AGL
  4  fi             -> U+FB01               ligature name, AGL
  5  fl             -> U+FB02               ligature name, AGL
  6  ffi            -> U+FB03               ligature name, AGL
  7  ffl            -> U+FB04               ligature name, AGL
  8  st             -> U+FB06               ligature name missing from legacy AGL list
  9  longst         -> U+FB05               ligature name missing from legacy AGL list
 10  f_i            -> U+FB01               underscore ligature spelling
 11  f_f_i          -> U+FB03               underscore ligature spelling
 12  s_t            -> U+FB06               underscore ligature spelling
 13  longs_t        -> U+FB05               underscore ligature spelling
 14  uni00660069    -> U+FB01               multi-group uniXXXX sequence for "fi"
 15  uni006600660069-> U+FB03               multi-group uniXXXX sequence for "ffi"
 16  A.swash        -> A                    dotted variant, base name
 17  uni0041.alt    -> A                    dotted variant, base name
 18  fi.alt         -> U+FB01               dotted variant, base name
 19  uni066E.fina   -> U+066E               post-only glyph (.fina variant has no
                                            cmap entry); ToUnicode comes from the name
 20  Omega          -> U+03A9               AGL control
 21  eacute         -> U+00E9               AGL control
 22  u1F600         -> U+1F600              astral uXXXXX, packed surrogate pair

Probe findings on unmodified origin/main (width of code 0xE9 per font,
DejaVuSans donor; .notdef width was 600 and no ToUnicode entry was made):
lines 3-7, 20-22 and the uniXXXX/uXXXXX controls already resolved through
the donor cmap. Lines 8-18 fell back to .notdef (AGL table omits st/longst;
underscore spellings, multi-group uni sequences and dotted variants were not
decoded). Line 19 resolved to its post glyph (width 981) but received no
ToUnicode entry because that glyph has no cmap entry -- the writer only
took Unicode from the donor cmap reverse map.

Fix (native/bridge/src/jpdfium_qpdf.cpp glyphForName, plus st/longst rows in
adobe_glyph_names.inc): dotted-variant bases, "_" component and multi-group
uni sequences decode to their ligature presentation codepoint (or joined
post name, e.g. fi/st/longst, when the donor carries that glyph); and
pinTrueTypeMapping falls back to unicodeForGlyphName (the same decoding,
face-independent) when a resolved glyph has no cmap Unicode, so post-only
glyphs like uni066E.fina gain a ToUnicode entry.

Deliberately not decoded (pinned by DifferencesSynthTest controls):
custom names (myglyph, G065), glyphNNNNN names (glyph00065, glyph123) --
the digits are neither a Unicode value nor a substitute-font glyph id, so
they stay .notdef rather than inventing a mapping; ft (no ligature
codepoint and no DejaVu glyph); lowercase-hex uXXXX (u004a, AGL requires
uppercase; uniXXXX keeps its leniency); invalid/out-of-range uni/u forms
(uni41Z1, u110000, surrogates). With the Helvetica/Liberation donor, ff,
ffi, ffl, st and longst remain .notdef because that donor has no such
glyphs in cmap or post -- a missing glyph is not approximated.

output.txt note: the generated /ToUnicode destinations are the FBxx
presentation forms in the table above, but PdfTextExtractor decomposes
ligature codepoints, so output.txt spells them as their component letters
(ff, fi, fl, ffi, ffl, st, and longst as U+017F U+0074). Everything else
matches the table verbatim, including the astral pair on line 22.

Regeneration: input.pdf was produced by a small Python script writing the
content stream above into a minimal xref-table PDF (objects: catalog,
pages, page, one content stream, 22 Type1 font objects as described).
output.txt is PdfTextExtractor.plainText() for page 0 of the embedMissing
output and is asserted by
stirling.software.jpdfium.doc.DifferencesSynthTest.
