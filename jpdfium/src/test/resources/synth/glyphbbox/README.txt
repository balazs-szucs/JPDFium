FD635 glyph-overflow synth PDFs (page 400x400pt, rendered at 72dpi = 1pt/px)

type3-overflow.pdf
  Type3 font /F1, FontMatrix [0.001 0 0 0.001 0 0], declared
  /FontBBox [0 0 500 500]. One glyph 'A' (code 65, width 1000, d0 coloured)
  drawn at font size 100 with baseline origin (150,150):
    body            0,0     500x500  glyph units  (black)  -> inside FontBBox
    top accent      100,800 300x200                (blue)   -> y 230..250pt pdf
    right overshoot 800,100 200x300                (green)  -> x 230..250pt
    left overshoot  -200,100 200x300               (magenta)-> x 130..150pt
    bottom overshoot 100,-300 300x200              (yellow) -> y 120..140pt
  If a renderer clipped Type3 glyphs to FontBBox, only the black body
  (x150..200, y150..200) would appear.

ttf-overflow.pdf
  Simple WinAnsi TrueType font, embedded subset (DejaVuSans, glyphs
  Â A g) via /FontFile2. /FontDescriptor declares the deliberately tiny
  /FontBBox [0 0 100 100] (also /Ascent 100 /CapHeight 100), while the
  real outlines (2048 upem) reach: Â yMax 1901 (=928/1000em), A yMax 1493
  (=729/1000em), g yMin -426 (=-208/1000em), xMax 1384 (=676/1000em).
  Text "ÂAg" in red at 100pt, first baseline (60,80). If a renderer
  clipped to the descriptor FontBBox, only a strip y80..90pt, x60..70pt
  of the first glyph would appear; the circumflex accent (y~155-173pt),
  the A apex (y~153pt) and the g descender (y59..80pt) would be gone.

Reference renders (MuPDF 1.28.5 `mutool draw -r 72`, Poppler 26.10):
both PDFs paint every overflow region in full; MuPDF and Poppler give
identical red-pixel counts on ttf-overflow.pdf.
