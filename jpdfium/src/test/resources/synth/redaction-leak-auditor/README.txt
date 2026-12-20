Synthetic fixture for PdfRedactionLeakAuditor.

Files:
  input.pdf   Minimal single-page PDF with deliberate leaks in content
              stream, ActualText, link URI, annotation text, Info dict,
              XMP metadata, outline title, AcroForm value, and structure
              tree text.
  output.pdf  Minimal single-page clean PDF with no forbidden terms.
  expected.txt Expected vectors and clean result.

The PDFs use classic xref tables with exact byte offsets. The startxref
value at the end of each file is the byte offset of the xref keyword.
Every in-use xref entry points to the matching "N 0 obj" header.

How to inspect manually:
  1. Open input.pdf in any PDF viewer to see the page text.
  2. Search the raw bytes for the forbidden terms, for example with
     strings or a text editor, and inspect objects 5, 7, 9, 11, 12, 13, 14.
  3. Check that output.pdf contains only the public summary text.
  4. Optionally verify xref offsets by checking that seeking to the
     startxref offset in each PDF lands on the "xref" keyword.

Run PdfRedactionLeakAuditorTest to confirm expected behavior.
