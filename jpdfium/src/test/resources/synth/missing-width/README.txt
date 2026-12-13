MissingWidth / broken-width program fallback synth (FD597)
============================================================

input.pdf is a hand-written one-page PDF (no embedded programs) with four
fonts, each exercising a different width source. The test
(stirling.software.jpdfium.doc.MissingWidthFallbackTest) embeds a good
ArialMT program (extracted from pdfs/general/basic-text.pdf) into F1, F2
and F4, and a width-less variant of the same program (every hmtx advance
zeroed) into F3, then asserts PageText.plainText() equals output.txt plus
the width entries recorded in the rewritten dictionaries.

Fonts and the widths they carry:

  F1 PartialArial (TrueType): /FirstChar 65 /LastChar 66 /Widths [1000 200],
     no /FontDescriptor, hence no /MissingWidth. Codes outside A-B have no
     width at all.
  F2 PlainArial (TrueType): no descriptor, no /Widths.
  F3 Helvetica (Type1, standard 14): no descriptor, no /Widths. Before
     embedding, layout uses the standard-14 substitute face (AFM widths:
     A 667, i 222, W 944 at 12pt). The test embeds a program that lacks
     widths into it.
  F4 FakeCID (Type0 / CIDFontType2 descendant, Identity-H, ToUnicode):
     descendant has neither /W nor /DW and a descriptor with no program.

Probe findings behind the fix (char origins via extractCharPositionsJson,
render ink spans agree in every case):

* Simple font with no /Widths: widths come from the face (AFM substitute
  for standard 14, generic substitute for other names, embedded program
  when present). /MissingWidth is ignored in this branch, even when
  declared as 1000 or 0 (Helvetica/Arial with MissingWidth 1000 and 0
  extract identically to the no-descriptor cases).
* Simple font with /Widths: entries win; codes outside
  FirstChar..LastChar take /MissingWidth when declared (500 in the probe)
  and the spec default 0 when it is absent (or when the entry itself is
  an explicit 0). Zero-advance inked glyphs overprint at one origin and
  PDFium's text page coalesces the repeats, so extraction loses
  characters ("CCCCCC" -> "C", "Hello World" -> "Helo Wrd").
* CID font: advances come only from /W, else /DW, else the spec default
  1000. The font program's advances are never consulted, so a CID
  descendant with neither /W nor /DW lays out at 1000 per glyph before
  and after embedding.

Embedder behaviour before the fix (PdfFontEmbedder.embed):

* F1 gained a descriptor without /MissingWidth, so uncovered codes kept
  the 0 collapse after a real program was embedded (S2 probe).
* F3 gained an explicit all-zero /Widths array from the width-less
  program, cementing the collapse into the dictionary even though the
  pre-embed substitute layout extracted correctly (S6/S7 probes). The
  same collapse happens for a pre-embedded width-less program with a
  declared /MissingWidth 1000 and no /Widths (S8 probe): upstream
  ignores /MissingWidth without /Widths and ignores AFM widths once a
  program is embedded. With an AFM /Widths array present the dict widths
  rescue layout despite the broken program (S8b probe).

Fix (native/bridge/src/jpdfium_qpdf.cpp):

* addWidths no longer ignores FT_Get_Advance errors, and a zero advance
  for a glyph that still paints (outline points or a non-empty box)
  records a fallback width instead of 0: declared /MissingWidth first,
  then the .notdef advance, then the space advance, then 1000 (one em).
  Legitimately empty zero-advance glyphs (space, inkless .notdef) keep 0,
  and negative advances (combining marks in the program) are kept.
* newDescriptor records that fallback as /MissingWidth (declared value
  when a descriptor already carries one is untouched), so codes outside
  a pre-existing partial /Widths advance by it after embedding instead
  of collapsing to 0. For the ArialMT fixture that is its .notdef
  advance, 750/1000 em; for the width-less program every fallback source
  is 0, so /MissingWidth and inked zero-advance widths record 1000.

Deliberately unchanged:

* Existing /Widths entries (including explicit zeros and partial
  ranges) are kept, per the embedder contract that text never moves;
  a declared /MissingWidth (500 in the S3 probe) is kept as-is.
* CID descendants gain no /W and no /DW from embedding: pre-embed layout
  is already DW-driven (spec default 1000), and synthesizing /W from the
  program would move text the document placed by /DW. The test pins
  this: F4's descendant still has neither key after embedding.
* Pre-embedded width-less programs without /Widths (S8) still collapse
  in PDFium itself; that is upstream layout, not embedder output, and
  repairing it would need upstream or a full repairWidths rewrite.

Regeneration: input.pdf was produced by a small Python script writing
the objects above into a minimal xref-table PDF. output.txt is
PageText.plainText() for page 0 after the embeds described above and is
asserted by MissingWidthFallbackTest.
