#!/usr/bin/env python3
"""Scaling fixture: N letter pages, deterministic text + vector art.

Used to measure peak memory of combined-image / multi-page-TIFF
rendering (list-retaining vs one-page-at-a-time) at page counts where
retaining every rendered page costs hundreds of MB.

Usage: gen_fixture.py <pages> <out.pdf>
"""
import sys

def build(n_pages, out):
    objs = []

    def add(body: bytes) -> int:
        objs.append(body)
        return len(objs)

    catalog_id = add(b"")
    pages_id = add(b"")
    helv = add(b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>")
    page_ids = []
    for i in range(n_pages):
        lines = [f"BT /Helv 20 Tf 72 720 Td (Scale page {i+1:04d}) Tj ET"]
        for r in range(12):
            x = 72 + (r * 37) % 400
            y = 120 + r * 38
            lines.append(f"{0.1 + 0.07 * r:.2f} {0.85 - 0.06 * r:.2f} 0.3 rg {x} {y} 180 24 re f")
        for c in range(40):
            lines.append(f"0.2 0.2 0.55 RG 1 w {72 + c * 12} 60 m {72 + c * 12} 92 l S")
        content = ("\n".join(lines) + "\n").encode()
        stream = add(b"<< /Length %d >>\nstream\n" % len(content) + content + b"endstream")
        page = add(f"<< /Type /Page /Parent {pages_id} 0 R /MediaBox [0 0 612 792] "
                   f"/Resources << /Font << /Helv {helv} 0 R >> /ProcSet [/PDF /Text] >> "
                   f"/Contents {stream} 0 R >>".encode())
        page_ids.append(page)

    objs[catalog_id - 1] = f"<< /Type /Catalog /Pages {pages_id} 0 R >>".encode()
    kids = " ".join(f"{p} 0 R" for p in page_ids)
    objs[pages_id - 1] = f"<< /Type /Pages /Kids [{kids}] /Count {n_pages} >>".encode()

    buf = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for idx, body in enumerate(objs, start=1):
        offsets.append(len(buf))
        buf += f"{idx} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(buf)
    n = len(objs) + 1
    buf += f"xref\n0 {n}\n".encode()
    buf += b"0000000000 65535 f \n"
    for off in offsets:
        buf += f"{off:010d} 00000 n \n".encode()
    buf += f"trailer\n<< /Size {n} /Root {catalog_id} 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    with open(out, "wb") as fh:
        fh.write(buf)

if __name__ == "__main__":
    build(int(sys.argv[1]), sys.argv[2])
    print(f"wrote {sys.argv[2]}")
