#!/usr/bin/env python3
"""Hand-built XFA synth PDFs for FD521 probe. Stdlib only."""
import os

OUT = os.path.dirname(os.path.abspath(__file__))

XFA_XML = (
    '<?xml version="1.0" encoding="UTF-8"?>\n'
    '<xdp:xdp xmlns:xdp="http://ns.adobe.com/xdp/">'
    '<xfa:datasets xmlns:xfa="http://www.xfa.org/schema/xfa-data/1/">'
    '<form><hybridField>hybridVal</hybridField><xfaWidgetField>xfaVal</xfaWidgetField></form>'
    '</xfa:datasets>'
    '<template xmlns="http://www.xfa.org/schema/xfa-template/3.3/">'
    '<subform name="form" mergeMode="matchTemplate">'
    '<field name="hybridField"><ui><textEdit/></ui><value><text>hybridVal</text></value></field>'
    '<field name="xfaWidgetField"><ui><textEdit/></ui><value><text>xfaVal</text></value></field>'
    '</subform></template></xdp:xdp>\n'
).encode()


def stream_obj(body: bytes, extra: str = "") -> bytes:
    return f"<< /Length {len(body)} {extra} >>\nstream\n".encode() + body + b"\nendstream"


def build(path, widget_subtype=None, widget_name="hybridField", widget_val="hybridVal",
          with_annot=True, xfa_form="stream", page_text="page-content", in_fields=None):
    objs = {}  # num -> bytes (without "N 0 obj")
    # 5 font
    objs[5] = b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
    content = f"BT /F1 12 Tf 72 720 Td ({page_text}) Tj ET\n".encode() if page_text else b""
    objs[4] = stream_obj(content)
    annots = ""
    if with_annot:
        annots = " /Annots [6 0 R]"
    if widget_subtype:
        ap = f"BT /F1 12 Tf 4 8 Td ({widget_val}) Tj ET\n".encode()
        objs[8] = (f"<< /Type /XObject /Subtype /Form /BBox [0 0 300 30] /FormType 1 "
                   f"/Resources << /Font << /F1 5 0 R >> /ProcSet [/PDF /Text] >> /Length {len(ap)} >>\nstream\n").encode() + ap + b"\nendstream"
        objs[6] = (f"<< /Type /Annot /Subtype /{widget_subtype} /Rect [72 650 372 680] /P 3 0 R "
                   f"/FT /Tx /T ({widget_name}) /V ({widget_val}) /TU ({widget_name} tooltip) "
                   f"/DA (/F1 12 Tf 0 g) /F 4 /AP << /N 8 0 R >> >>").encode()
    objs[3] = (f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R "
               f"/Resources << /Font << /F1 5 0 R >> /ProcSet [/PDF /Text] >>{annots} >>").encode()
    objs[2] = b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>"
    objs[9] = stream_obj(XFA_XML, "/Type /XFAStream")
    if xfa_form == "stream":
        xfa_ref = "9 0 R"
    elif xfa_form == "array":
        objs[10] = stream_obj(b"<config><present>pdf</present></config>\n", "/Type /XFAStream")
        objs[11] = stream_obj(XFA_XML, "/Type /XFAStream")
        xfa_ref = "[(config) 10 0 R (template) 11 0 R]"
    if in_fields is None:
        in_fields = with_annot
    fields = "[6 0 R]" if in_fields else "[]"
    objs[7] = (f"<< /Fields {fields} /DA (/F1 12 Tf 0 g) "
               f"/DR << /Font << /F1 5 0 R >> >> /XFA {xfa_ref} /NeedAppearances false >>").encode()
    objs[1] = f"<< /Type /Catalog /Pages 2 0 R /AcroForm 7 0 R >>".encode()

    out = bytearray(b"%PDF-1.7\n%\xe2\xe3\xcf\xd3\n")
    offsets = {}
    for num in sorted(objs):
        offsets[num] = len(out)
        out += f"{num} 0 obj\n".encode() + objs[num] + b"\nendobj\n"
    xref_pos = len(out)
    maxn = max(objs)
    out += f"xref\n0 {maxn+1}\n".encode()
    out += b"0000000000 65535 f \n"
    for i in range(1, maxn + 1):
        if i in offsets:
            out += f"{offsets[i]:010d} 00000 n \n".encode()
        else:
            out += b"0000000000 65535 f \n"
    out += (f"trailer\n<< /Size {maxn+1} /Root 1 0 R >>\nstartxref\n{xref_pos}\n%%EOF\n").encode()
    open(path, "wb").write(bytes(out))
    print(path, len(out))


build(os.path.join(OUT, "fd521_hybrid_widget_xfa.pdf"),
      widget_subtype="Widget", widget_name="hybridField", widget_val="hybridVal")
build(os.path.join(OUT, "fd521_xfawidget.pdf"),
      widget_subtype="XFAWidget", widget_name="xfaWidgetField", widget_val="xfaVal")
build(os.path.join(OUT, "fd521_pure_xfa.pdf"),
      widget_subtype=None, with_annot=False, page_text="")
build(os.path.join(OUT, "fd521_hybrid_xfa_array.pdf"),
      widget_subtype="Widget", widget_name="hybridField", widget_val="hybridVal",
      xfa_form="array")
# widget present ONLY in /Fields, not in page /Annots (orphan widget dict)
build(os.path.join(OUT, "fd521_orphan_widget.pdf"),
      widget_subtype="Widget", widget_name="hybridField", widget_val="hybridVal",
      with_annot=False, in_fields=True)
