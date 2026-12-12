#!/usr/bin/env python3
"""External validation of a SaveOptionsValidityMatrixTest work dir.

For every row of matrix.tsv: qpdf --check, mutool info/text, linearized-dict
structure, incremental prefix/EOF chain, and (signed rows) real CMS
verification of /ByteRange against /Contents via openssl. Writes
validated.tsv next to matrix.tsv and prints a verdict summary.
"""
import csv, hashlib, re, subprocess, sys
from pathlib import Path

work = Path(sys.argv[1])
rows = list(csv.DictReader(open(work / "matrix.tsv"), delimiter="\t"))
inputs = {r["input"]: work / "inputs" / f"{r['input']}.pdf" for r in rows if r["option"] == "INPUT"}


def run(args, timeout=60):
    p = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
    return p.returncode, (p.stdout or "") + (p.stderr or "")


def qpdf_check(f: Path):
    for pw in (None, "", "user123"):
        args = ["qpdf", "--check"]
        if pw is not None:
            args.append(f"--password={pw}")
        args.append(str(f))
        rc, out = run(args)
        err = out.lower()
        if "invalid password" in err or "password required" in err:
            continue
        if "no syntax or stream encoding errors" in err:
            verdict = "clean"
        elif "operation succeeded with warnings" in err:
            verdict = "warnings"
        elif rc == 0:
            verdict = "clean(rc0)"
        else:
            verdict = f"fail(rc={rc})"
        linearized = "file is linearized" in err
        ver = re.search(r"pdf version:\s*([\d.]+)", err)
        return verdict, linearized, ver.group(1) if ver else "?", (pw if pw is not None else "(none)")
    return "password-fail", False, "?", "?",


def mutool_pages_text(f: Path):
    pages = "?"
    rc, out = run(["mutool", "info", str(f)])
    m = re.search(r"Pages:\s*(\d+)", out)
    if m:
        pages = m.group(1)
    txt = ""
    for extra in ([], ["-p", "user123"], ["-p", ""]):
        p = subprocess.run(["mutool", "draw", *extra, "-F", "txt", "-o", "-", str(f)],
                           capture_output=True, text=True, timeout=60)
        out = p.stdout or ""
        if p.returncode == 0 and "no such password" not in (p.stderr or "").lower():
            # Drop mutool's "page <path> N" banners (stdout only; warnings are stderr).
            lines = [ln for ln in out.splitlines() if not ln.startswith("page ")]
            txt = "\n".join(lines)
            break
    return pages, hashlib.sha256(txt.encode()).hexdigest()[:12] if txt else "?"


def byte_range(data: bytes):
    m = re.search(rb"/ByteRange\s*\[\s*(\d+)\s+(\d+)\s+(\d+)\s+(\d+)\s*\]", data)
    return tuple(map(int, m.groups())) if m else None


def cms_verify(f: Path):
    """Real cryptographic check: openssl cms -verify over the ByteRange bytes."""
    data = f.read_bytes()
    br = byte_range(data)
    if not br:
        return "no-ByteRange"
    a, b, c, d = br
    if a + b > len(data) or c + d > len(data):
        return f"ByteRange-out-of-file(end={c+d},len={len(data)})"
    covered = data[a:a+b] + data[c:c+d]
    contents = None
    for m in re.finditer(rb"/Contents\s*<([0-9A-Fa-f\s]+)>", data):
        h = re.sub(rb"\s+", b"", m.group(1))
        try:
            raw = bytes.fromhex(h.decode())
        except ValueError:
            continue
        if raw[:2] == b"0\x80" or raw[:1] == b"0":
            contents = raw
            break
    if contents is None:
        return "no-Contents"
    # Trim DER to its declared length when definite; indefinite-length
    # (0x80, as Adobe writes) is passed whole with its zero padding, which
    # openssl accepts.
    if contents[1] & 0x80 and (contents[1] & 0x7F):
        n = contents[1] & 0x7F
        der_len = 2 + n + int.from_bytes(contents[2:2+n], "big")
        contents = contents[:der_len]
    tmp = Path("/private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode/jp20-cms")
    tmp.mkdir(parents=True, exist_ok=True)
    (tmp / "covered.bin").write_bytes(covered)
    (tmp / "sig.der").write_bytes(contents)
    rc, out = run(["openssl", "cms", "-verify", "-binary", "-inform", "DER",
                   "-in", str(tmp / "sig.der"), "-content", str(tmp / "covered.bin"),
                   "-noverify", "-out", "/dev/null"])
    return "CMS-VALID" if rc == 0 else f"CMS-INVALID(rc={rc})"


def linearized_dict(f: Path):
    head = f.read_bytes()[:8192].decode("latin1")
    m = re.search(r"<<([^>]*?/Linearized\b[^>]*)>>", head)
    if not m:
        return "no-dict"
    body = m.group(1)
    def num(key):
        mm = re.search(rf"/{key}\s+(\d+)", body)
        return int(mm.group(1)) if mm else -1
    size = f.stat().st_size
    hm = re.search(r"/H\s*\[\s*(\d+)\s+(\d+)\s*\]", body)
    h = (int(hm.group(1)), int(hm.group(2))) if hm else (-1, -1)
    ok = (num("L") == size and num("N") >= 1 and 0 < num("E") <= size
          and 0 <= h[0] <= size and 0 <= h[1] <= size)
    return (f"L={num('L')}/{size} N={num('N')} O={num('O')} E={num('E')} "
            f"H={h} {'OK' if ok else 'BAD'}")


# MuPDF text baselines per input (from the INPUT copies).
mu_base = {}
for name, f in inputs.items():
    mu_base[name] = mutool_pages_text(f)

out_rows = []
for r in rows:
    f = (work / "inputs" / r["outFile"]) if r["option"] == "INPUT" else (work / r["outFile"])
    verdict = {"input": r["input"], "option": r["option"], "status": r["status"]}
    if r["status"] == "refused":
        verdict.update(qpdf="n/a", mutoolPages="n/a", mutoolTextEq="n/a",
                       struct="n/a", cms="n/a", size=r["outBytes"])
        out_rows.append(verdict)
        continue
    qv, islin, ver, pw = qpdf_check(f)
    pages, texth = mutool_pages_text(f)
    base_pages, base_texth = mu_base[r["input"]]
    data = f.read_bytes()
    indata = inputs[r["input"]].read_bytes()
    struct = []
    if r["option"] == "linearize":
        struct.append("lin:" + linearized_dict(f))
    if "incremental" in r["option"]:
        struct.append(f"eof={data.count(b'%%EOF')} inPrefix={data[:len(indata)] == indata}")
    verdict.update(qpdf=qv, qpdfVer=ver, qpdfPw=pw, linearized=islin,
                   mutoolPages=pages, mutoolPagesEq=str(pages == base_pages),
                   mutoolTextEq=str(texth == base_texth),
                   struct=";".join(struct) or "-", size=r["outBytes"])
    if r["input"] == "signed":
        verdict["cms"] = cms_verify(f)
    out_rows.append(verdict)

fields = ["input", "option", "status", "qpdf", "qpdfVer", "mutoolPages",
          "mutoolPagesEq", "mutoolTextEq", "struct", "cms", "size"]
with open(work / "validated.tsv", "w", newline="") as fh:
    w = csv.DictWriter(fh, fieldnames=fields, delimiter="\t", extrasaction="ignore")
    w.writeheader()
    w.writerows(out_rows)

for v in out_rows:
    print(f"{v['input']:<22} {v['option']:<28} {v['status']:<8} "
          f"qpdf={v.get('qpdf','-'):<22} muPages={v.get('mutoolPages','-')} "
          f"muTextEq={v.get('mutoolTextEq','-')} cms={v.get('cms','-')} {v.get('struct','')}")
