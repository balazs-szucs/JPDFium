#!/usr/bin/env python3
"""Generate jp20 torture PDFs: PUA/broken ToUnicode + vertical/rotated CJK + Mongolian.

Stdlib + fontTools (subset only). Each PDF embeds a subset font (CID=GID,
CIDToGIDMap=/Identity) so the *only* variables are ToUnicode / Encoding /
text-matrix placement. Ground truth strings are printed as JSON manifest.
"""
import json, os, sys, zlib
from fontTools.ttLib import TTFont
from fontTools.subset import Subsetter, Options

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "repros")
ARIAL = "/System/Library/Fonts/Supplemental/Arial Unicode.ttf"
MONGO = "/System/Library/Fonts/Supplemental/NotoSansMongolian-Regular.ttf"

JP_H = "日本語のテキストです"
JP_LINE2 = "縦書きのテスト123"
LAT = "Hello World"
MONGO = "ᠮᠣᠩᠭᠣᠯᠪᠢᠴᠢᠭ"

def subset(src, chars):
    f = TTFont(src)
    opts = Options()
    opts.flavor = None
    opts.hinting = True
    opts.layout_features = ["vert", "vrt2", "locl"]
    ss = Subsetter(opts)
    ss.populate(text="".join(sorted(set(chars))) + " ")
    ss.subset(f)
    path = "/tmp/jp20-sub.ttf"
    f.save(path)
    return path, f

class Pdf:
    def __init__(self):
        self.objs = []
    def add(self, body: bytes) -> int:
        self.objs.append(body)
        return len(self.objs)
    def stream(self, data: bytes, extra: bytes = b"") -> int:
        return self.add(b"<< /Length %d %s>>\nstream\n" % (len(data), extra) + data + b"\nendstream")
    def build(self, root_id: int) -> bytes:
        out = bytearray(b"%PDF-1.5\n%\xe2\xe3\xcf\xd3\n")
        offs = []
        for i, body in enumerate(self.objs, 1):
            offs.append(len(out))
            out += b"%d 0 obj\n" % i + body + b"\nendobj\n"
        xref = len(out)
        out += b"xref\n0 %d\n" % (len(self.objs) + 1) + b"0000000000 65535 f \n"
        for o in offs:
            out += b"%010d 00000 n \n" % o
        out += b"trailer\n<< /Size %d /Root %d 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(self.objs) + 1, root_id, xref)
        return bytes(out)

def hexs(bs): return bs.hex().upper()
def cid_bytes(cid): return ("%04X" % cid).encode()

def build_pdf(fname, font_path, upem, cmap, hmtx, glyph_order, tounicode_mode, vertical_enc, content, fontname):
    """tounicode_mode: 'correct' | 'pua' | 'none' | 'partial'"""
    used = sorted({c for c in content["chars"]})
    uf = TTFont(font_path)
    def gid(ch):
        gname = cmap[ord(ch)]
        return glyph_order.index(gname)
    widths = {gid(c): round(hmtx[glyph_order[gid(c)]][0] * 1000 / upem) for c in used}
    pdf = Pdf()
    font_bytes = open(font_path, "rb").read()
    ff = pdf.stream(font_bytes, b"/Length1 %d" % len(font_bytes))
    fd = pdf.add(b"<< /Type /FontDescriptor /FontName /%s /Flags 4 /FontBBox [0 -200 1000 900] "
                 b"/Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 /FontFile2 %d 0 R >>" % (fontname.encode(), ff))
    cidinfo = b"<< /Registry (Adobe) /Ordering (Identity) /Supplement 0 >>"
    w_entries = b" ".join(b"%d [%d]" % (c, w) for c, w in sorted(widths.items()))
    w2_entries = b" ".join(b"%d [%d 0]" % (c, w) for c, w in sorted(widths.items()))
    cidfont = pdf.add(b"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /%s /CIDSystemInfo %s "
                      b"/FontDescriptor %d 0 R /DW 1000 /DW2 [0 -1000 0] /W [%s] /CIDToGIDMap /Identity >>"
                      % (fontname.encode(), cidinfo, fd, w_entries))
    tu_ref = b""
    if tounicode_mode != "none":
        lines = []
        chars_sorted = sorted(set(content["allchars"]), key=lambda c: gid(c))
        for i, ch in enumerate(chars_sorted):
            if tounicode_mode == "pua":
                target = 0xE001 + i
            elif tounicode_mode == "partial":
                if i < 2:
                    target = ord(ch)
                elif i == 2:
                    target = ord(chars_sorted[(i + 3) % len(chars_sorted)])
                else:
                    target = 0xE001 + i
            else:
                target = ord(ch)
            lines.append(b"<%s> <%04X>" % (cid_bytes(gid(ch)), target))
        cmap_txt = (b"/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
                    b"/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n"
                    b"/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n"
                    b"1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n"
                    + b"%d beginbfchar\n" % len(lines) + b"\n".join(lines) + b"\nendbfchar\n"
                    b"endcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n")
        tu = pdf.stream(cmap_txt)
        tu_ref = b" /ToUnicode %d 0 R" % tu
    enc = b"Identity-V" if vertical_enc else b"Identity-H"
    t0 = pdf.add(b"<< /Type /Font /Subtype /Type0 /BaseFont /%s /Encoding /%s /DescendantFonts [%d 0 R]%s >>"
                 % (fontname.encode(), enc, cidfont, tu_ref))
    register = str(t0).encode()
    cont = pdf.stream(content["stream"](gid))
    page = pdf.add(b"<< /Type /Page /Parent 0 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 %d 0 R >> >> "
                   b"/Contents %d 0 R >>" % (t0, cont))
    pages = pdf.add(b"<< /Type /Pages /Kids [%d 0 R] /Count 1 >>" % page)
    pdf.objs[page - 1] = pdf.objs[page - 1].replace(b"/Parent 0 0 R", b"/Parent %d 0 R" % pages)
    root = pdf.add(b"<< /Type /Catalog /Pages %d 0 R >>" % pages)
    data = zlib.compress(pdf.build(root))
    data = pdf.build(root)
    open(os.path.join(OUT, fname), "wb").write(data)
    return len(data)

def str_hex(gid, s):
    return b"".join(cid_bytes(gid(c)) for c in s)

def main():
    os.makedirs(OUT, exist_ok=True)
    manifest = {}

    all_jp = set(JP_H + JP_LINE2 + LAT + "、。" )
    jp_path, jf = subset(ARIAL, "".join(all_jp))
    jcmap = jf.getBestCmap(); jhmtx = jf["hmtx"].metrics; jorder = jf.getGlyphOrder(); jupem = jf["head"].unitsPerEm

    def h_line(s, x=72, y=720, size=24):
        return b"BT /F1 %d Tf %d %d Td <%s> Tj ET\n" % (size, x, y, b"")

    def mk_stream(ops):
        def f(gid):
            out = b""
            for op in ops:
                out += op(gid) if callable(op) else op
            return out
        return f

    def glyph_col(x, ytop, s, size=24, step=26):
        ops = []
        for i, ch in enumerate(s):
            y = ytop - i * step
            ops.append(lambda gid, ch=ch, x=x, y=y, size=size:
                       b"BT /F1 %d Tf %d %d Td <%s> Tj ET\n" % (size, x, y, cid_bytes(gid(ch))))
        return ops

    cases = []

    cases.append(("jp20-control-h.pdf", "correct", False,
                  mk_stream([lambda gid: b"BT /F1 24 Tf 72 720 Td <" + str_hex(gid, JP_H) + b"> Tj ET\n",
                             lambda gid: b"BT /F1 24 Tf 72 680 Td <" + str_hex(gid, LAT) + b"> Tj ET\n"]),
                  JP_H + LAT, JP_H + "\n" + LAT))
    cases.append(("jp20-pua-tounicode.pdf", "pua", False,
                  mk_stream([lambda gid: b"BT /F1 24 Tf 72 720 Td <" + str_hex(gid, JP_H) + b"> Tj ET\n"]),
                  JP_H, JP_H))
    cases.append(("jp20-no-tounicode.pdf", "none", False,
                  mk_stream([lambda gid: b"BT /F1 24 Tf 72 720 Td <" + str_hex(gid, JP_H) + b"> Tj ET\n"]),
                  JP_H, JP_H))
    cases.append(("jp20-partial-tounicode.pdf", "partial", False,
                  mk_stream([lambda gid: b"BT /F1 24 Tf 72 720 Td <" + str_hex(gid, JP_H) + b"> Tj ET\n"]),
                  JP_H, JP_H))
    col1, col2 = JP_LINE2[:5], JP_LINE2[5:]
    cases.append(("jp20-vertical-h.pdf", "correct", False,
                  mk_stream(glyph_col(480, 720, col1) + glyph_col(440, 720, col2)),
                  JP_LINE2, col1 + col2))
    cases.append(("jp20-vertical-v.pdf", "correct", True,
                  mk_stream(glyph_col(480, 720, col1) + glyph_col(440, 720, col2)),
                  JP_LINE2, col1 + col2))
    cases.append(("jp20-rotated-cjk.pdf", "correct", False,
                  mk_stream([lambda gid: b"q 0 1 -1 0 200 150 cm BT /F1 24 Tf 0 0 Td <" + str_hex(gid, JP_H) + b"> Tj ET Q\n"]),
                  JP_H, JP_H))

    for fname, mode, venc, streamf, allchars, expected in cases:
        content = {"chars": allchars, "allchars": allchars, "stream": streamf}
        n = build_pdf(fname, jp_path, jupem, jcmap, jhmtx, jorder, mode, venc, content, "JP20Test-" + mode + ("V" if venc else "H"))
        manifest[fname] = {"expected": expected.replace("\n", "\\n"), "mode": mode, "verticalEnc": venc, "bytes": n}
        print(fname, n, repr(expected))

    m_path, mf = subset("/System/Library/Fonts/Supplemental/NotoSansMongolian-Regular.ttf", MONGO)
    mcmap = mf.getBestCmap(); mhmtx = mf["hmtx"].metrics; morder = mf.getGlyphOrder(); mupem = mf["head"].unitsPerEm
    mops = []
    for i, ch in enumerate(MONGO):
        y = 720 - i * 26
        mops.append(lambda gid, ch=ch, y=y: b"BT /F1 24 Tf 300 %d Td <%s> Tj ET\n" % (y, cid_bytes(gid(ch))))
    content = {"chars": MONGO, "allchars": MONGO, "stream": mk_stream(mops)}
    n = build_pdf("jp20-mongolian-v.pdf", m_path, mupem, mcmap, mhmtx, morder, "correct", True, content, "JP20Mongo")
    manifest["jp20-mongolian-v.pdf"] = {"expected": MONGO, "mode": "correct", "verticalEnc": True, "bytes": n}
    print("jp20-mongolian-v.pdf", n, repr(MONGO))

    json.dump(manifest, open(os.path.join(OUT, "..", "manifest.json"), "w"), ensure_ascii=False, indent=1)
    print(json.dumps(manifest, ensure_ascii=False))

if __name__ == "__main__":
    main()
