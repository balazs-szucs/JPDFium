#!/usr/bin/env python3
"""Annot zoo via pikepdf. One page, 28 subtypes (task list) + XFAWidget page2.
Each annot: distinct Rect, Contents, T(author), M(date), F=4, C colour, Border, CA, Subj, NM.
AP form stream for AP_SUBTYPES subset. Manifest -> truth.json (ground truth we wrote).
MuPDF truth dumped separately (mutool-truth.txt) - counts/fields may differ (that's the point).
"""
import json, pathlib
import pikepdf

OUT = pathlib.Path(__file__).parent
SUBTYPES = ["Text","Link","FreeText","Line","Square","Circle","Polygon","PolyLine",
 "Highlight","Underline","Squiggly","StrikeOut","Stamp","Caret","Ink","Popup",
 "FileAttachment","Sound","Movie","Widget","Screen","PrinterMark","TrapNet",
 "Watermark","3D","Redact","Projection","RichMedia"]
AP_SUBTYPES = {"Square","Stamp","Text","FreeText","Projection","RichMedia","Screen","Circle"}

pdf = pikepdf.Pdf.new()
page = pdf.add_blank_page(page_size=(612, 792))

def ap_stream():
    s = pdf.make_stream(b"1 0 0 rg 0 0 50 25 re f")
    s.BBox = pikepdf.Array([0, 0, 50, 25])
    s.Resources = pikepdf.Dictionary()
    return s

def fs_stream(data=b"hello-annot-zoo"):
    return pdf.make_stream(data)

manifest = []
annots = pdf.make_indirect(pikepdf.Array())
text_ref = None
for i, sub in enumerate(SUBTYPES):
    x = 36 + (i % 4) * 140
    y = 700 - (i // 4) * 90
    rect = [x, y, x + 50, y + 25]
    col = [round(i / 100.0, 2), 0.5, 0.25]
    a = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name("/Annot"), Subtype=pikepdf.Name("/" + sub),
        Rect=pikepdf.Array(rect),
        Contents=pikepdf.String(f"contents-{sub}"),
        T=pikepdf.String(f"author-{sub}"),
        M=pikepdf.String("D:20260101120000Z"),
        F=pikepdf.Integer(4),
        C=pikepdf.Array(col),
        Border=pikepdf.Array([0, 0, 2]),
        CA=pikepdf.Real(0.5),
        Subj=pikepdf.String(f"subj-{sub}"),
        NM=pikepdf.String(f"nm-{sub}"),
    ))
    if sub == "Text":
        a.Name = pikepdf.Name("/Note"); a.Open = pikepdf.Boolean(True); text_ref = a
    elif sub == "Link":
        a.A = pikepdf.Dictionary(S=pikepdf.Name("/URI"), URI=pikepdf.String("https://example.com/zoo"))
        a.Border = pikepdf.Array([0, 0, 1])
    elif sub == "FreeText":
        a.DA = pikepdf.String("0 0 1 rg /Helv 12 Tf 0 g"); a.Q = pikepdf.Integer(1)
        a.IT = pikepdf.Name("/FreeTextCallout")
    elif sub == "Line":
        a.L = pikepdf.Array([x, y, x + 50, y + 25]); a.LE = pikepdf.Array([pikepdf.Name("/None"), pikepdf.Name("/Arrow")])
        a.IC = pikepdf.Array([0, 0, 1])
    elif sub in ("Highlight", "Underline", "Squiggly", "StrikeOut"):
        a.QuadPoints = pikepdf.Array([x, y + 25, x + 50, y + 25, x, y, x + 50, y])
    elif sub in ("Square", "Circle"):
        a.IC = pikepdf.Array([0, 1, 0])
    elif sub in ("Polygon", "PolyLine"):
        a.Vertices = pikepdf.Array([x, y, x + 50, y, x + 50, y + 25, x, y + 25])
        a.IC = pikepdf.Array([0, 0, 1])
    elif sub == "Stamp":
        a.Name = pikepdf.Name("/Approved")
    elif sub == "Caret":
        a.Sy = pikepdf.Name("/P"); a.RD = pikepdf.Array([2, 2, 2, 2])
    elif sub == "Ink":
        a.InkList = pikepdf.Array([pikepdf.Array([x, y, x + 25, y + 12, x + 50, y + 25])])
    elif sub == "Popup":
        a.Open = pikepdf.Boolean(False)
    elif sub == "FileAttachment":
        ef = pdf.make_indirect(pikepdf.Dictionary(F=fs_stream()))
        a.FS = pikepdf.Dictionary(Type=pikepdf.Name("/Filespec"), F=pikepdf.String("hello.txt"), EF=ef)
        a.Name = pikepdf.Name("/PushPin")
    elif sub == "Sound":
        a.Sound = pdf.make_indirect(pikepdf.Dictionary(S=pikepdf.Name("/Raw"), R=pikepdf.Integer(22050), C=pikepdf.Integer(1), B=pikepdf.Integer(8), E=pikepdf.String("D:20260101120000Z")))
        a.Name = pikepdf.Name("/Speaker")
    elif sub == "Movie":
        a.Movie = pikepdf.Dictionary(F=pikepdf.String("clip.mov"), S=pikepdf.Boolean(True), T=pikepdf.Dictionary(D=pikepdf.Rectangle(x, y, x + 50, y + 25)))
        a.Name = pikepdf.Name("/Movie")
    elif sub == "Widget":
        a.FT = pikepdf.Name("/Tx"); a.T = pikepdf.String("field1"); a.V = pikepdf.String("value1")
        a.DA = pikepdf.String("0 0 0 rg /Helv 10 Tf 0 g"); a.F = pikepdf.Integer(4)
    elif sub == "Screen":
        a.A = pikepdf.Dictionary(S=pikepdf.Name("/URI"), URI=pikepdf.String("https://example.com/screen"))
    elif sub == "3D":
        a["/3DD"] = pikepdf.Dictionary(Type=pikepdf.Name("/3D"), Subtype=pikepdf.Name("/U3D"))
        a["/3DV"] = pikepdf.Dictionary(PC=pikepdf.Integer(0), BG=pikepdf.Array([1, 1, 1]), IN=pikepdf.String("default"), V=pikepdf.Dictionary())
    elif sub == "Redact":
        a.FillColor = pikepdf.Array([0, 0, 0]); a.IC = pikepdf.Array([0, 0, 0])
    elif sub == "Projection":
        a.A = pikepdf.Dictionary(S=pikepdf.Name("/URI"), URI=pikepdf.String("https://example.com/proj"))
    elif sub == "RichMedia":
        a.RichMediaSettings = pikepdf.Dictionary(Activation=pikepdf.Dictionary(Condition=pikepdf.Name("/PO"), PresentationStyle=pikepdf.Name("/Embedded")))
        a.RichMediaContent = pikepdf.Dictionary(Assets=pikepdf.Array([]))
    if sub in AP_SUBTYPES:
        a.AP = pikepdf.Dictionary(N=ap_stream())
    annots.append(a)
    manifest.append(dict(subtype=sub, rect=rect, contents=f"contents-{sub}", title=("field1" if sub == "Widget" else f"author-{sub}"),
                         date="D:20260101120000Z", flags=4, color=col, border=[0,0,2], ca=0.5,
                         subj=f"subj-{sub}", nm=f"nm-{sub}", ap=sub in AP_SUBTYPES))
for a in annots:
    if str(a.Subtype) == "/Popup" and text_ref is not None:
        a.Parent = text_ref
page.Annots = annots
p2 = pdf.add_blank_page(page_size=(612, 792))
xfa = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name("/Annot"), Subtype=pikepdf.Name("/XFAWidget"), Rect=pikepdf.Array([36, 700, 86, 725]),
    Contents=pikepdf.String("contents-XFAWidget"), T=pikepdf.String("author-XFAWidget"),
    M=pikepdf.String("D:20260101120000Z"), F=pikepdf.Integer(4), C=pikepdf.Array([0.28, 0.5, 0.25]),
    Border=pikepdf.Array([0, 0, 2]), CA=pikepdf.Real(0.5), Subj=pikepdf.String("subj-XFAWidget"), NM=pikepdf.String("nm-XFAWidget")))
p2.Annots = pdf.make_indirect(pikepdf.Array([xfa]))
manifest.append(dict(subtype="XFAWidget", rect=[36, 700, 86, 725], contents="contents-XFAWidget",
                     title="author-XFAWidget", date="D:20260101120000Z", flags=4, color=[0.28, 0.5, 0.25],
                     border=[0,0,2], ca=0.5, subj="subj-XFAWidget", nm="nm-XFAWidget", ap=False))
pdf.save(OUT / "zoo.pdf")
(OUT / "truth.json").write_text(json.dumps(manifest, indent=2))
print(f"wrote zoo.pdf annots={len(manifest)}")
