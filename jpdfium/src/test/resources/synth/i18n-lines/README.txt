Arabic line printed from HTML by Chrome (arabic-pure.pdf, body text only;
Chrome header/footer lines are also on the page).
Expected: the body is one line in logical order "مرحبا بالعالم".
PDFium returns the glyphs in logical order, but their ink-box bottoms vary
(descending ر, final م) on the shared baseline; PdfTextExtractor.buildLines
must keep them on one line (see PdfTextExtractorTest).
