Type1C (bare CFF) kern-pair spacing synth (FD559)
====================================================

input.pdf is a hand-written one-page PDF whose only font is a bare CFF
program (FontFile3 /Subtype /Type1C, no sfnt container) holding glyphs
.notdef/A/V/space subsetted from STIXGeneral.otf, with an explicit
/Widths array (A=722, V=722 in 1000-em units, matching the CharStrings)
and a ToUnicode CMap (65->A, 86->V). Font size is 100pt. Two lines:

  1  <4156> Tj at Tm x=100        width-only placement: the V glyph origin
                                  sits at 100 + 72.2pt. The source OTTO
                                  font's GPOS 'kern' feature would tighten
                                  AV by 83/1000em (8.3pt at this size), but
                                  a bare CFF program carries no GPOS/kern
                                  table, and PDF text placement must not
                                  invent one: only the content stream and
                                  the font widths place glyphs.
  2  [<41> -120 <56>] TJ at x=100 the only legal kerning channel for this
                                  flavour: a TJ adjustment of -120
                                  thousandths of an em pushes V a further
                                  12pt right (origin 100 + 72.2 + 12).
                                  (-120 stays below the TJ magnitude at
                                  which PDFium inserts synthetic space
                                  glyphs, so both lines read as one word;
                                  larger TJ word gaps and their synthetic
                                  spaces are FD518's reconstruction topic,
                                  flavour-independent.)

Type1CKernSynthTest asserts (via PdfTextExtractor char boxes):
  * plainText() equals output.txt ("AV" per line);
  * line 1: V ink x minus A ink x is the A advance plus the lsb delta
    (722 + (16-15) units = 72.3pt), NOT reduced by the OTTO GPOS kern;
  * line 2: A ink x is unchanged from line 1 and V ink x moves exactly
    the TJ adjustment (+12pt), proving TJ kerning is honoured verbatim
    for Type1C fonts.

Regeneration: subset STIXGeneral.otf to glyphs .notdef,A,V,space with
fontTools (pyftsubset), slice the 'CFF ' table out of the subset sfnt,
and write the objects above into a minimal xref-table PDF (catalog,
pages, page, content stream, Type1 dict with /Widths + /ToUnicode,
FontDescriptor with FontFile3 stream). output.txt is
PageText.plainText() for page 0.
