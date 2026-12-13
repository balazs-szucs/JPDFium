FontDescriptor /Flags mapping synth (FD593)
============================================

input.pdf is a hand-written one-page PDF (Type1, WinAnsi, 600-wide /Widths,
no embedded programs) whose eleven fonts carry neutral /BaseFont names on
purpose: a name-based style guess ("contains serif/italic/mono") must NOT
resolve them, so every assertion below separates descriptor-driven handling
from name-driven handling. Each font has an indirect /FontDescriptor with
the /Flags shown (ISO 32000-1 table 123, 1-based bit positions):

  F1  ProbeSans       32      (bit 6 Nonsymbolic)                    "F1 sans nonsymbolic"
  F2  ProbeMono       33      (bit 6 + bit 1 FixedPitch)             "F2 fixedpitch"
  F3  ProbeSerif      34      (bit 6 + bit 2 Serif)                  "F3 serif"
  F4  ProbeSymbolic   4       (bit 3 Symbolic)                       "F4 symbolic"
  F5  ProbeScript     40      (bit 6 + bit 4 Script)                 "F5 script"
  F6  ProbeItalic     96      (bit 6 + bit 7 Italic, ItalicAngle -12) "F6 italic"
  F7  ProbeAllCap     65568   (bit 6 + bit 17 AllCap = 1<<16)        "F7 ALL CAPS LABEL"
  F8  ProbeSmallCap   131104  (bit 6 + bit 18 SmallCap = 1<<17)      "F8 Small Cap Label"
  F9  ProbeForceBold  262176  (bit 6 + bit 19 ForceBold = 1<<18)     "F9 forcebold"
  F10 ProbeSerifItal  98      (bit 6 + bit 2 + bit 7, angle -12)     "F10 serif italic"
  F11 ProbeUnused     34      (serif; in /Resources, never drawn)    (no line)

writer-input.pdf is a second one-page PDF with five descriptor-less Type1
fonts (WriterProbeSerif/Mono/SansItalic/Sans/SerifBoldItalic), used to pin
the /Flags the embedder's writer stamps when it creates a descriptor from
a font program (Liberation Serif/Mono/Sans faces).

output.txt is PageText.plainText() for page 0 of input.pdf.

Probe findings behind FD593 (before the fix):

* PdfFontAuditor.audit (PDFium FPDFFont_GetFlags) reported every drawn
  font's descriptor flags plus a spurious FixedPitch bit (32 -> 33,
  262176 -> 262177, ...): for non-embedded faces PDFium synthesizes flags
  from its fallback face. The descriptor bits themselves round-tripped
  exactly, including AllCap/SmallCap/ForceBold at 1<<16/1<<17/1<<18.
* PdfFontAuditor.auditAll reported flags=0 for the resource-only
  ProbeUnused even though its descriptor carries 34: the qpdf font
  inventory emitted no /Flags at all.
* The qpdf writer (newDescriptor) stamped only Symbolic/Nonsymbolic,
  Italic and FixedPitch: embedding LiberationSerif produced Flags 32
  (no Serif bit) and LiberationSerif-BoldItalic produced 96.
* PdfFontEmbedder name resolution (and the redact system-font fallback)
  left neutral names unresolved although the descriptor classified them.

Fixes pinned by FontFlagsSynthTest (stirling.software.jpdfium.doc):

  1. The inventory JSON now carries "flags" per font (-1 = descriptor
     without an integer /Flags), FontResource exposes it, and auditAll
     prefers descriptor flags over PDFium page flags when a descriptor
     exists; resource-only fonts report their descriptor flags.
  2. newDescriptor stamps Serif (bit 2) and Script (bit 4) from the
     face's PANOSE classification (family 2 + serif style 2-10; family 3),
     skipping Serif for fixed-width faces so slab mono faces stay
     FixedPitch-only. AllCap/SmallCap/ForceBold have no face signal and
     are never stamped.
  3. embedMissing (and the file variant) falls back to descriptor flags
     when a name resolves nowhere: FixedPitch -> mono group, Serif ->
     serif group, else sans group; Italic selects the italic face.
     Symbolic-only and Script faces stay unresolved. ForceBold is never
     treated as a bold-face request.
  4. The redact system-font fallback takes the font's descriptor flags so
     family-less names still resolve by mono/serif/italic traits.

Residual, documented behaviour:

* audit() alone still reports PDFium's synthesized flags for
  non-embedded faces (the +FixedPitch fallback pollution); auditAll
  reconciles against the descriptor. Embedded faces report exactly.
* diagnose(String, ...) stays name-only: it has no document/descriptor.

Regeneration: both PDFs were produced by small Python scripts writing
minimal xref-table PDFs (objects: catalog, pages, page, content stream,
font + descriptor pairs for input.pdf; descriptor-less fonts for
writer-input.pdf). ForceBold (bit 19) is pinned as a constant and by
F9's descriptor value; no reader treats it as bold weight.
