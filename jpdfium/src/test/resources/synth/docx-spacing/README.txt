FD553 DOCX character-spacing fixtures (hand-built, Helvetica, no compression).

tracked.pdf    Tc 3 at 16pt "TRACKED HEADING", Tc 0 at 12pt body, Tc 3 at 12pt "MMMMMMMM"
untracked.pdf  Same strings, Tc 0 everywhere
tight.pdf      Tc -1 at 16pt "TRACKED HEADING", Tc 0 at 12pt body

Probe (PdfTextExtractor tight glyph boxes): Tc shifts every inter-glyph gap
by exactly Tc. Natural (Tc 0) median gap is 1.75pt at 16pt (0.11em) and
1.74pt for "MM.." at 12pt; tracked medians are 4.75pt and 4.74pt.
PdfDocxExporter estimates Tc as medianGap - 0.10*fontSize, so Tc 3 recovers
as 63 twips (heading) and 71 twips (MMMMMMMM), Tc -1 as -17 twips, Tc 0 as none.
