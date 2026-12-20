Synthetic duplicate-detector fixture
====================================

input.pdf is a hand-built, uncompressed PDF 1.4 with exactly three pages:
  page 0 (index 0): solid black left half, white right half.
  page 1 (index 1): white left half, blue right half.
  page 2 (index 2): identical to page 0.

Pages 0 and 2 share the same content stream bytes, so exact perceptual
hashing reports one duplicate group containing pages [0, 2] with distance 0.
Page 1 is visually and structurally distinct.  The expected result is
recorded in expected.txt.

Human inspection
----------------
1. Open input.pdf in any PDF viewer (for example Preview or Chrome).
   You should see page 1 and page 3 with a black left half, and page 2 with
   a blue right half.
2. Check the xref table: startxref points to byte 672, and all nine 20-byte
   xref entries point at the matching "N 0 obj" lines:
   object 1 at 9, 2 at 58, 3 at 127, 4 at 231, 5 at 306, 6 at 410,
   7 at 493, 8 at 597, with object 0 as the free entry.
3. Optionally run a PDF validator such as qpdf --check input.pdf or
   pdfinfo input.pdf.
4. Run PdfDuplicateDetectorTest (pure Java, no native libraries needed) or
   a native integration check that calls PdfDuplicateDetector.detect(doc)
   on input.pdf and compares the output with expected.txt.
