Blank page stride and safety fixture
===================================

input.pdf is a minimal hand-built PDF 1.4 file with two 200 x 200 pt pages.

- Page 0 is blank: its content stream only issues q / Q, so it renders pure white.
- Page 1 is not blank: its content stream fills a centered 120 x 120 pt black square.

Every xref entry is a 10-digit byte offset and startxref points at the xref table
(byte 464 in the committed file). All six objects are listed in the xref table.

How to inspect by hand
----------------------

1. Open input.pdf in any PDF viewer. Page 1 should be plain white and page 2
   should show a centered black square.
2. Verify the cross-reference offsets with a short script or tool, for example:
   python3 -c "d=open('input.pdf','rb').read(); i=d.index(b'startxref'); print(d[int(d[i+10:d.index(b'\n',i+10)]):][:4])"
   The output must be b'xref'. Each offset in the table should point at the
   matching "<n> 0 obj" header.
3. Run BlankPageDetectorTest. It is a pure JUnit test: no native library is
   needed. It checks this fixture trio, plus padded-stride, truncated-buffer,
   and variance cases for BlankPageDetector.isUniform.

Why the stride tests matter
---------------------------

PDFium bitmaps can have row strides wider than width * 4 because rows are
padded. BlankPageDetector.isUniform scans each row using the supplied stride and
ignores padding bytes. The unit test fills padding with 0x00 and 0xFF garbage to
prove those bytes do not affect the variance result.
