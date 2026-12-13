#!/usr/bin/env python3
"""Synth AP-less AcroForm PDFs: text/checkbox/radio/combo/list, /V set, no /AP.
Variants: needapp true/false. Stdlib only."""
import sys, os

def build(path, needapp):
    objs = []
    def add(body):
        if isinstance(body, str): body = body.encode('latin-1')
        objs.append(body); return len(objs)
    def stream(extra, data):
        b = data.encode('latin-1')
        return ("<<%s/Length %d>>stream\n" % (extra, len(b))).encode('latin-1') + b + b"\nendstream"
    FONT = add("<</Type/Font/Subtype/Type1/BaseFont/Helvetica/Encoding/WinAnsiEncoding>>")
    # page content: labels only (no field drawing in content)
    content = stream("", "BT /Helv 10 Tf 50 380 Td (labels below) Tj ET\n")
    CONTENT = add(content)
    # widgets (no /AP anywhere)
    # text widget rect 50,300 200x24   field V=HELLOAPLESS
    W_TX = add(f"<</Type/Annot/Subtype/Widget/Rect[50 300 250 324]/F 4/PAGE>>")  # placeholder replaced below
    # We'll rebuild with proper refs: easier to allocate placeholders then fill
    objs[W_TX-1] = b""
    W_CB = add(""); W_RAD_A = add(""); W_RAD_B = add(""); W_CH = add(""); W_LIST = add("")
    PAGE = add("")
    F_TX = add(f"<</FT/Tx/T(name)/V(HELLOAPLESS)/DA(/Helv 12 Tf 0 g)/Kids[{W_TX} 0 R]>>")
    F_CB = add(f"<</FT/Btn/T(agree)/V/Yes/AS/Yes/Kids[{W_CB} 0 R]>>")
    F_RAD = add(f"<</FT/Btn/Ff 32768/T(choice)/V/B/Kids[{W_RAD_A} 0 R {W_RAD_B} 0 R]>>")
    F_CH = add(f"<</FT/Ch/T(color)/V(Beta)/Opt[(Alpha)(Beta)(Gamma)]/DA(/Helv 12 Tf 0 g)/Kids[{W_CH} 0 R]>>")
    F_LIST = add(f"<</FT/Ch/Ff 2097152/T(pick)/V(One)/Opt[(One)(Two)(Three)]/DA(/Helv 12 Tf 0 g)/Kids[{W_LIST} 0 R]>>")
    ACRO = add(f"<</Fields[{F_TX} 0 R {F_CB} 0 R {F_RAD} 0 R {F_CH} 0 R {F_LIST} 0 R]/DA(/Helv 12 Tf 0 g)/DR<</Font<</Helv {FONT} 0 R>>>>/NeedAppearances {'true' if needapp else 'false'}>>")
    objs[W_TX-1] = f"<</Type/Annot/Subtype/Widget/Rect[50 300 250 324]/F 4/Parent {F_TX} 0 R/Page {PAGE} 0 R>>".encode()
    objs[W_CB-1] = f"<</Type/Annot/Subtype/Widget/Rect[50 260 70 280]/F 4/Parent {F_CB} 0 R/AS/Yes/Page {PAGE} 0 R>>".encode()
    objs[W_RAD_A-1] = f"<</Type/Annot/Subtype/Widget/Rect[50 220 70 240]/F 4/Parent {F_RAD} 0 R/AS/Off/Page {PAGE} 0 R>>".encode()
    objs[W_RAD_B-1] = f"<</Type/Annot/Subtype/Widget/Rect[90 220 110 240]/F 4/Parent {F_RAD} 0 R/AS/B/Page {PAGE} 0 R>>".encode()
    objs[W_CH-1] = f"<</Type/Annot/Subtype/Widget/Rect[50 170 250 194]/F 4/Parent {F_CH} 0 R/Page {PAGE} 0 R>>".encode()
    objs[W_LIST-1] = f"<</Type/Annot/Subtype/Widget/Rect[50 80 250 140]/F 4/Parent {F_LIST} 0 R/Page {PAGE} 0 R>>".encode()
    objs[PAGE-1] = f"<</Type/Page/Parent PAGESREF/MediaBox[0 0 400 400]/Resources<</Font<</Helv {FONT} 0 R>>>>/Contents {CONTENT} 0 R/Annots[{W_TX} 0 R {W_CB} 0 R {W_RAD_A} 0 R {W_RAD_B} 0 R {W_CH} 0 R {W_LIST} 0 R]>>".encode()
    PAGES = add(f"<</Type/Pages/Kids[{PAGE} 0 R]/Count 1>>")
    objs[PAGE-1] = objs[PAGE-1].replace(b"PAGESREF", f"{PAGES} 0 R".encode())
    CAT = add(f"<</Type/Catalog/Pages {PAGES} 0 R/AcroForm {ACRO} 0 R>>")
    out = bytearray(b"%PDF-1.5\n")
    offsets = []
    for i, body in enumerate(objs, 1):
        offsets.append(len(out))
        out += f"{i} 0 obj\n".encode() + body + b"\nendobj\n"
    xref = len(out)
    out += f"xref\n0 {len(objs)+1}\n0000000000 65535 f \n".encode()
    for off in offsets:
        out += f"{off:010d} 00000 n \n".encode()
    out += f"trailer\n<</Size {len(objs)+1}/Root {CAT} 0 R>>\nstartxref\n{xref}\n%%EOF\n".encode()
    open(path, 'wb').write(out)
    print(path, len(out))

if __name__ == '__main__':
    d = sys.argv[1] if len(sys.argv) > 1 else '.'
    os.makedirs(d, exist_ok=True)
    build(os.path.join(d, 'apless-needapp-true.pdf'), True)
    build(os.path.join(d, 'apless-needapp-false.pdf'), False)
