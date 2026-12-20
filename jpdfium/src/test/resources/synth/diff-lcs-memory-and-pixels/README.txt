Synthetic PDF diff fixture for the line diff memory and pixel comparison tests.

Files:
- input.pdf: single page PDF (200 x 100 pt) with the text Hello World in Helvetica.
- expected.txt: the text a human should see when extracting page text from input.pdf.

How to inspect:
1. Open input.pdf in any PDF viewer and confirm one page showing Hello World.
2. Confirm expected.txt contains Hello World.
3. Open input.pdf in a text editor and check that startxref points to the xref table
   and that each xref entry offset points to the matching N 0 obj header.
