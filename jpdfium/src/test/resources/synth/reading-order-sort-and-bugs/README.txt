Synthetic reading order fixture (reading-order-sort-and-bugs)

input.pdf is a hand-built, uncompressed single-page PDF 1.4 document.
MediaBox: [0 0 612 792]. Font: Helvetica 12.

Text layout in PDF points:
  y=750, x=200: Quarterly Field Report (top 10% header)
  y=690, x=72:  Section One (short heading, stays body flow)
  y=620, x=72:  This paragraph carries the main body text for the reading order fixture.
  y=50,  x=72:  Footnote: synthetic reading order fixture. (bottom 10% footnote)

expected.txt lists the expected reading-order blocks as REGION | text.
The xref table uses absolute byte offsets and startxref points to the xref table.

How to inspect:
  1. Open input.pdf in any PDF viewer to confirm the visual layout.
  2. Run pdfinfo input.pdf or qpdf --check input.pdf to validate the file.
  3. Run PdfReadingOrder.analyze on input.pdf and compare block order and regions
     with expected.txt.
