#!/usr/bin/env python3
"""JP20 metadata torture inputs (pikepdf-built). Repro artifact; outputs are throwaway."""
import pikepdf
from pathlib import Path

IN = Path(__file__).parent / "work" / "in"
IN.mkdir(parents=True, exist_ok=True)

def fresh():
    pdf = pikepdf.new()
    pdf.add_blank_page(page_size=(612, 792))
    return pdf

def set_xmp(pdf):
    # Let pikepdf serialize a valid packet (raw hand-written packets get
    # parsed-and-replaced on save). Custom prop rides along in the same packet.
    with pdf.open_metadata(set_pikepdf_as_editor=False, update_docinfo=False) as m:
        m["dc:title"] = "XMP Title Conflict"
        m["dc:creator"] = ["XMP Author"]
        m["dc:description"] = "XMP Subject Text"
        m["pdf:Producer"] = "XMP Producer"
        m["pdf:Keywords"] = "XMP Keywords"
        m["xmp:CreateDate"] = "2020-01-02T03:04:05Z"
        m["xmp:ModifyDate"] = "2021-01-02T03:04:05Z"
        m["xmp:CreatorTool"] = "XMP CreatorTool"
        pikepdf.models.metadata.XmpDocument.register_xml_namespace("http://example.com/custom/1.0/", "custom")
        m["custom:Flag"] = "custom-xmp-value"

# 1. base: full Info (incl. custom+Trapped) conflicting with XMP
pdf = fresh()
di = pdf.docinfo
di["/Title"] = "Base Title"
di["/Author"] = "Base Author"
di["/Subject"] = "Base Subject"
di["/Keywords"] = "base, keywords"
di["/Creator"] = "BaseCreator"
di["/Producer"] = "BaseProducer"
di["/CreationDate"] = "D:20200102030405Z"
di["/ModDate"] = "D:20210102030405+02'00'"
di["/MyCustom"] = "custom-val"
di["/Trapped"] = pikepdf.Name("/True")
set_xmp(pdf)
pdf.save(IN / "base.pdf")
pdf.close()

# 2. noinfo: XMP only, no /Info dict at all
pdf = fresh()
set_xmp(pdf)
pdf.save(IN / "noinfo.pdf")
pdf.close()

# 3. badxmp: valid Info, Metadata stream is invalid XML bytes.
# pikepdf parses-and-repairs /Metadata on save, so build valid then
# same-length byte-patch the uncompressed stream into malformed XML.
pdf = fresh()
di = pdf.docinfo
di["/Title"] = "Bad XMP Doc"
di["/Author"] = "Bad Author"
di["/Producer"] = "BadProducer"
set_xmp(pdf)
tmp = IN / "badxmp.tmp.pdf"
pdf.save(tmp, compress_streams=False)
pdf.close()
data = tmp.read_bytes()
assert b"<rdf:RDF" in data
# "<rdf:RDF<" is not well-formed XML (raw '<' inside a tag name).
data = data.replace(b"<rdf:RDF", b"<rdf:RDF<", 1)
(IN / "badxmp.pdf").write_bytes(data)
tmp.unlink()

# 4. emptyinfo: Info keys present with empty strings
pdf = fresh()
di = pdf.docinfo
di["/Title"] = ""
di["/Author"] = ""
di["/Producer"] = "EmptyProducer"
pdf.save(IN / "emptyinfo.pdf")
pdf.close()

# 5. baddates: invalid / partial PDF dates in Info
pdf = fresh()
di = pdf.docinfo
di["/Title"] = "Bad Dates"
di["/CreationDate"] = "not-a-date"
di["/ModDate"] = "D:2024"
pdf.save(IN / "baddates.pdf")
pdf.close()

print("wrote", sorted(p.name for p in IN.glob("*.pdf")))
