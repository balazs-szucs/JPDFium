Standalone SVG embedded-font synth (FD630)
===========================================

input.svg is a standalone SVG file carrying its own font: a 200x80 white
canvas with the text "AgQ" (48px black) in family "FD630 Embedded", plus an
@font-face rule whose src is a base64 data: URI (font/ttf). This is the
portable form for a standalone .svg: no system font, file, or network fetch
is needed to render the text as intended.

The embedded program is fonts/fd630-embedded.ttf: DejaVu Serif subsetted to
the glyphs "AgQ" (9.4 KB) with its name table rewritten to the family
"FD630 Embedded" (fontTools: pyftsubset --text=AgQ, then rename name IDs
1/4/6/16). No system font directory provides that family, so any render
using its distinctive serif glyphs can only have come from the embedded
data -- the fallback render (same SVG without the @font-face rule) uses a
generic system font and differs in hundreds of pixels. DejaVu is free
software (see the DejaVuSerif.ttf already in fonts/).

Behaviour pinned by SvgConverterTest.honoursFontEmbeddedAsDataUri,
externalFontReferencesStayUnfetched and malformedFontFaceDataFallsBackCleanly,
plus the Rust svg_font_face_tests in native/rust/jpdfium-impl/src/lib.rs:

  * @font-face data:font/ttf;base64,... programs are loaded into the
    renderer's font database (usvg 0.50 does not parse @font-face itself)
    and change the render vs the fallback.
  * External font references (src:url(fd630-embedded.ttf), http:, file:)
    are never fetched -- the render is pixel-identical to the no-@font-face
    fallback, matching the image resolver's trust boundary for untrusted SVG.
  * Malformed base64 font data is ignored (fallback render), not fatal.
  * The declared CSS family is not aliased: fontdb matches by the font
    program's internal family name, which is what embedding tools emit.
    WOFF/WOFF2 data URIs are not parsed by fontdb and are ignored;
    TTF/OTF/TTC data URIs work. Percent-encoded (non-base64) data URIs are
    skipped. Caps: 32 fonts, 16 MiB per font, 32 MiB total.

output.txt records the ink/diff measurements behind the assertions
(measured on macOS arm64 with the real natives; absolute ink counts are
renderer-version pinned, the assertions use wide margins).
