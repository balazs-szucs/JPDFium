#!/usr/bin/env python3
"""Generate synthetic password/permission fixtures with pikepdf.

All passwords are synthetic. Permissions pattern (distinct bits for the
truth table):
  accessibility=True  extract=False  modify_annotation=True
  modify_assembly=False  modify_form=False  modify_other=False
  print_lowres=True  print_highres=False

Owner-only fixtures use user='' (empty user password, owner-only protection).
Run: python3 gen_fixtures.py <outdir>
"""
import sys
from pathlib import Path

import pikepdf

USER = "synth-user-pw"
OWNER = "synth-owner-pw"
WRONG = "wrong-synth-pw"

PERMS = pikepdf.Permissions(
    accessibility=True,
    extract=False,
    modify_annotation=True,
    modify_assembly=False,
    modify_form=False,
    modify_other=False,
    print_lowres=True,
    print_highres=False,
)


def describe(path: Path) -> str:
    q = pikepdf.open(str(path), password=USER) if "owneronly" not in path.name else pikepdf.open(str(path))
    e = q.trailer.Encrypt
    cf = e.get("/CF")
    cfv = cf.get("/StdCF") if cf else None
    return (
        f"V={e.get('/V')} R={e.get('/R')} P={e.get('/P')} "
        f"CFM={cfv.get('/CFM') if cfv else '-'} Length={e.get('/Length')} "
        f"SubFilter={e.get('/SubFilter')}"
    )


def make(out: Path, name: str, **kw) -> None:
    pdf = pikepdf.new()
    pdf.add_blank_page()
    r = kw.get("R", 6)
    kw.setdefault("aes", r >= 4)
    kw.setdefault("metadata", r >= 4 and kw["aes"])
    path = out / name
    pdf.save(str(path), encryption=pikepdf.Encryption(allow=PERMS, **kw))
    print(f"{name}: {describe(path)}")


def make_pubsec(out: Path, name: str, basis: str = "r4_aesv2_128.pdf") -> None:
    """Craft a PubSec encryption dictionary (certificate security).

    pikepdf/qpdf cannot create PubSec and the qpdf writer drops a
    hand-set trailer /Encrypt, so append an incremental update to the
    AESV2 basis file whose new trailer points /Encrypt at a PubSecV1
    object-99 dict (same /O /U /P, plus dummy /Recipients). Truth
    expectation: qpdf refuses with an unsupported-handler error.
    """
    import re

    data = (out / basis).read_bytes()
    q = pikepdf.open(str(out / basis), password=USER)
    e = q.trailer.Encrypt
    _rn, _rg = q.trailer.Root.objgen
    root = f"{_rn} {_rg} R"
    doc_id = bytes(q.trailer.ID[0]).hex()
    prev = int(re.findall(rb"startxref\s*(\d+)", data)[-1])

    def hx(b: bytes) -> str:
        return "<" + b.hex() + ">"

    recipients = hx(b"synthetic-pkcs7-recipient-bytes")
    enc_body = (
        f"<< /Filter /Standard /SubFilter /PubSecV1 /V 4 /R 4 /Length 128 "
        f"/P {int(e.P)} /O {hx(bytes(e.O))} /U {hx(bytes(e.U))} "
        f"/CF << /StdCF << /CFM /AESV2 /AuthEvent /DocOpen /Length 16 >> >> "
        f"/StmF /StdCF /StrF /StdCF /Recipients [{recipients}] >>"
    )
    obj_offset = len(data)
    update = f"99 0 obj\n{enc_body}\nendobj\n".encode()
    xref_offset = obj_offset + len(update)
    xref = (
        f"xref\n99 1\n{obj_offset:010d} 00000 n \n"
        f"trailer\n<< /Size 100 /Root {root} /Encrypt 99 0 R "
        f"/ID [<{doc_id}><{doc_id}>] /Prev {prev} >>\n"
        f"startxref\n{xref_offset}\n%%EOF\n"
    ).encode()
    (out / name).write_bytes(data + update + xref)
    print(f"{name}: incremental-update PubSecV1 on {basis} (Prev={prev})")


def make_pubsec_pure(out: Path, name: str) -> None:
    """Pure certificate-security fixture: PubSecV1 dict with garbage
    recipient/O/U data on an otherwise plain file. No password can
    satisfy it; truth expectation is deny-all (qpdf: invalid password
    after the SubFilter warning)."""
    import re

    basis = out / "plain.pdf"
    data = basis.read_bytes()
    q = pikepdf.open(str(basis))
    _rn, _rg = q.trailer.Root.objgen
    root = f"{_rn} {_rg} R"
    doc_id = bytes(q.trailer.ID[0]).hex()
    prev = int(re.findall(rb"startxref\s*(\d+)", data)[-1])

    def hx(b: bytes) -> str:
        return "<" + b.hex() + ">"

    enc_body = (
        f"<< /Filter /Standard /SubFilter /PubSecV1 /V 4 /R 4 /Length 128 "
        f"/P -3904 /O {hx(bytes(range(32)))} /U {hx(bytes(range(32, 64)))} "
        f"/CF << /StdCF << /CFM /AESV2 /AuthEvent /DocOpen /Length 16 >> >> "
        f"/StmF /StdCF /StrF /StdCF /Recipients [{hx(b'synthetic-pkcs7-recipient-bytes')}] >>"
    )
    obj_offset = len(data)
    update = f"99 0 obj\n{enc_body}\nendobj\n".encode()
    xref_offset = obj_offset + len(update)
    xref = (
        f"xref\n99 1\n{obj_offset:010d} 00000 n \n"
        f"trailer\n<< /Size 100 /Root {root} /Encrypt 99 0 R "
        f"/ID [<{doc_id}><{doc_id}>] /Prev {prev} >>\n"
        f"startxref\n{xref_offset}\n%%EOF\n"
    ).encode()
    (out / name).write_bytes(data + update + xref)
    print(f"{name}: pure PubSecV1 (garbage O/U) on plain.pdf")


def main() -> None:
    out = Path(sys.argv[1] if len(sys.argv) > 1 else "fixtures")
    out.mkdir(parents=True, exist_ok=True)
    make(out, "plain.pdf", user="", owner="") if False else None
    pdf = pikepdf.new()
    pdf.add_blank_page()
    pdf.save(str(out / "plain.pdf"))
    print("plain.pdf: unencrypted")
    make(out, "r2_rc4_40.pdf", user=USER, owner=OWNER, R=2)
    make(out, "r3_rc4_128.pdf", user=USER, owner=OWNER, R=3, aes=False)
    make(out, "r4_aesv2_128.pdf", user=USER, owner=OWNER, R=4, aes=True)
    make(out, "r4_rc4_128.pdf", user=USER, owner=OWNER, R=4, aes=False)
    make(out, "r5_aesv3_256.pdf", user=USER, owner=OWNER, R=5, aes=True)
    make(out, "r6_aesv3_256.pdf", user=USER, owner=OWNER, R=6, aes=True)
    make(out, "owneronly_r4_aesv2.pdf", user="", owner=OWNER, R=4, aes=True)
    make(out, "owneronly_r6_aesv3.pdf", user="", owner=OWNER, R=6, aes=True)
    make_pubsec(out, "pubsec.pdf")
    make_pubsec_pure(out, "pubsec_pure.pdf")


if __name__ == "__main__":
    main()
