Saddle-stitch booklet imposition fixture trio.

Open input.pdf (5 pages, labels "Page 1" to "Page 5") and output.pdf (4 sides).
The booklet flow pads to 8 pages and folds two A3 landscape sheets:

  output side 1: blank left half, "Page 1" right half
  output side 2: "Page 2" left half, blank right half
  output side 3: blank left half, "Page 3" right half
  output side 4: "Page 4" left half, "Page 5" right half

Check each side is A3 landscape (1190 x 842 pt), that the blank halves stay blank,
that no source page text is doubled or lost, and that qpdf --check reports no errors.
The automated check is PdfPrintBookletTest under jpdfium/src/test/java.
