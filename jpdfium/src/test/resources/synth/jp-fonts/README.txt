Synth fixture for FD656: Japanese font family aliases in PdfFontEmbedder.

input.pdf (792 bytes, hand-written, xref computed by the generator below)
  Object 1: Catalog -> Pages 2 0 R
  Object 2: Pages, one kid (object 3)
  Object 3: Page 612x792, Resources /Font << /F1 4 0 R /F2 5 0 R >>, Contents 6 0 R
  Object 4: /Type /Font /Subtype /TrueType /BaseFont /MS-Mincho
            /Encoding /WinAnsiEncoding   (no FontDescriptor, no Widths, no program)
  Object 5: /Type /Font /Subtype /TrueType /BaseFont /YuGothic
            /Encoding /WinAnsiEncoding   (no FontDescriptor, no Widths, no program)
  Object 6: content stream
            BT /F1 24 Tf 72 720 Td (JP Mincho 123) Tj ET
            BT /F2 24 Tf 72 680 Td (JP Gothic 456) Tj ET

Neither Japanese family exists on a typical Linux/macOS host under those names
(macOS ships Hiragino instead; Windows ships the real MS/Yu faces), and the
bundled jpdfium-fonts pack carries no Japanese face, so before FD656 both fonts
stayed unresolved (PdfFontEmbedder.diagnose: "no matching font", bundled-only
and system indexes alike). After FD656 the Mincho (serif) and Gothic (sans)
groups in PdfFontEmbedder.METRIC_COMPATIBLE alias MS-Mincho/MSPGothic/YuGothic
and kin to the pack's CJK face, Droid Sans Fallback Full (its cmap covers
Hiragana, Katakana and CJK unified ideographs).

output.txt
  Expected extracted text lines after embedMissing substitutes both fonts:
  JP Mincho 123 / JP Gothic 456 (see PdfFontEmbedderTest
  japaneseSynthFontsEmbedViaFamilyAliases).

Regeneration: rebuild the six objects above with exact xref byte offsets
(standard "%PDF-1.4" header, "0000000000 65535 f" free entry, 20-byte xref rows)
and the %EOF-terminated trailer << /Size 7 /Root 1 0 R >>.
