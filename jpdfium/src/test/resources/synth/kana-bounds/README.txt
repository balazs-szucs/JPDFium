FD667 synth trio: Japanese kana word boundaries in extracted text.

input.pdf is generated with PyMuPDF (fontname="japan", a Type0
UniJIS-UTF16-H font) by writing a custom content stream of TJ/Tm
operations over the embedded font, one line per boundary pattern:

  1. gapless:            私は学生です。
  2. TJ -300 per char:   東京に行きます。
  3. Tc 6 tracking:      ひらがなカタカナです
  4. real spaces:        私 は 学生 です
  5. Latin, TJ -300, CJK: Hello 世界です
  6. CJK, TJ -300, Latin: 世界ですHello
  7. ideographic spaces: 私　は　学生   (U+3000 between groups)

MuPDF (pymupdf get_text("words") / get_text()) on this file yields
exactly output.txt as plain text, with words:
  私は学生です。 / 東京に行きます。 / ひらがなカタカナです /
  私 / は / 学生 / です / Hello / 世界です / 世界ですHello /
  私<U+3000>は<U+3000>学生

That is: MuPDF never breaks a word after a wide (CJK) character for
TJ/Tm gaps (PDFium surfaces those gaps as zero-width synthetic
spaces), it does break after a Latin glyph, real space glyphs break
everywhere, and U+3000 stays inside the word. Before the FD667 fix,
JPDFium shredded lines 2 and 6 into per-character words (inserting
spaces into the extracted Japanese text) and split line 7 at every
U+3000, replacing it with ASCII spaces in plainText(). Lines 1, 3,
4 and 5 already matched MuPDF and are pinned as regression anchors.

Halfwidth katakana (FF66-FF9D) is east-asian narrow and intentionally
outside the wide-glyph glue rule.
