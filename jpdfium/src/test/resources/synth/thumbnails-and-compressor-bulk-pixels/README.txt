# thumbnails-and-compressor-bulk-pixels

Synthetic fixture trio for the bulk raster pixel paths in PdfThumbnails and
PdfCompressor. All files are hand-authored, text-friendly, and safe to inspect
without native libraries.

- `input.pdf`: minimal PDF 1.4 with one page and a 4x4 RGB `/Thumb` image
  XObject using `/ASCIIHexDecode`. The cross-reference table uses exact byte
  offsets and `startxref` points at the `xref` keyword.
- `expected.txt`: expected decoded ARGB pixels and repeatable offset checks.
- `README.txt`: this inspection note.

How to inspect manually:

1. Open `input.pdf` in any PDF viewer: one page with a 4x4 colored thumbnail.
2. Run `qpdf --check input.pdf` (or any PDF validator) to confirm structure.
3. Read the `xref` block near the end of `input.pdf`; each 10-digit offset is
   the byte position of the corresponding `N 0 obj` line, and the number after
   `startxref` is the byte position of the `xref` line.
4. Compare the 16 hex-decoded RGB triples in object 5 with `expected.txt`.
