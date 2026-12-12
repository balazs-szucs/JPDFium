#!/usr/bin/env python3
"""pikepdf form zoo for jp20 flatten probe. Each file: 1 page 612x792 unless noted."""
import pikepdf, os
OUT = os.path.join(os.path.dirname(__file__), "corpus")
os.makedirs(OUT, exist_ok=True)

def resources(pdf):
    r = pdf.make_indirect(pikepdf.Dictionary(
        Font=pikepdf.Dictionary(Helv=pikepdf.Dictionary(
            Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type1,
            BaseFont=pikepdf.Name.Helvetica, Encoding=pikepdf.Name.WinAnsiEncoding))))
    return r

def ap_stream(pdf, w, h, body, bbox=None):
    bbox = bbox or [0, 0, w, h]
    s = pdf.make_stream(body.encode(), pikepdf.Dictionary(
        Type=pikepdf.Name.XObject, Subtype=pikepdf.Name.Form,
        BBox=bbox, Resources=resources(pdf)))
    return s

def text_ap(pdf, txt, w=200, h=30, fs=12):
    return ap_stream(pdf, w, h, f"q BT /Helv {fs} Tf 0 g 2 10 Td ({txt}) Tj ET Q")

def base_page(pdf, rotate=0):
    page = pdf.add_blank_page(page_size=(612, 792))
    if rotate: page.Rotate = rotate
    pdf_content = b"BT /Helv 12 Tf 0 g 50 750 Td (PAGETEXTANCHOR) Tj ET"
    page.Contents = pdf.make_stream(pdf_content)
    page.Resources = resources(pdf)
    return page

def widget(pdf, page, rect, parent=None, ap=None, as_=None, flags=None, extra=None):
    w = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.Widget, Rect=rect, P=page.obj,
        F=4, Border=[0, 0, 0]))
    if parent is not None: w.Parent = parent
    if ap is not None: w.AP = ap
    if as_ is not None: w.AS = pikepdf.Name("/"+as_)
    if flags is not None: w.F = flags
    if extra:
        for k, v in extra.items(): w[k] = v
    if "/Annots" not in page:
        page.Annots = pikepdf.Array([w])
    else:
        page.Annots.append(w)
    return w

def field(pdf, page, name, ft, value=None, ff=None, kids_extra=None):
    f = pdf.make_indirect(pikepdf.Dictionary(T=name, FT=pikepdf.Name("/"+ft)))
    if value is not None: f.V = value
    if ff is not None: f.Ff = ff
    return f

def finish(pdf, fname, fields, need_app=False):
    acro = pdf.make_indirect(pikepdf.Dictionary(
        Fields=pikepdf.Array(fields), DA="/Helv 12 Tf 0 g",
        DR=resources(pdf)))
    if need_app: acro.NeedAppearances = True
    pdf.Root.AcroForm = acro
    pdf.save(os.path.join(OUT, fname))
    pdf.close()
    print(fname)

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "tf1", "Tx", "HELLOVAL1")
w = widget(pdf, page, [50, 650, 250, 680], parent=f,
           ap=pikepdf.Dictionary(N=text_ap(pdf, "HELLOVAL1")))
f.Kids = [w]; finish(pdf, "01_text_ap.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "tf2", "Tx", "NOAPVALNeed")
w = widget(pdf, page, [50, 650, 250, 680], parent=f)
f.Kids = [w]; finish(pdf, "02_text_noap_needapp.pdf", [f], need_app=True)

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "tf3", "Tx", "NOAPVALPlain")
w = widget(pdf, page, [50, 650, 250, 680], parent=f)
f.Kids = [w]; finish(pdf, "03_text_noap_plain.pdf", [f])

for tag, v, a, label in [("04a", "/Yes", "Yes", "CHECKYES"), ("04b", "/Off", "Off", "CHECKOFF")]:
    pdf = pikepdf.new(); page = base_page(pdf)
    f = field(pdf, page, "cb", "Btn", v)
    yes = ap_stream(pdf, 20, 20, "q 0 1 0 rg 0 0 20 20 re f Q BT /Helv 8 Tf 0 g 2 8 Td (X) Tj ET Q")
    off = ap_stream(pdf, 20, 20, "q 0.8 g 0 0 20 20 re f Q")
    w = widget(pdf, page, [50, 650, 70, 670], parent=f, as_=a,
               ap=pikepdf.Dictionary(N=pikepdf.Dictionary(Yes=yes, Off=off)))
    f.Kids = [w]; finish(pdf, f"{tag}_checkbox_{'on' if v=='/Yes' else 'off'}.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "rg", "Btn", "/Opt2", ff=(1 << 15))
kids = []
for i, opt in enumerate(["Opt1", "Opt2", "Opt3"]):
    on = ap_stream(pdf, 20, 20, "q 1 0 0 rg 0 0 20 20 re f Q")
    off = ap_stream(pdf, 20, 20, "q 0.8 g 0 0 20 20 re f Q")
    wk = widget(pdf, page, [50 + i * 40, 650, 70 + i * 40, 670], parent=f,
                as_=(opt if opt == "Opt2" else "Off"),
                ap=pikepdf.Dictionary(N=pikepdf.Dictionary(**{opt: on, "Off": off})),
                extra={"Opt": pikepdf.Name("/"+opt)} if False else None)
    kids.append(wk)
f.Kids = kids; finish(pdf, "05_radio_opt2.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "ch1", "Ch", "CHOICE2VAL", ff=(1 << 17))
f.Opt = ["CHOICE1VAL", "CHOICE2VAL", "CHOICE3VAL"]
w = widget(pdf, page, [50, 650, 250, 680], parent=f,
           ap=pikepdf.Dictionary(N=text_ap(pdf, "CHOICE2VAL")))
f.Kids = [w]; finish(pdf, "06_choice_combo.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf)
f = pdf.make_indirect(pikepdf.Dictionary(T="parentfield", FT=pikepdf.Name.Tx,
                                         V="INHERITVAL7", DA="/Helv 12 Tf 0 g"))
w = widget(pdf, page, [50, 650, 250, 680], parent=f,
           ap=pikepdf.Dictionary(N=text_ap(pdf, "INHERITVAL7")))
f.Kids = [w]; finish(pdf, "07_inherited.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf, rotate=90)
f = field(pdf, page, "tfrot", "Tx", "ROTVAL8")
w = widget(pdf, page, [50, 650, 250, 680], parent=f,
           ap=pikepdf.Dictionary(N=text_ap(pdf, "ROTVAL8")))
f.Kids = [w]; finish(pdf, "08_rotated90.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "tfscale", "Tx", "SCALEDVAL9")
ap = ap_stream(pdf, 200, 40, "q BT /Helv 12 Tf 0 g 2 10 Td (SCALEDVAL9) Tj ET Q", bbox=[0, 0, 100, 20])
w = widget(pdf, page, [50, 650, 250, 690], parent=f, ap=pikepdf.Dictionary(N=ap))
f.Kids = [w]; finish(pdf, "09_scaled_ap.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf)
fs = field(pdf, page, "sig1", "Sig")
ws = widget(pdf, page, [50, 550, 250, 600], parent=fs,
            ap=pikepdf.Dictionary(N=ap_stream(pdf, 200, 50, "q BT /Helv 12 Tf 0 g 2 20 Td (UNSIGNEDSIGVIS) Tj ET Q")))
fs.Kids = [ws]
ft = field(pdf, page, "tf10", "Tx", "TEXTWITHSIG10")
wt = widget(pdf, page, [50, 650, 250, 680], parent=ft,
            ap=pikepdf.Dictionary(N=text_ap(pdf, "TEXTWITHSIG10")))
ft.Kids = [wt]; finish(pdf, "10_sig_unsigned_plus_text.pdf", [fs, ft])

pdf = pikepdf.new(); page = base_page(pdf)
contents = pikepdf.Object.parse(b"<" + b"AB" * 64 + b">")
sigdict = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name.Sig, Filter=pikepdf.Name("/Adobe.PPKLS"),
    SubFilter=pikepdf.Name("/adbe.pkcs7.detached"),
    ByteRange=[0, 100000, 100200, 5000], Contents=contents,
    M="D:20260101000000Z", Name="Tester", Reason="jp20 probe"))
fs = field(pdf, page, "sig2", "Sig", sigdict)
ws = widget(pdf, page, [50, 550, 250, 600], parent=fs,
            ap=pikepdf.Dictionary(N=ap_stream(pdf, 200, 50, "q BT /Helv 12 Tf 0 g 2 20 Td (SIGNEDSEAL11) Tj ET Q")))
fs.Kids = [ws]
ft = field(pdf, page, "tf11", "Tx", "TEXTWITHSIG11")
wt = widget(pdf, page, [50, 650, 250, 680], parent=ft,
            ap=pikepdf.Dictionary(N=text_ap(pdf, "TEXTWITHSIG11")))
ft.Kids = [wt]; finish(pdf, "11_sig_signed_plus_text.pdf", [fs, ft])

pdf = pikepdf.new(); page = base_page(pdf)
ft_annot = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name.Annot, Subtype=pikepdf.Name.FreeText, Rect=[50, 500, 300, 540],
    Contents="FREETEXTVAL12", DA="/Helv 12 Tf 0 g", F=4, Border=[0, 0, 0], P=page.obj,
    AP=pikepdf.Dictionary(N=ap_stream(pdf, 250, 40, "q BT /Helv 12 Tf 0 g 2 15 Td (FREETEXTVAL12) Tj ET Q", bbox=[0, 0, 250, 40]))))
page.Annots = pikepdf.Array([ft_annot])
f = field(pdf, page, "tf12", "Tx", "TEXT12VAL")
w = widget(pdf, page, [50, 650, 250, 680], parent=f,
           ap=pikepdf.Dictionary(N=text_ap(pdf, "TEXT12VAL")))
f.Kids = [w]; finish(pdf, "12_freetext_plus_text.pdf", [f])

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "tfhidden", "Tx", "NOVIEWVAL13")
w = widget(pdf, page, [50, 600, 250, 630], parent=f, flags=32 | 4,
           ap=pikepdf.Dictionary(N=text_ap(pdf, "NOVIEWVAL13")))
f.Kids = [w]
f2 = field(pdf, page, "tfvis13", "Tx", "VISVAL13")
w2 = widget(pdf, page, [50, 680, 250, 710], parent=f2,
            ap=pikepdf.Dictionary(N=text_ap(pdf, "VISVAL13")))
f2.Kids = [w2]; finish(pdf, "13_noview_widget_plus_visible.pdf", [f, f2])

pdf = pikepdf.new(); page = base_page(pdf)
f = field(pdf, page, "pb", "Btn", ff=(1 << 16))
w = widget(pdf, page, [50, 650, 250, 680], parent=f,
           ap=pikepdf.Dictionary(N=text_ap(pdf, "PUSHBUTTON14")))
f.Kids = [w]; finish(pdf, "14_pushbutton.pdf", [f])

print("done", len(os.listdir(OUT)))
