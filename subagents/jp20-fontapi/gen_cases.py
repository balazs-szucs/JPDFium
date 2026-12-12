#!/usr/bin/env python3
"""Hand-build crafted font PDFs (stdlib only). Deterministic, no xref library."""
import zlib, pathlib

OUT = pathlib.Path(__file__).parent / "cases"
OUT.mkdir(parents=True, exist_ok=True)
ARIAL = pathlib.Path("/System/Library/Fonts/Supplemental/Arial.ttf").read_bytes()

def stream(data: bytes, extra=b""):
    return b"<< /Length " + str(len(data)).encode() + b" " + extra + b" >>\nstream\n" + data + b"\nendstream"

def build(name, objs):
    """objs: list of bytes, index+1 = obj num. Root assumed obj 1."""
    out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offs = []
    for i, body in enumerate(objs, 1):
        offs.append(len(out))
        out += f"{i} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objs)+1}\n0000000000 65535 f \n".encode()
    for o in offs:
        out += f"{o:010d} 00000 n \n".encode()
    out += f"trailer\n<< /Size {len(objs)+1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    (OUT / name).write_bytes(bytes(out))
    print(name, len(out))

def content_stream(ops: bytes):
    data = b"BT " + ops + b"\nET\n"
    return b"<< /Length " + str(len(data)).encode() + b" >>\nstream\n" + data + b"endstream"

objs = [
    b"<< /Type /Catalog /Pages 2 0 R /AcroForm 11 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R /F2 6 0 R /F3 7 0 R /F4 8 0 R /F5 9 0 R >> >> >>",
    content_stream(b"/F1 24 Tf 72 720 Td (Hello Helvetica) Tj"),
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Times-Roman /Encoding /WinAnsiEncoding >>",
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier /Encoding /WinAnsiEncoding >>",
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Symbol /Encoding /WinAnsiEncoding >>",
    b"<< /Type /Font /Subtype /Type1 /BaseFont /ZapfDingbats /Encoding /WinAnsiEncoding >>",
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Courier-Bold /Encoding /WinAnsiEncoding >>",
    b"<< /Fields [] /DR << /Font << /Fdr 10 0 R >> >> /DA (/Fdr 12 Tf) >>",
]
ops = b"/F1 24 Tf 72 720 Td (Hello Helvetica) Tj\n/F2 24 Tf 0 -40 Td (Times drawn) Tj"
objs[3] = content_stream(ops)
build("std14.pdf", objs)

ops = b"/F1 24 Tf 72 720 Td (Embedded Arial) Tj"
objs = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
    content_stream(ops),
    b"<< /Type /Font /Subtype /TrueType /BaseFont /ABCDEF+ArialMT /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 126 /Widths [" + b" ".join([b"600"]*95) + b"] /FontDescriptor 6 0 R >>",
    b"<< /Type /FontDescriptor /FontName /ABCDEF+ArialMT /Flags 33 /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 /FontFile2 7 0 R >>",
    stream(ARIAL),
]
build("embedded-tt.pdf", objs)

objs[6] = stream(b"NOTAFONT12")
build("bogus-embedded.pdf", objs)

objs[6] = b"<< /Length 0 >>\nstream\n\nendstream"
build("empty-program.pdf", objs)

ops1 = b"/F1 24 Tf 72 720 Td (Page one plain) Tj"
ops2 = b"/F1 24 Tf 72 720 Td (Page two embedded) Tj"
objs = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R 4 0 R] /Count 2 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 5 0 R /Resources << /Font << /F1 7 0 R >> >> >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 6 0 R /Resources << /Font << /F1 8 0 R >> >> >>",
    b"<< /Length " + str(len(ops1)).encode() + b" >>\nstream\nBT " + ops1 + b"\nET\nendstream",
    b"<< /Length " + str(len(ops2)).encode() + b" >>\nstream\nBT " + ops2 + b"\nET\nendstream",
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
    b"<< /Type /Font /Subtype /TrueType /BaseFont /Helvetica /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 126 /Widths [" + b" ".join([b"600"]*95) + b"] /FontDescriptor 9 0 R >>",
    b"<< /Type /FontDescriptor /FontName /Helvetica /Flags 32 /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 /FontFile2 10 0 R >>",
    stream(ARIAL),
]
build("same-name.pdf", objs)

touni = b"/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n/CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def\n/CMapName /Adobe-Identity-UCS def\n/CMapType 2 def\n1 begincodespacerange\n<0000> <FFFF>\nendcodespacerange\n2 beginbfchar\n<0001> <0041>\n<0002> <0042>\nendbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend"
ops = b"/F1 24 Tf 72 720 Td <00010002> Tj"
objs = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
    content_stream(ops),
    b"<< /Type /Font /Subtype /Type0 /BaseFont /ABCDEF+FakeCID /Encoding /Identity-H /DescendantFonts [6 0 R] /ToUnicode 7 0 R >>",
    b"<< /Type /Font /Subtype /CIDFontType2 /BaseFont /ABCDEF+FakeCID /CIDSystemInfo << /Registry (Adobe) /Ordering (Identity) /Supplement 0 >> /FontDescriptor 8 0 R /DW 1000 /CIDToGIDMap /Identity >>",
    stream(touni),
    b"<< /Type /FontDescriptor /FontName /ABCDEF+FakeCID /Flags 4 /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 >>",
]
build("type0-nonemb.pdf", objs)

objs[7] = b"<< /Type /FontDescriptor /FontName /ABCDEF+FakeCID /Flags 4 /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 /FontFile2 9 0 R >>"
objs.append(stream(ARIAL))
build("type0-emb.pdf", objs)

names = [b"Symbola", b"HelveticaNeue-Bold", b"MyCourierNew", b"ABCDEF+Helvetica", b"Times", b"ArialMT", b"ZapfDingbatsXYZ"]
font_objs = []
res = b""
for i, nm in enumerate(names):
    font_objs.append(b"<< /Type /Font /Subtype /Type1 /BaseFont /" + nm + b" /Encoding /WinAnsiEncoding >>")
    res += b"/L" + str(i).encode() + b" " + str(6+i).encode() + b" 0 R "
ops = b"/F1 24 Tf 72 720 Td (Lookalikes page) Tj"
objs = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R " + res + b">> >> >>",
    content_stream(ops),
    b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
] + font_objs
build("lookalikes.pdf", objs)

ops = b"/F1 24 Tf 72 720 Td (Unknown family text) Tj"
objs = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
    content_stream(ops),
    b"<< /Type /Font /Subtype /TrueType /BaseFont /NoSuchFamilyXYZ /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 126 /Widths [" + b" ".join([b"600"]*95) + b"] >>",
]
build("missing.pdf", objs)

ops = b"/F1 24 Tf 72 720 Td (Flags no program) Tj"
objs = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
    content_stream(ops),
    b"<< /Type /Font /Subtype /TrueType /BaseFont /ABCDEF+ArialMT /Encoding /WinAnsiEncoding /FirstChar 32 /LastChar 126 /Widths [" + b" ".join([b"600"]*95) + b"] /FontDescriptor 6 0 R >>",
    b"<< /Type /FontDescriptor /FontName /ABCDEF+ArialMT /Flags 33 /FontBBox [0 -200 1000 900] /Ascent 800 /Descent -200 /CapHeight 700 /StemV 80 >>",
]
build("flags-noprogram.pdf", objs)
print("done")
