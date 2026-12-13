#!/usr/bin/env python3
"""Generate input.pdf: one 400x400 page, eight /Stamp annotations.

Seven are AP-less (no /AP stream), carrying only /Name and /C as viewers
that synthesise stamp artwork expect:
  [50 300 250 350]  /Name/Approved     /C[1 0 0]
  [50 210 250 260]  /Name/Draft        /C[0 0 1]
  [50 120 250 170]  /Name/Received     (no /C)
  [50  30 250  80]  (no /Name)         /C[0 0.6 0]
  [280 210 380 260] /Name/Confidential /C[0.5]
  [280 120 380 170] /Name/TopSecret    /C[0 1 1 0]
  [280  30 380  80] /Name/Expired      /C[0 0 0] /CA 0.5
The eighth ([280 300 380 350], /Name/Final) has a real /AP form (a green
border) as a control: synthesis must leave it untouched.

Usage: python3 gen_fixture.py [output.pdf]   (default: input.pdf beside this file)
"""
import sys
from pathlib import Path

objs = []


def obj(n, body):
    assert len(objs) == n - 1, (n, len(objs))
    objs.append(body if isinstance(body, bytes) else body.encode())


def stream(dict_extra, data):
    return ("<<" + dict_extra + f"/Length {len(data.encode())}>>\nstream\n" + data + "\nendstream").encode()


obj(1, "<< /Type/Catalog /Pages 2 0 R >>")
obj(2, "<< /Type/Pages /Kids[3 0 R] /Count 1 >>")
annots = [5, 6, 7, 8, 9, 11, 12, 13]
obj(3, "<< /Type/Page /Parent 2 0 R /MediaBox[0 0 400 400] /Resources<<>> /Contents 4 0 R /Annots["
       + " ".join(f"{a} 0 R" for a in annots) + "] >>")
obj(4, stream("", ""))
obj(5, "<< /Type/Annot /Subtype/Stamp /Rect[50 300 250 350] /F 4 /Name/Approved /C[1 0 0] >>")
obj(6, "<< /Type/Annot /Subtype/Stamp /Rect[50 210 250 260] /F 4 /Name/Draft /C[0 0 1] >>")
obj(7, "<< /Type/Annot /Subtype/Stamp /Rect[50 120 250 170] /F 4 /Name/Received >>")
obj(8, "<< /Type/Annot /Subtype/Stamp /Rect[50 30 250 80] /F 4 /C[0 0.6 0] >>")
obj(9, "<< /Type/Annot /Subtype/Stamp /Rect[280 300 380 350] /F 4 /Name/Final /C[0 0.6 0] /AP<</N 10 0 R>> >>")
obj(10, stream("/Type/XObject /Subtype/Form /BBox[0 0 200 50] /Resources<<>>",
               "0 0.6 0 RG 3 w 2 2 196 46 re S"))
obj(11, "<< /Type/Annot /Subtype/Stamp /Rect[280 210 380 260] /F 4 /Name/Confidential /C[0.5] >>")
obj(12, "<< /Type/Annot /Subtype/Stamp /Rect[280 120 380 170] /F 4 /Name/TopSecret /C[0 1 1 0] >>")
obj(13, "<< /Type/Annot /Subtype/Stamp /Rect[280 30 380 80] /F 4 /Name/Expired /C[0 0 0] /CA 0.5 >>")

out = bytearray(b"%PDF-1.7\n")
off = [0]
for i, body in enumerate(objs, 1):
    off.append(len(out))
    out += f"{i} 0 obj\n".encode() + body + b"\nendobj\n"
xref = len(out)
out += f"xref\n0 {len(objs) + 1}\n0000000000 65535 f \n".encode()
for o in off[1:]:
    out += f"{o:010d} 00000 n \n".encode()
out += f"trailer\n<< /Size {len(objs) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()

target = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).with_name("input.pdf")
target.write_bytes(out)
print("wrote", target, len(out))
