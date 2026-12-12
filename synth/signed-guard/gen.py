#!/usr/bin/env python3
"""Generate honest synth fixtures for the signature-guard branch.

signed-placeholder.pdf: a real pikepdf-produced PDF carrying a placeholder
signature (zero-filled /Contents, /ByteRange patched in place to the true
ranges, /Perms /DocMDP certification, /DSS store). The PKCS#7 is NOT
cryptographically valid - no signer was available (pyhanko/endesive absent);
the fixture exists so rewrite guards can be tested against real signature
structure rather than a mock string.

meta-torture.pdf: unsigned, full /Info set with odd date formats
(+05'30' offset, Z), unicode title, plus XMP mirroring the dates.

Run: python3 gen.py   (requires pikepdf)
"""
import re
import pikepdf
from pikepdf import Name, String, Dictionary, Array

CONTENTS_PLACEHOLDER = b"\x00" * 8192


def make_page(pdf, text):
    page = pdf.add_blank_page(page_size=(612, 792))
    resources = pdf.make_indirect(pikepdf.Dictionary(
        Font=Dictionary(F1=Dictionary(
            Type=Name.Font, Subtype=Name.Type1, BaseFont=Name.Helvetica))))
    page.Resources = resources
    page.Contents = pdf.make_stream(
        b"BT /F1 24 Tf 72 720 Td (" + text + b") Tj ET")
    return page


def torture(path):
    pdf = pikepdf.Pdf.new()
    make_page(pdf, b"metadata torture")
    pdf.Root.Metadata = pdf.make_stream(
        b'<?xpacket begin="\xef\xbb\xbf" id="W5M0MpCehiHzreSzNTczkc9d"?>\n'
        b'<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF '
        b'xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
        b'<rdf:Description rdf:about="" xmlns:dc="http://purl.org/dc/elements/1.1/" '
        b'xmlns:xmp="http://ns.adobe.com/xap/1.0/">'
        b'<dc:title><rdf:Alt><rdf:li xml:lang="x-default">Torture</rdf:li></rdf:Alt></dc:title>'
        b'<xmp:CreateDate>1999-01-02T03:04:05+05:30</xmp:CreateDate>'
        b'<xmp:ModifyDate>2020-01-02T03:04:05Z</xmp:ModifyDate>'
        b'</rdf:Description></rdf:RDF></x:xmpmeta>\n<?xpacket end="w"?>')
    pdf.Root.Metadata.Type = Name.Metadata
    pdf.Root.Metadata.Subtype = Name.XML
    with pdf.open_metadata(set_pikepdf_as_editor=False) as meta:
        meta["dc:title"] = "Torture \u00e9\u00e8 \u4e2d\u6587"
    pdf.docinfo["/Title"] = "Torture \u00e9\u00e8 \u4e2d\u6587"
    pdf.docinfo["/Author"] = "A U Thor"
    pdf.docinfo["/Subject"] = "Subject line"
    pdf.docinfo["/Keywords"] = "alpha; beta"
    pdf.docinfo["/Creator"] = "TortureGen"
    pdf.docinfo["/Producer"] = "TortureGen 1.0"
    pdf.docinfo["/CreationDate"] = "D:19990102030405+05'30'"
    pdf.docinfo["/ModDate"] = "D:20200102030405Z"
    pdf.save(path)
    pdf.close()
    print("wrote", path)


def signed(path):
    pdf = pikepdf.Pdf.new()
    page = make_page(pdf, b"signed placeholder")
    # Signature field + widget.
    sig_field = pdf.make_indirect(Dictionary(
        FT=Name.Sig, T=String("Signature1"), Rect=Array([0, 0, 0, 0]),
        Subtype=Name.Widget, Type=Name.Annot, V=pdf.make_indirect(Dictionary(
            Type=Name.Sig, Filter=Name("/Adobe.PPKLite"),
            SubFilter=Name("/adbe.pkcs7.detached"),
            ByteRange=Array([0, 0, 0, 0]),
            Contents=String(CONTENTS_PLACEHOLDER),
            Reason=String("placeholder signature - not cryptographically valid"),
            M=String("D:20260101000000Z")))))
    pdf.Root.AcroForm = Dictionary(SigFlags=3, Fields=Array([sig_field]))
    annots = Array([sig_field]) if "/Annots" not in page else page.Annots + [sig_field]
    page.Annots = annots
    # DocMDP certification in /Perms pointing at the same signature dictionary.
    transform_params = Dictionary(Type=Name.TransformParams, P=1, V=Name("/1.2"))
    sig_ref = pdf.make_indirect(Dictionary(
        Type=Name.SigRef, TransformMethod=Name.DocMDP,
        Data=sig_field.V, TransformParams=transform_params))
    pdf.Root.Perms = Dictionary(DocMDP=sig_field.V)
    # DSS (LTV) store next to the signature.
    pdf.Root.DSS = Dictionary(
        Type=Name.DSS,
        Certs=Array([pdf.make_stream(b"\x30\x03\x02\x01\x05")]),
        OCSPs=Array([pdf.make_stream(b"\x30\x03\x02\x01\x06")]),
        VRI=Dictionary())
    pdf.save(path)
    pdf.close()

    # Patch /ByteRange to the true ranges. First widen the placeholder array
    # to fixed 10-digit fields (one length change), then compute the ranges
    # on the final bytes and overwrite digits in place (no offset moves).
    # Contents stays zero-filled.
    data = open(path, "rb").read()
    wide = b"/ByteRange[0000000000 0000000000 0000000000 0000000000]"
    m0 = re.search(rb"/ByteRange \[ 0 0 0 0 \]", data)
    assert m0, "ByteRange placeholder not found"
    patch_at = m0.start()
    delta = len(wide) - len(m0.group(0))
    data2 = data[:m0.start()] + wide + data[m0.end():]
    cm = re.search(rb"/Contents *<([0-9A-Fa-f\s]+)>", data2, re.DOTALL)
    assert cm, "Contents placeholder not found"
    c_start, c_end = cm.start(1) - 1, cm.end(1) + 1  # include the angle brackets
    br = [0, c_start, c_end, len(data2) - c_end]
    digits = (b"%010d %010d %010d %010d" % tuple(br))
    slot = data2.find(b"0000000000 0000000000 0000000000 0000000000")
    assert slot >= 0
    data = data2[:slot] + digits + data2[slot + len(digits):]
    # The widening shifted every object after the patch point: fix the
    # classic xref table offsets and startxref by the same delta.
    if delta != 0:
        def fix_entry(m):
            off = int(m.group(1))
            if off > patch_at:
                return b"%010d " % (off + delta) + m.group(2)
            return m.group(0)
        data, n = re.subn(rb"(?m)^(\d{10}) (\d{5} [nf])", fix_entry, data)
        assert n > 0
        sm = re.search(rb"startxref\s*(\d+)", data)
        assert sm
        old_off = int(sm.group(1))
        if old_off > patch_at:
            new_num = str(old_off + delta).encode()
            width = sm.end(1) - sm.start(1)
            repl = new_num.rjust(width, b" ")
            assert len(repl) == width
            data = data[:sm.start(1)] + repl + data[sm.end(1):]
    open(path, "wb").write(data)
    print("wrote", path, "ByteRange", br)


if __name__ == "__main__":
    torture("meta-torture.pdf")
    signed("signed-placeholder.pdf")
