Synthetic table extraction fixture.

input.pdf is a minimal single-page PDF (MediaBox 612x792 points) with a
3-row by 3-column left-aligned table drawn in Helvetica 12pt:
  rows at y = 700, 680, 660; columns at x = 50, 200, 350.

How to inspect:
1. Open input.pdf in any PDF viewer. The visible text should be:
     Name   Age  City
     Alice  30   Paris
     Bob    25   London
2. Run PdfTableExtractor on page 0 and compare with expected.txt.
3. The expected CSV is:
     Name,Age,City
     Alice,30,Paris
     Bob,25,London

The PDF uses uncompressed content and a conventional xref table with
exact byte offsets so it can also be inspected with a text editor.
