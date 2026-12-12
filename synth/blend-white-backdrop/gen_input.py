#!/usr/bin/env python3
"""Blend-mode-over-empty-page fixture: page group backdrop is transparent.

Page 1 (200x200pt, cells A(50,150) B(150,150) C(50,50) D(150,50) PDF coords):
  A Screen green over empty          -> green   (0,255,0)
  B Screen green over red square     -> yellow  (255,255,0)
  C Difference green over empty      -> green   (0,255,0)
  D Overlay blue over empty          -> blue    (0,0,255)
Page 2:
  A Multiply green over empty        -> green
  B Lighten blue over empty            -> blue
  C SoftLight green over empty       -> green
  D ColorDodge yellow over empty     -> yellow
Opaque rendering must composite the finished page over white AFTER rendering;
filling the bitmap white first blends against white (A/D white, B white, C magenta).
Oracle: MuPDF (`mutool draw -r 72`) cells; see README.md.
"""
import zlib, pathlib
OUT = pathlib.Path(__file__).parent
def stream(extra, data): return b"<< /Length %d %s >>\nstream\n%s\nendstream" % (len(data), extra, data)
def fstream(data): return stream(b"/Filter /FlateDecode", zlib.compress(data))
def build(objs):
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n"); offs=[0]
    for i,body in enumerate(objs,1):
        offs.append(len(out)); out += b"%d 0 obj\n%s\nendobj\n"%(i,body)
    xp=len(out); n=len(objs)+1
    out += b"xref\n0 %d\n0000000000 65535 f \n"%n
    for i in range(1,n): out += b"%010d 00000 n \n"%offs[i]
    out += b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n"%(n,xp)
    return bytes(out)

GS = b"<< /Type /ExtGState /BM /%s >>"
def gs_obj(mode): return GS % mode
modes = {b"GSscreen": b"Screen", b"GSDiff": b"Difference", b"GSover": b"Overlay",
         b"GSmult": b"Multiply", b"GSlight": b"Lighten", b"GSsoft": b"SoftLight", b"GSdodge": b"ColorDodge"}
# objs: 1 cat, 2 pages, 3 page1, 4 content1, 5 page2, 6 content2, 7 ExtGState dict-obj? Use single ExtGState resource dict inline in page Resources with entries referencing per-mode dicts 8..
gs_entries = b" ".join(b"/%s %d 0 R" % (k, 8+i) for i,k in enumerate(modes))
res = b"<< /ExtGState << %s >> >>" % gs_entries
c1 = b"""
/GSscreen gs 0 1 0 rg 20 120 60 60 re f
1 0 0 rg 120 120 60 60 re f
/GSscreen gs 0 1 0 rg 120 120 60 60 re f
/GSDiff gs 0 1 0 rg 20 20 60 60 re f
/GSover gs 0 0 1 rg 120 20 60 60 re f
"""
c2 = b"""
/GSmult gs 0 1 0 rg 20 120 60 60 re f
/GSlight gs 0 0 1 rg 120 120 60 60 re f
/GSsoft gs 0 1 0 rg 20 20 60 60 re f
/GSdodge gs 1 1 0 rg 120 20 60 60 re f
"""
objs = [
    b"<< /Type /Catalog /Pages 2 0 R >>",
    b"<< /Type /Pages /Kids [3 0 R 5 0 R] /Count 2 >>",
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 4 0 R /Resources %s >>" % res,
    fstream(c1),
    b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 200 200] /Contents 6 0 R /Resources %s >>" % res,
    fstream(c2),
]
for mode in modes.values():
    objs.append(gs_obj(mode))
(OUT/"input.pdf").write_bytes(build(objs))
print("wrote", OUT/"input.pdf")
