FD612 synth: simple-font encoding defaults (absent vs present /Encoding)

One page, seven lines. Each line uses a different standard-14 (or Arial)
simple font so font-name matching is 1:1. Bytes are literal octal escapes
in the content stream; labels are ASCII.

  #  Font (Subtype)             /Encoding          Payload bytes mean
  1  Helvetica (Type1)          /WinAnsiEncoding   WinAnsi "café ©"
  2  Times-Roman (Type1)        (absent)           WinAnsi "café ©"
  3  Courier (Type1)            /MacRomanEncoding  MacRoman "café ©"
  4  Helvetica-Bold (Type1)     (absent)           MacRoman "café ©"
  5  Times-Bold (Type1)         /StandardEncoding  Standard "ÆØæø"
  6  Courier-Bold (Type1)       (absent)           Standard "ÆØæø"
  7  Arial (TrueType)           (absent)           WinAnsi "café ©"

Standard payload codes: Æ=E1 Ø=E9 æ=F1 ø=F9 (PDFium StandardEncoding).
WinAnsi "é ©" = E9 A9. MacRoman "é ©" = 8E A9.

Pre-fix behaviour (PDFium, and PDFBox 3.0.8 identically — probed):
present lines extract as intended; every absent line falls back to
StandardEncoding, so line 2 gives "cafØ '" (E9->Oslash, A9->quotesingle),
line 4 gives "caf<U+008E> '" (8E is undefined in Standard and delivered
as the raw code), line 6 reads back as written, line 7 gives "cafØ '".

Fixed behaviour (output.txt): when a simple non-symbolic font has NO
/Encoding entry and NO /ToUnicode, extraction re-decodes its high
characters as WinAnsi (producer-tolerant default, as in anyconvert):
  line 2 -> "café ©"   (FD314 café -> cafØ case)
  line 4 -> "cafŽ ©"   (MacRoman intent is NOT recoverable without
                        /Encoding; 8E read as WinAnsi is U+017D)
  line 6 -> "áéñù"     (documented trade-off: a producer that really
                        meant Standard but omitted /Encoding now reads
                        as WinAnsi; E1->á E9->é F1->ñ F9->ù)
  line 7 -> "café ©"
Present-/Encoding lines (1, 3, 5) are byte-identical before and after.

Line-break caveat (pre-existing, not part of this fix): on absent lines
the A9 glyph is the raised quoteleft glyph, whose char box sits above
the baseline, so the line builder puts "©" on its own line (plus the
blank line from PDFium's synthetic CR/LF chars), before and after the
fix — pre-fix probe read "cafØ\n'". output.txt pins that current model.

Scope limits (by design):
- /Encoding present in any form (name or dictionary, incl. Differences
  without /BaseEncoding) and /ToUnicode fonts are never remapped.
- Symbolic fonts (FontDescriptor Flags bit 3), Symbol, ZapfDingbats,
  Type0/CID and Type3 fonts are never remapped.
- Matching is by font name (packed records carry no resource name):
  if one base name is used on a page both with and without /Encoding,
  that name is skipped entirely rather than guessed.
- Remapping runs only when the page contains a character >= U+0080;
  a page whose only affected character decodes below that (lone
  A9 -> U+0027) is not re-decoded.
- Undefined Standard slots are delivered by PDFium as the raw code
  (identity); those codes are re-decoded through WinAnsi too.

Regenerate: hand-rolled writer, cf. subagents/fd612-encodings/work/gen_encodings.py
