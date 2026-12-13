#!/usr/bin/env python3
"""Generate the Korean eojeol synth fixtures in this directory.

Each case is a trio: <name>.pdf + <name>.expected.txt (the text
PdfTextExtractor must produce). The PDFs embed a glyph-subset of Droid Sans
Fallback Full (Apache-2.0, vendored at
jpdfium-fonts/src/main/resources/fonts/DroidSansFallbackFull.ttf.xz) as a
CIDFontType2 with Identity-H encoding and a ToUnicode map, so position,
TJ adjustments, and spacing are controlled exactly.

Cases:
  explicit-spaces.pdf - drawn space glyphs inside single Tj strings.
  justified-tj.pdf    - TJ arrays: syllables stretched inside an eojeol,
                        larger TJ adjustments around the space glyph.
  justified-runs.pdf  - one Tj run per syllable (Tm-positioned): stretched
                        inter-syllable gaps, wider eojeol boundaries.

Requires: python3 with fontTools. Run from anywhere:
  python3 generate_eojeol_synth.py
"""
import io
import lzma
import os
import zlib
from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[5]  # jpdfium/src/test/resources/synth/eojeol -> repo root
FONT_XZ = ROOT / "jpdfium-fonts/src/main/resources/fonts/DroidSansFallbackFull.ttf.xz"
FS = 12.0

CASES = {
    "explicit-spaces": [
        "나는 한국어를 공부한다",
        "서울대학교 도서관",
        "나는 PDF 파일을 읽는다",
    ],
    "justified-tj": ["나는 한국어를 공부한다"] * 2,
    "justified-runs": ["나는 한국어를 공부한다", "나는 PDF 파일을 읽는다"],
}
ALL_CHARS = set("".join("".join(lines) for lines in CASES.values())) | {" "}

_raw = lzma.open(FONT_XZ, "rb").read()
_src = TTFont(io.BytesIO(_raw))
UPM = _src["head"].unitsPerEm


def subset_bytes(chars):
    opts = subset.Options()
    opts.retain_gids = True
    opts.flavor = None
    opts.name_IDs = []
    opts.with_zopfli = False
    ss = subset.Subsetter(options=opts)
    f = TTFont(io.BytesIO(_raw))
    ss.populate(text="".join(sorted(set(chars))))
    ss.subset(f)
    buf = io.BytesIO()
    f.save(buf)
    return buf.getvalue()


FONT_BYTES = subset_bytes(ALL_CHARS)
FONT = TTFont(io.BytesIO(FONT_BYTES))
CMAP = FONT.getBestCmap()


def gid(ch):
    return FONT.getGlyphID(CMAP[ord(ch)])


def adv1000(ch):
    return round(FONT["hmtx"][CMAP[ord(ch)]][0] * 1000 / UPM)


def adv_pt(ch):
    return FONT["hmtx"][CMAP[ord(ch)]][0] / UPM * FS


def text_width(s):
    return sum(adv_pt(c) for c in s)


def hexstr(s):
    return "<" + "".join(f"{gid(c):04X}" for c in s) + ">"


def build_pdf(content_lines, path):
    touni = (
        "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
        "/CIDSystemInfo\n<< /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
        "/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
        "1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n"
    )
    entries = sorted(ALL_CHARS)
    for i in range(0, len(entries), 100):
        chunk = entries[i : i + 100]
        touni += f"{len(chunk)} beginbfchar\n"
        for c in chunk:
            touni += f"<{gid(c):04X}> <{ord(c):04X}>\n"
        touni += "endbfchar\n"
    touni += "endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n"

    objs = {}
    objs[1] = b"<< /Type /Catalog /Pages 2 0 R >>"
    objs[2] = b"<< /Type /Pages /Kids [8 0 R] /Count 1 >>"
    objs[3] = (
        b"<< /Type /Font /Subtype /Type0 /BaseFont /FD668Hangul "
        b"/Encoding /Identity-H /DescendantFonts [4 0 R] /ToUnicode 6 0 R >>"
    )
    w = " ".join(f"{gid(c)} [{adv1000(c)}]" for c in sorted(ALL_CHARS))
    objs[4] = (
        "<< /Type /Font /Subtype /CIDFontType2 /BaseFont /FD668Hangul "
        "/CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> "
        f"/FontDescriptor 5 0 R /DW 1000 /W [{w}] /CIDToGIDMap /Identity >>"
    ).encode()
    objs[5] = (
        b"<< /Type /FontDescriptor /FontName /FD668Hangul /Flags 4 "
        b"/FontBBox [0 -200 1000 900] /Ascent 880 /Descent -200 /CapHeight 700 "
        b"/StemV 80 /FontFile2 7 0 R >>"
    )
    tb = touni.encode("latin-1")
    objs[6] = b"<< /Length " + str(len(tb)).encode() + b" >>\nstream\n" + tb + b"\nendstream"
    comp = zlib.compress(FONT_BYTES)
    objs[7] = (
        b"<< /Length " + str(len(comp)).encode()
        + b" /Length1 " + str(len(FONT_BYTES)).encode()
        + b" /Filter /FlateDecode >>\nstream\n" + comp + b"\nendstream"
    )
    content = "\n".join(content_lines).encode("latin-1")
    ccomp = zlib.compress(content)
    objs[9] = (
        b"<< /Length " + str(len(ccomp)).encode()
        + b" /Filter /FlateDecode >>\nstream\n" + ccomp + b"\nendstream"
    )
    objs[8] = (
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 9 0 R "
        b"/Resources << /Font << /F1 3 0 R >> >> >>"
    )

    out = io.BytesIO()
    out.write(b"%PDF-1.5\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for i in sorted(objs):
        offsets[i] = out.tell()
        out.write(f"{i} 0 obj\n".encode())
        out.write(objs[i])
        out.write(b"\nendobj\n")
    xref = out.tell()
    maxid = max(objs)
    out.write(f"xref\n0 {maxid + 1}\n".encode())
    out.write(b"0000000000 65535 f \n")
    for i in range(1, maxid + 1):
        out.write(f"{offsets[i]:010d} 00000 n \n".encode())
    out.write(
        f"trailer\n<< /Size {maxid + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    )
    Path(path).write_bytes(out.getvalue())
    print("wrote", path, len(out.getvalue()))


def tjnum(gap_pt):
    return int(round(-gap_pt / FS * 1000))


def justified_tj_content():
    lines = CASES["justified-tj"]
    ops = []
    y = 700
    for line in lines:
        intra = 2.5 if y == 700 else 2.0
        pieces = []
        for ei, eojeol in enumerate(line.split(" ")):
            if ei:
                pieces += [tjnum(intra), " ", tjnum(intra)]
            for si, syl in enumerate(eojeol):
                if si:
                    pieces.append(tjnum(intra))
                pieces.append(syl)
        arr = " ".join(hexstr(p) if isinstance(p, str) else str(p) for p in pieces)
        ops.append(f"BT /F1 {FS} Tf 1 0 0 1 72 {y} Tm [{arr}] TJ ET")
        y -= 40
    return ops


def runs_content():
    # line 1: syllable runs stretched by 2.5pt, eojeol boundary = stretch + space
    # line 2: justified Hangul syllable runs around a tight Latin token
    ops = ["BT /F1 12.0 Tf 1 0 0 1 0 0 Tm"]
    y = 700
    for line in CASES["justified-runs"]:
        x = 72.0
        for tok in line.split(" "):
            if tok.isascii():
                ops.append(f"1 0 0 1 {x:.2f} {y:.2f} Tm {hexstr(tok)} Tj")
                x += text_width(tok)
            else:
                for syl in tok:
                    ops.append(f"1 0 0 1 {x:.2f} {y:.2f} Tm {hexstr(syl)} Tj")
                    x += adv_pt(syl) + 2.5
                x -= 2.5
            x += adv_pt(" ") + 2.5
        y -= 40
    ops.append("ET")
    return ops


def explicit_content():
    ops = []
    y = 700
    for line in CASES["explicit-spaces"]:
        ops.append(f"BT /F1 {FS} Tf 1 0 0 1 72 {y} Tm {hexstr(line)} Tj ET")
        y -= 40
    return ops


def main():
    build_pdf(explicit_content(), HERE / "explicit-spaces.pdf")
    build_pdf(justified_tj_content(), HERE / "justified-tj.pdf")
    build_pdf(runs_content(), HERE / "justified-runs.pdf")
    for name, lines in CASES.items():
        (HERE / f"{name}.expected.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
        print("wrote", f"{name}.expected.txt")


if __name__ == "__main__":
    main()
