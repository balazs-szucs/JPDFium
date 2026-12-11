#!/usr/bin/env python3
"""Compact diff of probe outputs vs in/base.pdf (pikepdf)."""
import pikepdf
from pathlib import Path

ROOT = Path(__file__).parent / "work"

def info(path):
    p = pikepdf.open(path)
    d = {str(k): str(v) for k, v in p.docinfo.items()}
    d["<hasInfoTrailer>"] = "/Info" in p.trailer
    md = p.Root.get("/Metadata")
    d["<xmpBytes>"] = md.read_bytes() if md else None
    p.close()
    return d

base = info(ROOT / "in" / "base.pdf")
for f in sorted((ROOT / "out").glob("*.pdf")):
    now = info(f)
    diffs = []
    for k in sorted(set(base) | set(now)):
        if k == "<xmpBytes>":
            if (base[k] is None) != (now[k] is None):
                diffs.append(f"XMP presence {base[k] is not None}->{now[k] is not None}")
            elif base[k] != now[k]:
                diffs.append("XMP bytes CHANGED")
            continue
        bv, nv = base.get(k, "<absent>"), now.get(k, "<absent>")
        if isinstance(bv, str) and len(bv) > 60: bv = bv[:30] + f"<len={len(bv)}>"
        if isinstance(nv, str) and len(nv) > 60: nv = nv[:30] + f"<len={len(nv)}>"
        if bv != nv:
            diffs.append(f"{k}: {bv!r} -> {nv!r}")
    print(f"{f.stem}: " + ("; ".join(diffs) if diffs else "(identical Info+XMP to base)"))
