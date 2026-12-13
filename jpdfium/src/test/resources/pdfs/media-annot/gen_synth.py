#!/usr/bin/env python3
"""Synth PDFs with RichMedia/Sound/Movie annotations (+ Text control).

Stdlib only. Each annot dict is minimal-but-spec-shaped; variants:
 - richmedia-full.pdf : RichMedia with /RichMediaContent + /RichMediaSettings
 - sound-full.pdf     : Sound with /Sound stream dict
 - movie-full.pdf     : Movie with /Movie dict
 - all-media.pdf      : Text + Sound + Movie + RichMedia on one page
 - media-minimal.pdf  : bare subtype+Rect+Contents only (missing subtype dicts)
 - media-norect.pdf   : same, no /Rect
 - media-badrect.pdf  : /Rect is a name, not array
"""
import os, sys

OUT = sys.argv[1] if len(sys.argv) > 1 else "."
os.makedirs(OUT, exist_ok=True)

def pdf(objs):
    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = []
    for i, body in enumerate(objs, start=1):
        offsets.append(len(out))
        out += f"{i} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    n = len(objs) + 1
    out += f"xref\n0 {n}\n".encode()
    out += b"0000000000 65535 f \n"
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += f"trailer\n<< /Size {n} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    return bytes(out)

def page_pdf(annots):
    # objs: 1 catalog, 2 pages, 3 page, 4.. annots, last content
    n_ann = len(annots)
    annot_refs = " ".join(f"{4+i} 0 R" for i in range(n_ann))
    content_num = 4 + n_ann
    objs = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents {content_num} 0 R /Resources << >> /Annots [{annot_refs}] >>".encode(),
    ]
    objs += annots
    stream = b"BT /F1 12 Tf 72 720 Td (probe) Tj ET"
    objs.append(b"<< /Length %d >>\nstream\n%s\nendstream" % (len(stream), stream))
    return pdf(objs)

def annot(subtype, extra=b"", rect=b"[72 700 200 740]", contents=b"probe-contents"):
    r = f" /Rect {rect.decode()}".encode() if rect else b""
    return (b"<< /Type /Annot /Subtype /" + subtype + r +
            b" /Contents (" + contents + b") /F 4" + extra + b" >>")

SOUND_EXTRA = b" /Sound << /S /B /E (snd) /Bits 8 /Rate 8000 /C 1 /B 1 >>"
MOVIE_EXTRA = b" /Movie << /F (movie.mov) /S /M /A << /D << /X 72 >> >> >>"
RICH_EXTRA = (b" /Activation << /A << /S /JavaScript /JS (app.alert()) >> >>"
              b" /RichMediaContent << /Assets << >> /Configurations [] >>"
              b" /RichMediaSettings << /AS << >> >>")

files = {
    "richmedia-full.pdf": page_pdf([annot(b"RichMedia", RICH_EXTRA)]),
    "sound-full.pdf": page_pdf([annot(b"Sound", SOUND_EXTRA)]),
    "movie-full.pdf": page_pdf([annot(b"Movie", MOVIE_EXTRA)]),
    "all-media.pdf": page_pdf([
        annot(b"Text", b"", contents=b"control-text"),
        annot(b"Sound", SOUND_EXTRA, contents=b"sound-note"),
        annot(b"Movie", MOVIE_EXTRA, contents=b"movie-note"),
        annot(b"RichMedia", RICH_EXTRA, contents=b"richmedia-note"),
    ]),
    "media-minimal.pdf": page_pdf([
        annot(b"Sound", contents=b"sound-bare"),
        annot(b"Movie", contents=b"movie-bare"),
        annot(b"RichMedia", contents=b"rich-bare"),
    ]),
    "media-norect.pdf": page_pdf([
        annot(b"Sound", rect=None),
        annot(b"Movie", rect=None),
        annot(b"RichMedia", rect=None),
    ]),
    "media-badrect.pdf": page_pdf([
        annot(b"Sound", rect=b"/Bogus"),
    ]),
}
for name, data in files.items():
    p = os.path.join(OUT, name)
    with open(p, "wb") as f:
        f.write(data)
    print(p, len(data))
