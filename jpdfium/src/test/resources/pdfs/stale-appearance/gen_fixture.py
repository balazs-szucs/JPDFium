#!/usr/bin/env python3
"""Generate the stale-widget-appearance fixture (upstream #7863 analog).

One page, /NeedAppearances true, with:
- a Tx field whose /V is "CHARLIE DELTA ECHO" but whose stored /AP draws only "CHAR"
- a Btn (checkbox) field /V /Off whose stored Off appearance draws "STALEOFF"
- /PageLabels r then D prefix A-
- a Text annotation and a reply (/IRT + /RT /R)
Stdlib only. Usage: python3 gen_fixture.py [output.pdf]
"""
import sys

objs = []  # index+1 = object number


def add(body):
    objs.append(body)
    return len(objs)


def stream(dict_extra, data):
    b = data.encode("latin-1")
    return ("<<%s/Length %d>>stream\n" % (dict_extra, len(b))).encode("latin-1") + b + b"\nendstream"


FONT = add("<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>")
PAGES = add("")  # placeholder, filled below once PAGE exists
PAGE = add("")  # placeholder
CONTENTS = add(stream("", "BT /F1 24 Tf 72 760 Td (Stale appearance fixture) Tj ET"))
TXAP = add(stream(
    "/Type/XObject/Subtype/Form/BBox[0 0 160 30]/Resources<</Font<</Helv %d 0 R>>>>" % FONT,
    "BT /Helv 12 Tf 0 g 2 20 Td (CHAR) Tj ET"))
TX = add("<</Type/Annot/Subtype/Widget/FT/Tx/T(name)/V(CHARLIE DELTA ECHO)"
         "/DA(/Helv 12 Tf 0 g)/Rect[72 700 232 730]/F 4/AP<</N %d 0 R>>>>" % TXAP)
YESAP = add(stream(
    "/Type/XObject/Subtype/Form/BBox[0 0 20 20]/Resources<</Font<</Helv %d 0 R>>>>" % FONT,
    "BT /Helv 8 Tf 0 g 1 5 Td (STALEON) Tj ET"))
OFFAP = add(stream(
    "/Type/XObject/Subtype/Form/BBox[0 0 20 20]/Resources<</Font<</Helv %d 0 R>>>>" % FONT,
    "BT /Helv 8 Tf 0 g 1 5 Td (STALEOFF) Tj ET"))
BTN = add("<</Type/Annot/Subtype/Widget/FT/Btn/T(agree)/V/Off/AS/Off/Rect[72 650 92 670]/F 4"
          "/AP<</N<</Yes %d 0 R/Off %d 0 R>>>>>>" % (YESAP, OFFAP))
NOTE = add("<</Type/Annot/Subtype/Text/Contents(Parent note)/Rect[300 700 320 720]/F 4>>")
REPLY = add("<</Type/Annot/Subtype/Text/Contents(Reply text)/IRT %d 0 R/RT/R"
            "/Rect[330 700 350 720]/F 4>>" % NOTE)

objs[PAGES - 1] = "<</Type/Pages/Kids[%d 0 R]/Count 1>>" % PAGE
objs[PAGE - 1] = ("<</Type/Page/Parent %d 0 R/MediaBox[0 0 595 842]"
                  "/Resources<</Font<</F1 %d 0 R>>>>/Contents %d 0 R/Annots[%d 0 R %d 0 R %d 0 R %d 0 R]>>"
                  % (PAGES, FONT, CONTENTS, TX, BTN, NOTE, REPLY))
CATALOG = add("<</Type/Catalog/Pages %d 0 R"
              "/PageLabels<</Nums[0<</S/r>>1<</S/D/Prefix(A-)>>]>>"
              "/AcroForm<</Fields[%d 0 R %d 0 R]/NeedAppearances true"
              "/DA(/Helv 12 Tf 0 g)/DR<</Font<</Helv %d 0 R>>>>>>"
              % (PAGES, TX, BTN, FONT))

out = bytearray(b"%PDF-1.4\n%\xe2\xe3\xcf\xd3\n")
offsets = []
for i, body in enumerate(objs, start=1):
    offsets.append(len(out))
    if isinstance(body, str):
        body = body.encode("latin-1")
    out += b"%d 0 obj\n" % i + body + b"\nendobj\n"
xref = len(out)
out += b"xref\n0 %d\n" % (len(objs) + 1)
out += b"0000000000 65535 f\r\n"
for off in offsets:
    out += b"%010d 00000 n\r\n" % off
out += (b"trailer\n<</Size %d/Root %d 0 R"
        b"/ID[<0123456789ABCDEF0123456789ABCDEF><0123456789ABCDEF0123456789ABCDEF>]>>\n"
        b"startxref\n%d\n%%%%EOF\n" % (len(objs) + 1, CATALOG, xref))

path = sys.argv[1] if len(sys.argv) > 1 else "input.pdf"
with open(path, "wb") as f:
    f.write(out)
print("wrote", path, len(out), "bytes")
