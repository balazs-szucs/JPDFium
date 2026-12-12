# rp06 headerless fixtures (pdf.js bug1606566)

Synthetic damage applied to one valid one-page PDF (classic xref, Helvetica
text "Hello headerless world", see `output.txt`):

- `headerless-same-length.pdf` — the 8 bytes `%PDF-1.5` replaced by `JUNKJUNK`;
  total length and every xref offset unchanged, only the version marker gone.
- `headerless-shifted.pdf` — 64 junk bytes prepended before `%PDF-1.5`,
  shifting every object by 64.
- `headerless-mangled-zeroed-xref.pdf` — same-length mangled header plus every
  xref offset zeroed (`0000000000 00000 n`).

pdfinfo and mutool recover all three. Exercised by
`HeaderlessRecoveryTest` (byte[], Path and stream opens must extract
`output.txt`).
