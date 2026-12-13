FD588 justify-kern synth trio
==============================

input.pdf: hand-written Helvetica (Type1, WinAnsi) 12pt, 9 lines, each
"AVATAR Woven Kern" laid out a different justified/kerned way.
output.txt: expected PdfTextExtractor plainText (9 identical lines).

Line-by-line construction (top to bottom):
1. Left-aligned control. TJ kern inside words: [(A)120(VA)120(TAR)] TJ
   + real space glyphs. Positive TJ numbers tighten kerned pairs.
2. Word fragments positioned absolutely with Tm (one Tj per word).
   PDFium inserts synthetic spaces between fragments.
3. Word-spacing justification via Tw: 14 Tw ... 0 Tw (real spaces).
4. LibreOffice-style justification: real space glyph flanked by TJ
   adjustments, [(TAR) -75 ( ) -75 (Wo)120(ven) -75 ( ) -75 (Kern)] TJ.
   LO splits each justification expansion around the space glyph
   (measured totals 148-246 thousandths of an em).
5. TJ word gaps with NO space glyphs, strong (-240): PDFium inserts
   synthetic spaces; they must remain word breaks.
6. TJ word gaps with NO space glyphs, mild (-120): below PDFium's
   synthetic-space threshold (between -120 and -150 in probes), so the
   extractor must break on line-relative gap geometry. Kern pairs (+120)
   inside words must stay tight.
7. TJ word gaps, no space glyphs, mid (-180): synthetic-space breaks.
8. Uniform TJ letter-spacing (-200 after every glyph incl. spaces):
   the letter-expansion last resort (Chrome text-justify:
   inter-character). PDFium inserts a synthetic space between every
   letter; the extractor must merge them back into words while keeping
   the wider word gaps as breaks.
9. Letter-spacing via Tc: 2.4 Tc (no synthetic spaces in PDFium).

Reference behaviour measured for this probe:
- Chrome (inter-word justify): intra-word glyph deltas identical to
  left-aligned to 0.01px incl. kerned A-V; only space widths grow.
  Chrome (inter-character): every letter delta grows by one uniform
  amount (+0.70px at 20px here); kern deltas preserved additively.
- LibreOffice (DOCX justify -> PDF): intra-word advance deviations
  identical justified vs left (0.00pt); after-space deviations grow by
  one uniform amount per line (+1.04..+1.74pt at 14pt).

Residual ambiguity (documented, not in this trio): TJ word gaps of
-80 thousandths (ink gaps ~0.13-0.22em) partially merge; the smaller
gap is inside the normal side-bearing range.
