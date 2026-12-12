#!/usr/bin/env python3
"""Generate attachment fixtures + pikepdf truth (jp20-attach repro).

Run: python3 gen_fixtures.py [outdir]
Default outdir: ../../jpdfium/src/test/resources/pdfs/general
Writes truth.json next to this script. Deterministic payloads; the Java
integration test hard-codes the SHA-256 of these payloads.
"""
import hashlib, json, sys
from pathlib import Path
import pikepdf

OUT = Path(sys.argv[1]) if len(sys.argv) > 1 else (
    Path(__file__).resolve().parents[2]
    / "jpdfium/src/test/resources/pdfs/general")
OUT.mkdir(parents=True, exist_ok=True)

CD = "D:20230102030405Z"
MD = "D:20240102030405Z"

def filespec(pdf, payload, *, subtype, af=None, desc="", mod=MD, size_override=None,
             checksum_hex=False):
    digest = hashlib.md5(payload).digest()
    checksum = (pikepdf.Object.parse(b"<" + digest.hex().encode() + b">")
                if checksum_hex else pikepdf.String(digest))
    params = pdf.make_indirect(pikepdf.Dictionary(
        CreationDate=CD, ModDate=mod,
        Size=(len(payload) if size_override is None else size_override),
        CheckSum=checksum))
    stream = pdf.make_indirect(pikepdf.Stream(pdf, payload, pikepdf.Dictionary(
        Type=pikepdf.Name("/EmbeddedFile"), Subtype=pikepdf.Name(subtype),
        Params=params)))
    spec = pdf.make_indirect(pikepdf.Dictionary(Type=pikepdf.Name("/Filespec")))
    return spec, stream

def add_entry(pdf, names, key, uf, payload, **kw):
    """names: pikepdf Array being built (key, spec) pairs, unsorted ok."""
    spec, stream = filespec(pdf, payload, **kw)
    spec.UF = pikepdf.String(uf)
    spec.F = pikepdf.String(uf)
    if kw.get("desc"):
        spec.Desc = pikepdf.String(kw["desc"])
    if kw.get("af"):
        spec.AFRelationship = pikepdf.Name("/" + kw["af"])
    spec.EF = pdf.make_indirect(pikepdf.Dictionary(F=stream))
    if "/UF" in kw.get("raw_extra", {}):
        pass
    names.append(pikepdf.String(key))
    names.append(spec)
    return spec

def base_pdf():
    pdf = pikepdf.new()
    pdf.add_blank_page(page_size=(612, 792))
    return pdf

def finish(pdf, path, min_version=None):
    pdf.Root.Names = pdf.make_indirect(pikepdf.Dictionary(
        EmbeddedFiles=pdf.make_indirect(pikepdf.Dictionary(Names=pdf.Root._names_array))))
    del pdf.Root._names_array
    kw = dict(fix_metadata_version=False)
    if min_version:
        kw["min_version"] = min_version
    pdf.save(path, **kw)
    pdf.close()

truth = {}

pdf = base_pdf()
names = pdf.make_indirect(pikepdf.Array())
pdf.Root._names_array = names
payloads = {
    "a-source.txt": (b"source-payload-A\n" * 8, dict(subtype="/text/plain", af="Source", desc="source file", checksum_hex=True)),
    "b-data.bin": (bytes(range(256)) * 4, dict(subtype="/application/octet-stream", af="Data", desc="data file")),
    "c-alt.txt": (b"alternative-payload-C\n", dict(subtype="/text/plain", af="Alternative", desc="alt file")),
    "d-supp.txt": (b"supplement-payload-D\n", dict(subtype="/text/plain", af="Supplement", desc="supp file")),
    "e-unspec.txt": (b"unspecified-payload-E\n", dict(subtype="/text/plain", af="Unspecified", desc="unspec file")),
}
for key in ["c-alt.txt", "e-unspec.txt", "a-source.txt", "b-data.bin", "d-supp.txt"]:
    payload, kw = payloads[key]
    extra = {}
    if key == "e-unspec.txt":
        extra["size_override"] = len(payload) + 7
    add_entry(pdf, names, key, key, payload, size_override=extra.get("size_override"), **kw)
pairs = [(str(names[i]), names[i + 1]) for i in range(0, len(names), 2)]
pairs.sort(key=lambda p: p[0])
sorted_names = pdf.make_indirect(pikepdf.Array())
for k, v in pairs:
    sorted_names.append(pikepdf.String(k)); sorted_names.append(v)
pdf.Root._names_array = sorted_names
finish(pdf, OUT / "attachment-multi-af.pdf", min_version="2.0")
truth["attachment-multi-af.pdf"] = {
    k: {"sha256": hashlib.sha256(v[0]).hexdigest(), "len": len(v[0]),
        "af": v[1].get("af"), "size_override": (len(v[0]) + 7 if k == "e-unspec.txt" else None)}
    for k, v in payloads.items()}

pdf = base_pdf()
names = pdf.make_indirect(pikepdf.Array())
pdf.Root._names_array = names
add_entry(pdf, names, "one.txt", "dup.txt", b"first-dup-payload",
          subtype="/text/plain")
add_entry(pdf, names, "two.txt", "dup.txt", b"second-dup-payload",
          subtype="/text/plain")
finish(pdf, OUT / "attachment-dup-uf.pdf")
truth["attachment-dup-uf.pdf"] = {
    "one.txt": {"uf": "dup.txt", "sha256": hashlib.sha256(b"first-dup-payload").hexdigest()},
    "two.txt": {"uf": "dup.txt", "sha256": hashlib.sha256(b"second-dup-payload").hexdigest()}}

pdf = base_pdf()
names = pdf.make_indirect(pikepdf.Array())
pdf.Root._names_array = names
spec = add_entry(pdf, names, "linked.txt", "linked.txt",
                 b"LINKED-SENTINEL-0123456789-UNIQUE",
                 subtype="/text/plain", af="Data", desc="linked file")
page = pdf.pages[0]
annot = pdf.make_indirect(pikepdf.Dictionary(
    Type=pikepdf.Name("/Annot"), Subtype=pikepdf.Name("/FileAttachment"),
    Rect=pikepdf.Array([100, 100, 200, 200]), Contents=pikepdf.String("linked attachment"),
    FS=spec, Name=pikepdf.Name("/Paperclip")))
page.Annots = [annot]
finish(pdf, OUT / "attachment-annot-linked.pdf", min_version="2.0")
truth["attachment-annot-linked.pdf"] = {
    "linked.txt": {"sha256": hashlib.sha256(b"LINKED-SENTINEL-0123456789-UNIQUE").hexdigest(),
                   "af": "Data"}}

Path(__file__).with_name("truth.json").write_text(json.dumps(truth, indent=2) + "\n")
print("wrote", sorted(p.name for p in OUT.glob("*.pdf")), "->", OUT)
