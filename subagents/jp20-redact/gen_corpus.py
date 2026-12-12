#!/usr/bin/env python3
"""Build multi-channel redaction-canary PDFs with pikepdf.

Every file plants one unique canary word W as visible page text (the redaction
target) plus, for most files, copies of W in a second channel (annotation,
metadata, embedded file, JavaScript, structure tree, thumbnail, ...).
canaries.tsv is the single source of truth for the Java probe and the scanner:

pdf <TAB> canary <TAB> channel <TAB> redactWord <TAB> rect(x,y,w,h) <TAB> keeper
"""
import io
import os

import pikepdf
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
CORPUS = os.path.join(HERE, "corpus")
os.makedirs(CORPUS, exist_ok=True)

PAGE = (612, 792)
KEEPER = "KEEPER VISIBLE TEXT"


def stream(pdf, data: bytes):
    return pdf.make_stream(data)


def base_page(pdf, content: bytes, extra_page=None, resources_extra=None):
    font = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type1,
        BaseFont=pikepdf.Name.Helvetica, Encoding=pikepdf.Name.WinAnsiEncoding))
    res = pikepdf.Dictionary(Font=pikepdf.Dictionary(F1=font))
    if resources_extra:
        for k, v in resources_extra.items():
            res[k] = v
    page = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Page,
        MediaBox=pikepdf.Array([0, 0, PAGE[0], PAGE[1]]),
        Contents=stream(pdf, content),
        Resources=res,
        Parent=pdf.make_indirect(pikepdf.Dictionary()),
    ))
    if extra_page:
        for k, v in extra_page.items():
            page[k] = v
    return page, font, res


def text_line(s: str, x=72, y=700, size=14, font="/F1"):
    return f"BT {font} {size} Tf 1 0 0 1 {x} {y} Tm ({s}) Tj ET\n".encode()


def keeper_line(y=740):
    return text_line(KEEPER, 72, y, 12)


def finish(pdf, pages, name, info_title=None, info_author=None, info_subject=None,
           xmp=None, objstm=False):
    pages_obj = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Pages, Kids=pikepdf.Array(), Count=0))
    root = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Catalog, Pages=pages_obj))
    for p in pages:
        p.Parent = pages_obj
        pages_obj.Kids.append(p)
    pages_obj.Count = len(pages)
    pdf.trailer.Root = root
    if info_title or info_author or info_subject:
        info = pdf.make_indirect(pikepdf.Dictionary())
        if info_title:
            info.Title = pikepdf.String(info_title)
        if info_author:
            info.Author = pikepdf.String(info_author)
        if info_subject:
            info.Subject = pikepdf.String(info_subject)
        pdf.trailer.Info = info
    if xmp is not None:
        root.Metadata = stream(pdf, xmp)
        root.Metadata.Type = pikepdf.Name.Metadata
        root.Metadata.Subtype = pikepdf.Name.XML
    path = os.path.join(CORPUS, name)
    kw = {}
    if objstm:
        kw = dict(object_stream_mode=pikepdf.ObjectStreamMode.generate)
    pdf.save(path, **kw)
    pdf.close()
    return path


def new_pdf():
    return pikepdf.Pdf.new()


ROWS = []


def row(name, canary, channel, word, rect):
    ROWS.append((name, canary, channel, word, rect.replace(" ", ""), KEEPER))


def canary_line_pdf(name, canary, channel, content_extra=b"", word=None,
                    rect=(60, 688, 460, 26), extra_page=None, resources_extra=None,
                    info=None, xmp=None, root_extra=None, post=None, objstm=False):
    pdf = new_pdf()
    content = keeper_line() + text_line(canary) + content_extra
    page, font, res = base_page(pdf, content, extra_page, resources_extra)
    root_extra = root_extra or {}
    info = info or {}
    path = finish(pdf, [page], name,
                  info_title=info.get("Title"), info_author=info.get("Author"),
                  info_subject=info.get("Subject"), xmp=xmp, objstm=objstm)
    if root_extra or post:
        pdf2 = pikepdf.open(path, allow_overwriting_input=True)
        for k, v in (root_extra or {}).items():
            pdf2.Root[k] = v(pdf2) if callable(v) else v
        if post:
            post(pdf2, pdf2.pages[0])
        pdf2.save(path)
        pdf2.close()
    row(name, canary, channel, word or canary,
        f"{rect[0]},{rect[1]},{rect[2]},{rect[3]}")
    return path


canary_line_pdf("01_plain.pdf", "JP20PLAINCANARY01", "plain-text",
                )

W = "JP20TJSPLITCANARY02"
pdf = new_pdf()
content = (keeper_line() +
           b"BT /F1 14 Tf 1 0 0 1 72 700 Tm [(JP20TJ) -180 (SPLITCANARY02)] TJ ET\n")
page, _, _ = base_page(pdf, content)
finish(pdf, [page], "02_tj.pdf")
row("02_tj.pdf", W, "tj-split", W, "60,688,460,26")

W = "JP20QUOTECANARY03"
W2 = "JP20QUOTECANARY03B"
pdf = new_pdf()
content = (keeper_line() +
           f"BT /F1 14 Tf 14 TL 1 0 0 1 72 700 Tm ({W}) ' ({W2}) \" ET\n".encode()
           .replace(b'"', b"0 0 ") if False else
           keeper_line() +
           f"BT /F1 14 Tf 14 TL 1 0 0 1 72 700 Tm ({W}) ' ET\n".encode() +
           f"BT /F1 14 Tf 1 0 0 1 72 660 Tm 0 0 ({W}) \" ET\n".encode())
page, _, _ = base_page(pdf, content)
finish(pdf, [page], "03_quote.pdf")
row("03_quote.pdf", W, "quote-operators", W, "60,648,460,66")

W = "JP20TYPE3CANARY04"
pdf = new_pdf()
codes = sorted(set(ord(c) for c in W))
diffs = [min(codes)]
for c in codes:
    diffs.append(pikepdf.Name(f"/g{c}"))
charprocs = pikepdf.Dictionary()
for c in codes:
    charprocs[f"/g{c}"] = stream(pdf, b"1000 0 0 0 1000 1000 d1 0 0 1000 700 re f\n")
bf = "".join(f"<{c:02X}> <{c:04X}>\n" for c in codes)
touni = ("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
         "/CMapName /JP20Type3 def\n/CMapType 2 def\n1 begincodespacerange\n"
         f"<{min(codes):02X}> <{max(codes):02X}>\nendcodespacerange\n"
         f"{len(codes)} beginbfchar\n{bf}endbfchar\nendcmap\n"
         "CMapName currentdict /CMap defineresource pop\nend\nend\n").encode()
font3 = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type3, Name=pikepdf.Name.F3,
    FontBBox=pikepdf.Array([0, 0, 1000, 1000]),
    FontMatrix=pikepdf.Array([0.001, 0, 0, 0.001, 0, 0]),
    CharProcs=charprocs,
    Encoding=pikepdf.Dictionary(Type=pikepdf.Name.Encoding, Differences=pikepdf.Array(diffs)),
    FirstChar=min(codes), LastChar=max(codes),
    Widths=pikepdf.Array([1000] * (max(codes) - min(codes) + 1)),
    Resources=pikepdf.Dictionary(),
    ToUnicode=stream(pdf, touni)))
content = keeper_line() + text_line(W, font="/F3")
page, _, res = base_page(pdf, content)
res.Font.F3 = font3
finish(pdf, [page], "04_type3.pdf")
row("04_type3.pdf", W, "type3-tounicode", W, "60,688,460,26")

W = "JP20CIDCANARY05"
UNUSED = "JP20CIDUNUSED05"
pdf = new_pdf()
lines = []
for i, ch in enumerate(W):
    lines.append(f"<{i+1:04X}> <{ord(ch):04X}>")
lines.append(f"<0063> <" + "".join(f"{ord(c):04X}" for c in UNUSED) + ">")
touni = ("/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
         "/CMapName /JP20CID def\n/CMapType 2 def\n1 begincodespacerange\n"
         "<0000> <FFFF>\nendcodespacerange\n"
         f"{len(lines)} beginbfchar\n" + "\n".join(lines) + "\nendbfchar\nendcmap\n"
         "CMapName currentdict /CMap defineresource pop\nend\nend\n").encode()
desc = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name.FontDescriptor, FontName=pikepdf.Name.FakeCID, Flags=4,
    FontBBox=pikepdf.Array([0, 0, 1000, 1000]), Ascent=800, Descent=-200,
    CapHeight=700, StemV=80))
cidfont = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name.Font, Subtype=pikepdf.Name.CIDFontType2,
    BaseFont=pikepdf.Name.FakeCID,
    CIDSystemInfo=pikepdf.Dictionary(Registry=pikepdf.String("Adobe"),
                                     Ordering=pikepdf.String("Identity"), Supplement=0),
    FontDescriptor=desc, DW=1000, CIDToGIDMap=pikepdf.Name.Identity))
font0 = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type0, BaseFont=pikepdf.Name.FakeCID,
    Encoding=pikepdf.Name("/Identity-H"), DescendantFonts=pikepdf.Array([cidfont]),
    ToUnicode=stream(pdf, touni)))
hexstr = "".join(f"{i+1:04X}" for i in range(len(W)))
content = (keeper_line() +
           f"BT /FCID 14 Tf 1 0 0 1 72 700 Tm <{hexstr}> Tj ET\n".encode())
page, _, res = base_page(pdf, content)
res.Font.FC = font0
finish(pdf, [page], "05_cid.pdf")
row("05_cid.pdf", W, "cid-hex-tounicode", W, "60,688,460,26")
ROW_UNUSED = ("05_cid.pdf", UNUSED, "cid-tounicode-unused-code", W, "60,688,460,26", KEEPER)

W_PAGE = "JP20PAGEOVERCANARY06"
W_ANN = "JP20ANNOTOVERCANARY06"


def annot_overlap_post(pdf, page):
    annot = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Text,
        Rect=pikepdf.Array([70, 695, 300, 715]),
        Contents=pikepdf.String(f"annot note {W_ANN} inside"),
        Open=True))
    page.Annots = pikepdf.Array([annot])


canary_line_pdf("06_annot_overlap.pdf", W_PAGE, "annot-contents-overlap",
                post=annot_overlap_post)
# scanner target for the annot copy is W_ANN (inside the redacted region)
ROWS[-1] = ("06_annot_overlap.pdf", W_ANN, "annot-contents-overlap", W_PAGE,
            "60,688,460,26", KEEPER)
ROW_PAGE06 = ("06_annot_overlap.pdf", W_PAGE, "page-text-overlap", W_PAGE,
              "60,688,460,26", KEEPER)

W = "JP20OUTSIDECANARY07"


def annot_outside_post(pdf, page):
    text_annot = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Text,
        Rect=pikepdf.Array([72, 100, 200, 130]),
        Contents=pikepdf.String(f"far away note {W} here"),
        Open=True))
    link = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Link,
        Rect=pikepdf.Array([72, 140, 300, 160]),
        A=pikepdf.Dictionary(S=pikepdf.Name.URI,
                             URI=pikepdf.String(f"https://example.invalid/{W}"))))
    ap_stream = pdf.make_stream(text_line(W, 5, 8, 12))
    ap = pdf.make_indirect(pikepdf.Dictionary(N=ap_stream))
    freetext = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.FreeText,
        Rect=pikepdf.Array([72, 180, 400, 220]),
        Contents=pikepdf.String("innocent contents"),
        AP=ap))
    ap_stream.Resources = pikepdf.Dictionary(Font=pikepdf.Dictionary(
        F1=page.Resources.Font.F1))
    page.Annots = pikepdf.Array([text_annot, link, freetext])


canary_line_pdf("07_annot_outside.pdf", W, "annot-contents-outside-region",
                post=annot_outside_post)

W = "JP20METACANARY08"
XMP = f"""<?xpacket begin="\ufeff" id="W5M0MpCehiHzreSzNTczkc9d"?>
<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:title><rdf:Alt><rdf:li xml:lang="x-default">{W} title copy</rdf:li></rdf:Alt></dc:title>
<dc:creator><rdf:Seq><rdf:li>{W} author copy</rdf:li></rdf:Seq></dc:creator>
<dc:description><rdf:Alt><rdf:li xml:lang="x-default">subject {W} copy</rdf:li></rdf:Alt></dc:description>
</rdf:Description></rdf:RDF></x:xmpmeta>
<?xpacket end="w"?>""".encode("utf-8")
canary_line_pdf("08_meta.pdf", W, "info+xmp-metadata",
                info={"Title": f"{W} document title",
                      "Author": f"Author {W}",
                      "Subject": f"Subject {W}"},
                xmp=XMP)

W = "JP20OUTLINECANARY09"


def outline_post(pdf, page):
    pane = pdf.make_indirect(pikepdf.Dictionary(
        Title=pikepdf.String(f"Chapter {W} outline"), Dest=pikepdf.Array(
            [page.obj, pikepdf.Name.Fit])))
    outlines = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Outlines, First=pane, Last=pane, Count=1))
    pane.Parent = outlines
    pdf.Root.Outlines = outlines


canary_line_pdf("09_outline.pdf", W, "outline-title", post=outline_post)

W = "JP20FIELDVALUEX10"


def acroform_post(pdf, page):
    ap_stream = pdf.make_stream(text_line(W, 5, 8, 12))
    ap_stream.Resources = pikepdf.Dictionary(Font=pikepdf.Dictionary(
        F1=page.Resources.Font.F1))
    widget = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Widget,
        Rect=pikepdf.Array([72, 120, 420, 150]),
        FT=pikepdf.Name.Txf, T=pikepdf.String("field1"),
        V=pikepdf.String(f"value {W} end"), F=4,
        DA=pikepdf.String("/F1 12 Tf 0 g"),
        AP=pikepdf.Dictionary(N=ap_stream)))
    page.Annots = pikepdf.Array([widget])
    pdf.Root.AcroForm = pikepdf.Dictionary(
        Fields=pikepdf.Array([widget]), NeedAppearances=True,
        DR=pikepdf.Dictionary(Font=pikepdf.Dictionary(F1=page.Resources.Font.F1)))


canary_line_pdf("10_acroform.pdf", W, "acroform-field-value+widget-ap",
                post=acroform_post)

W = "JP20EMBEDFILECAN11"


def embedded_post(pdf, page):
    ef = pdf.make_stream(f"attachment body containing {W} verbatim\n".encode())
    ef.Type = pikepdf.Name.EmbeddedFile
    spec = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Filespec, F=pikepdf.String("att.txt"),
        EF=pikepdf.Dictionary(F=ef, UF=ef),
        Desc=pikepdf.String(f"description {W} here")))
    names = pdf.make_indirect(pikepdf.Dictionary(
        EmbeddedFiles=pikepdf.Dictionary(
            Names=pikepdf.Array([pikepdf.String("att.txt"), spec]))))
    pdf.Root.Names = names
    if not pdf.Root.get("/AF"):
        pdf.Root.AF = pikepdf.Array([spec])


canary_line_pdf("11_embedded.pdf", W, "embedded-file-contents+desc",
                post=embedded_post)

W = "JP20JSCANARY12"


def js_post(pdf, page):
    pdf.Root.OpenAction = pdf.make_indirect(pikepdf.Dictionary(
        S=pikepdf.Name.JavaScript,
        JS=pdf.make_stream(f"app.alert(\"{W} openaction\");".encode())))
    js_annot = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Text,
        Rect=pikepdf.Array([72, 120, 200, 150]),
        Contents=pikepdf.String("see attached script"),
        A=pikepdf.Dictionary(S=pikepdf.Name.JavaScript,
                             JS=pikepdf.String(f"app.alert(\"{W} annot\");"))))
    page.Annots = pikepdf.Array([js_annot])


canary_line_pdf("12_js.pdf", W, "javascript-openaction+annot-action", post=js_post)

W = "JP20THUMBPIECE13"
pdf = new_pdf()
content = keeper_line() + text_line(W)
page, _, _ = base_page(pdf, content)
thumb_data = b"\xff\xd8\xff" + W.encode() + b"\x00" * 64 + b"\xff\xd9"
thumb = pdf.make_stream(thumb_data)
thumb.Type = pikepdf.Name.XObject
thumb.Subtype = pikepdf.Name.Image
thumb.Width = 1
thumb.Height = 1
thumb.ColorSpace = pikepdf.Name.DeviceRGB
thumb.BitsPerComponent = 8
page.Thumb = thumb
page.PieceInfo = pikepdf.Dictionary(
    Adobe=pikepdf.Dictionary(ModDate=pikepdf.String(f"marked {W} piece")))
finish(pdf, [page], "13_thumb_pieceinfo.pdf")
row("13_thumb_pieceinfo.pdf", W, "page-thumb+pieceinfo", W, "60,688,460,26")

W = "JP20STRUCTCANARY14"
pdf = new_pdf()
visible = "HIDDENACTUAL"
content = (keeper_line() +
           b"/Span <</ActualText (" + W.encode() + b")>> BDC\n" +
           text_line(visible, 72, 700) +
           b"EMC\n")
page, _, _ = base_page(pdf, content)
struct_root_holder = {}


def struct_post(pdf, page):
    elem = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.StructElem, S=pikepdf.Name.Span,
        Pg=page.obj, K=0,
        Alt=pikepdf.String(f"alt text {W} copy"),
        E=pikepdf.String(f"expanded {W} copy"),
        ActualText=pikepdf.String(W)))
    root = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.StructTreeRoot, K=elem,
        ParentTree=pikepdf.Dictionary(Nums=pikepdf.Array([0, pikepdf.Array([elem])]))))
    elem.P = root
    pdf.Root.StructTreeRoot = root
    page.StructParents = 0
    page.MarkInfo = pikepdf.Dictionary(Marked=True)


path = finish(pdf, [page], "14_struct.pdf")
pdf2 = pikepdf.open(path, allow_overwriting_input=True)
struct_post(pdf2, pdf2.pages[0])
pdf2.save(path)
pdf2.close()
row("14_struct.pdf", W, "actualtext+alt+E-structure", visible, "60,688,460,26")

W = "JP20FORMNESTED15"
pdf = new_pdf()
inner = pdf.make_stream(text_line(W, 0, 0))
inner.Type = pikepdf.Name.XObject
inner.Subtype = pikepdf.Name.Form
inner.BBox = pikepdf.Array([0, 0, 400, 30])
inner.Resources = pikepdf.Dictionary()
outer = pdf.make_stream(b"q 1 0 0 1 72 700 cm /Fm1 Do Q\n")
outer.Type = pikepdf.Name.XObject
outer.Subtype = pikepdf.Name.Form
outer.BBox = pikepdf.Array([0, 0, 500, 40])
content = keeper_line() + b"q /Fm0 Do Q\n"
page, font, res = base_page(pdf, content)
inner_ind = pdf.make_indirect(inner)
inner.Resources.Font = pikepdf.Dictionary(F1=font)
outer.Resources = pikepdf.Dictionary(XObject=pikepdf.Dictionary(Fm1=inner_ind))
outer_ind = pdf.make_indirect(outer)
res.XObject = pikepdf.Dictionary(Fm0=outer_ind)
finish(pdf, [page], "15_form_nested.pdf")
row("15_form_nested.pdf", W, "nested-form-xobject", W, "60,688,460,26")

W = "JP20MULTISTREAM16"
pdf = new_pdf()
s1 = stream(pdf, keeper_line())
s2 = stream(pdf, text_line(W))
page, _, _ = base_page(pdf, keeper_line())
page.Contents = pikepdf.Array([s1, s2])
finish(pdf, [page], "16_multistream.pdf")
row("16_multistream.pdf", W, "content-array-second-stream", W, "60,688,460,26")

W = "JP20OBJSTMCANARY17"
canary_line_pdf("17_objstm.pdf", W, "object-stream-input-icons",
                info={"Title": f"{W} objstm title"}, objstm=True)

W = "JP20IMAGECANARY18"
img = Image.new("RGB", (520, 40), "white")
draw = ImageDraw.Draw(img)
try:
    fnt = ImageFont.truetype("/System/Library/Fonts/Helvetica.ttc", 24)
except Exception:
    fnt = ImageFont.load_default()
draw.text((8, 8), W, fill="black", font=fnt)
buf = io.BytesIO()
img.save(buf, format="PNG")
png = buf.getvalue()
pdf = new_pdf()
content = keeper_line() + b"q 520 0 0 40 72 690 cm /Im1 Do Q\n"
page, _, res = base_page(pdf, content)
imgx = pdf.make_stream(png)
imgx.Type = pikepdf.Name.XObject
imgx.Subtype = pikepdf.Name.Image
imgx.Width = 520
imgx.Height = 40
imgx.ColorSpace = pikepdf.Name.DeviceRGB
imgx.BitsPerComponent = 8
imgx.Filter = pikepdf.Name.FlateDecode
raw = img.tobytes()
imgx2 = pdf.make_stream(raw)
imgx2.Type = pikepdf.Name.XObject
imgx2.Subtype = pikepdf.Name.Image
imgx2.Width = 520
imgx2.Height = 40
imgx2.ColorSpace = pikepdf.Name.DeviceRGB
imgx2.BitsPerComponent = 8
res.XObject = pikepdf.Dictionary(Im1=pdf.make_indirect(imgx2))
finish(pdf, [page], "18_image.pdf")
row("18_image.pdf", W, "image-xobject-pixels", W, "60,688,460,30")

W = "JP20INVISIBL19X"
pdf = new_pdf()
content = (keeper_line() +
           b"BT /F1 14 Tf 3 Tr 1 0 0 1 72 700 Tm (" + W.encode() + b") Tj ET\n")
page, _, _ = base_page(pdf, content)
finish(pdf, [page], "19_invisible.pdf")
row("19_invisible.pdf", W, "invisible-text-rendermode3", W, "60,688,460,26")

W = "JP20OCCANARY20X"
pdf = new_pdf()
ocg = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name.OCG, Name=pikepdf.String("SecretLayer")))
props = pikepdf.Dictionary(
    OCProperties=pikepdf.Dictionary(OCGs=pikepdf.Array([ocg]),
                                    D=pikepdf.Dictionary(ON=pikepdf.Array([ocg]))))
content = (keeper_line() +
           b"/OC /oc1 BDC\n" + text_line(W) + b"EMC\n")
page, _, res = base_page(pdf, content)
res.Properties = pikepdf.Dictionary(oc1=pikepdf.Dictionary(OC=ocg))
finish(pdf, [page], "20_oc.pdf")
path = os.path.join(CORPUS, "20_oc.pdf")
pdf2 = pikepdf.open(path, allow_overwriting_input=True)
ocgs = pdf2.pages[0].Resources.Properties.oc1.OC
pdf2.Root.OCProperties = pikepdf.Dictionary(
    OCGs=pikepdf.Array([ocgs]),
    D=pikepdf.Dictionary(ON=pikepdf.Array([ocgs])))
pdf2.save(path)
pdf2.close()
row("20_oc.pdf", W, "optional-content-layer", W, "60,688,460,26")

ROWS.append(ROW_UNUSED)
ROW = ROW_PAGE06
if ROW not in ROWS:
    ROWS.insert(6, ROW)

with open(os.path.join(HERE, "canaries.tsv"), "w") as fh:
    fh.write("pdf\tcanary\tchannel\tredactWord\trect\tkeeper\n")
    for r in ROWS:
        fh.write("\t".join(r) + "\n")

print(f"wrote {len(ROWS)} canary rows, {len(os.listdir(CORPUS))} files")
for r in ROWS:
    print(r)
