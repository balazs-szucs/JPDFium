FD673 vertical glyph forms (vert / vrt2) -- synth trio
========================================================

Question
--------
When text is shaped for vertical writing, do the GSUB features `vert`
(upright vertical forms of CJK punctuation) and `vrt2` (rotated forms of
Latin/ASCII/digits) get applied by this project's shaping API
(FontLib.shapeText, Rust harfrust backend / HarfBuzz fallback)?

Probe result (before fix)
-------------------------
No. There was no vertical shaping mode at all:
- FontLib.shapeText(font, text, size) guessed segment properties from the
  text, which always yields a horizontal direction here.
- The Rust shape_utf8 and the C++ HarfBuzz fallback both shaped with default
  features only, so neither `vert` nor `vrt2` was ever enabled.
- The cluster-shaping paths used for redaction force LTR (by design: they
  only need grapheme clusters).
Probe with harfrust 0.16.2 directly on the synth font below, text "A" +
U+3001 + U+3002 + ",":
  guess/LTR      -> A, ideographiccomma, ideographicfullstop, comma (no subs)
  TTB            -> A, ideographiccomma.vert, ideographicfullstop.vert,
                    comma.vert        (vert auto-enabled by vertical dir;
                                       A unchanged: vrt2 NOT auto-enabled)
  TTB + vrt2     -> A.vrt2, ideographiccomma.vert, ideographicfullstop.vert,
                    comma.vert        (vrt2 as user feature; comma mapped by
                                       both features takes vert, lookup 0)
Real-font check (Hiragino Kaku Gothic W3, system font): `vert` maps
U+3001/U+3002/U+FF0C/U+FF0E/U+FF1A etc. to vertical forms; `vrt2` maps
ASCII space, punctuation, digits and Latin to rotated forms. The input
sets are disjoint, so enabling both in vertical shaping is the intent.

Synth font (fonts/vert-synth.ttf, 7.7 KB)
-----------------------------------------
Built with fontTools from the bundled DejaVuSerif.ttf (test resource):
cloned glyph outlines for the CJK punctuation codepoints DejaVu lacks
(U+3001 ideographiccomma, U+3002 ideographicfullstop, U+FF0C
fullwidthcomma, U+FF1A fullwidthcolon; cmap patched), cloned `.vert` /
`.vrt2` variant glyphs, then subset with pyftsubset retaining
--layout-features="vert,vrt2". GSUB has two single-substitution lookups:
  lookup 0 `vert`: comma, period, colon, ideographiccomma,
                   ideographicfullstop, fullwidthcomma, fullwidthcolon
                   -> same-named `.vert` glyphs
  lookup 1 `vrt2`: A, comma, period, exclam -> `.vrt2` glyphs
Subsetting renames glyphs; final glyph-id map:
  0 .notdef   1 exclam    2 comma     3 period    4 colon     5 A
  6 U+3001    7 U+3002    8 U+FF0C    9 U+FF1A
  10 comma.vert   11 period.vert  12 colon.vert
  13 U+3001.vert  14 U+3002.vert  15 U+FF0C.vert  16 U+FF1A.vert
  17 A.vrt2      18 comma.vrt2    19 period.vrt2  20 exclam.vrt2

input.pdf
---------
Hand-written (python, computed xref) one-page PDF embedding the synth
font as a Type0/Identity-H CIDFontType2 (CIDToGIDMap Identity, ToUnicode
for the 9 horizontal glyphs). Content stream draws CIDs 5,6,7,2,1 =
"A" + U+3001 + U+3002 + "," + "!" at 24pt. PDFium draws CID glyphs as
authored -- it does not apply GSUB vert/vrt2 -- so this page extracts and
renders the horizontal forms. Vertical forms must be selected at
authoring/shaping time, which is what the fixed API provides.

output.txt
----------
Expected extracted text of input.pdf: A + U+3001 + U+3002 + "," + "!".

Fix exercised by VerticalShapeTest
----------------------------------
FontLib.shapeText(font, text, size, vertical=true) shapes top-to-bottom
with `vert` and `vrt2` enabled (new native entry points:
jpdfium_text_shape_vertical / jpdfium_text_shape_packed_vertical in the
Rust backend and the HarfBuzz fallback; the old 3-arg API is unchanged
horizontal shaping).
Expected: horizontal "A<U+3001><U+3002>,!" -> glyphs 5,6,7,2,1 (ax>0, ay=0);
vertical same text -> A.vrt2, U+3001.vert, U+3002.vert, comma.vert (ax=0,
ay<0). A font with no vert/vrt2 (bundled DejaVuSerif) keeps identical
glyphs, only direction/advances change.
