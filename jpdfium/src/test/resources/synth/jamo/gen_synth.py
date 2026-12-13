#!/usr/bin/env python3
"""Generate the FD674 Hangul-jamo synth trio (input.pdf + output.txt).

input.pdf is a hand-written one-page PDF with an Identity-H CID font whose
ToUnicode CMap maps sequential CIDs to the exact codepoints below. No font
program is embedded: the probe is about the Unicode values PDFium reports
for decomposed (NFD-style) conjoining-jamo sequences, composed syllables,
orphan jamo and extended jamo, not about glyph outlines.

Lines (top to bottom):
  1  decomposed L+V+T            U+1112 U+1161 U+11AB      -> 한
  2  decomposed L+V              U+1100 U+1161             -> 가
  3  composed syllables          U+AC00 U+D55C             -> 가한 (two chars: PDFium
     drops single-syllable Tj objects in this no-embedded-font synth, a synth
     artifact verified by probe; multi-syllable lines extract normally)
  4  orphan V,T,L jamo           U+1161 U+11AB U+1112      -> unchanged
  5  decomposed word 한글        U+1112 U+1161 U+11AB U+1100 U+1173 U+11AF -> 한글
  6  L+V+T+T (second T orphan)   U+1100 U+1161 U+11A8 U+11A8 -> 각 + U+11A8
  7  L+L+V (first L orphan)      U+1100 U+1100 U+1161      -> U+1100 + 가
  8  decomposed + space + decomp U+1112 U+1161 U+11AB U+0020 U+1100 U+1161 U+11A8 -> 한 각
  9  LV syllable + trailing jamo U+AC00 U+11A8             -> 각
 10  ASCII around decomposed    U+0041 U+1112 U+1161 U+11AB U+0042 -> A한B
 11  extended jamo (no canonical composition) U+A960 U+D7B0 -> unchanged
 12  decomposed jamo split over TJ fragments, L+V+T+T2     -> 각 + U+11AF

output.txt is the NFC-composed form of every line (unicodedata NFC), i.e.
PageText.plainText() / PdfPage.extractText() after Hangul composition.
"""
import unicodedata
from pathlib import Path

HERE = Path(__file__).resolve().parent

LINES = [
    [0x1112, 0x1161, 0x11AB],
    [0x1100, 0x1161],
    [0xAC00, 0xD55C],
    [0x1161, 0x11AB, 0x1112],
    [0x1112, 0x1161, 0x11AB, 0x1100, 0x1173, 0x11AF],
    [0x1100, 0x1161, 0x11A8, 0x11A8],
    [0x1100, 0x1100, 0x1161],
    [0x1112, 0x1161, 0x11AB, 0x0020, 0x1100, 0x1161, 0x11A8],
    [0xAC00, 0x11A8],
    [0x0041, 0x1112, 0x1161, 0x11AB, 0x0042],
    [0xA960, 0xD7B0],
    [0x1100, 0x1161, 0x11A8, 0x11AF],  # shown via TJ fragments below
]

# Distinct codepoints -> sequential CIDs starting at 1.
cids = {}
for line in LINES:
    for cp in line:
        if cp not in cids:
            cids[cp] = len(cids) + 1


def hexcid(cp):
    return f"{cids[cp]:04X}"


content = bytearray()
y = 720
for i, line in enumerate(LINES):
    if i == len(LINES) - 1:
        # Jamo split across TJ fragments with tiny kern adjustments.
        frags = " ".join(f"(<{hexcid(cp)}>) 10" for cp in line)
        # PDF TJ operands are strings, not hex-in-parens; rebuild correctly:
        frags = " ".join(f"<{hexcid(cp)}> 10" for cp in line)
        content += f"BT /F1 20 Tf 72 {y} Td [{frags}] TJ ET\n".encode()
    else:
        codes = "".join(hexcid(cp) for cp in line)
        content += f"BT /F1 20 Tf 72 {y} Td <{codes}> Tj ET\n".encode()
    y -= 32

bfchar = "\n".join(
    f"<{cid:04X}> <{cp:04X}>" for cp, cid in sorted(cids.items(), key=lambda kv: kv[1])
)
widths = " ".join("1000" for _ in cids)
tounicode = (
    "/CIDInit /ProcSet findresource begin\n"
    "12 dict begin\n"
    "begincmap\n"
    "/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
    "/CMapName /Adobe-Identity-UCS def\n"
    "/CMapType 2 def\n"
    "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n"
    f"{len(cids)} beginbfchar\n{bfchar}\nendbfchar\n"
    "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n"
).encode()

objects = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
    b"/Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
    b"<< /Type /Font /Subtype /Type0 /BaseFont /SynthKR /Encoding /Identity-H "
    b"/DescendantFonts [6 0 R] /ToUnicode 7 0 R >>",
    b"<< /Length " + str(len(content)).encode() + b" >>\nstream\n" + bytes(content) + b"endstream",
    b"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /SynthKR "
    b"/CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> "
    b"/FontDescriptor 8 0 R /DW 1000 >>",
    b"<< /Length " + str(len(tounicode)).encode() + b" >>\nstream\n" + tounicode + b"endstream",
    b"<< /Type /FontDescriptor /FontName /SynthKR /Flags 4 "
    b"/FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 >>",
]

pdf = bytearray(b"%PDF-1.4\n")
offsets = []
for i, body in enumerate(objects, start=1):
    offsets.append(len(pdf))
    pdf += f"{i} 0 obj\n".encode() + body + b"\nendobj\n"
xref = len(pdf)
pdf += f"xref\n0 {len(objects) + 1}\n".encode()
pdf += b"0000000000 65535 f \n"
for off in offsets:
    pdf += f"{off:010d} 00000 n \n".encode()
pdf += (
    f"trailer\n<< /Size {len(objects) + 1} /Root 1 0 R >>\n"
    f"startxref\n{xref}\n%%EOF\n"
).encode()

(HERE / "input.pdf").write_bytes(bytes(pdf))

expected = "\n".join(
    unicodedata.normalize("NFC", "".join(chr(cp) for cp in line)) for line in LINES
)
(HERE / "output.txt").write_text(expected + "\n", encoding="utf-8")
print(f"wrote {HERE / 'input.pdf'} ({len(pdf)} bytes), {len(cids)} CIDs")
print(expected)
