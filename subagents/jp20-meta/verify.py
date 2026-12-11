#!/usr/bin/env python3
"""File-level verification of JP20 probe outputs via pikepdf (independent reader)."""
import hashlib, json
from pathlib import Path
import pikepdf

ROOT = Path(__file__).parent / "work"

def xmp_info(p):
    md = p.Root.get("/Metadata")
    if md is None:
        return None, None
    b = md.read_bytes()
    h = hashlib.sha256(b).hexdigest()[:12]
    try:
        m = p.open_metadata(set_pikepdf_as_editor=False, update_docinfo=False)
        vals = {}
        for k in ["dc:title", "dc:creator", "dc:description", "pdf:Producer", "pdf:Keywords",
                  "xmp:CreateDate", "xmp:ModifyDate", "xmp:CreatorTool", "custom:Flag"]:
            try:
                vals[k] = str(m[k])
            except Exception:
                vals[k] = "<absent>"
        return h, vals
    except Exception as e:
        return h, f"<XMP parse error: {e}>"

def show(label, path):
    try:
        p = pikepdf.open(path)
    except Exception as e:
        print(f"{label} | OPEN-ERROR {e}")
        return None
    info = {}
    for k, v in p.docinfo.items():
        # pikepdf String repr: str(v) is decoded text; Names show '/True'
        info[str(k)] = str(v)
    has_info = "/Info" in p.trailer
    h, xv = xmp_info(p)
    print(f"== {label}")
    print(f"   InfoPresent={has_info} Info={json.dumps(info, ensure_ascii=False)}")
    print(f"   XMPsha={h} XMP={xv if isinstance(xv,str) else json.dumps(xv, ensure_ascii=False)}")
    p.close()
    return info, h

results = {}
for name in ["base", "noinfo", "badxmp", "emptyinfo", "baddates"]:
    results[f"in-{name}"] = show(f"in/{name}", ROOT / "in" / f"{name}.pdf")
for f in sorted((ROOT / "out").glob("*.pdf")):
    results[f.stem] = show(f.stem, f)
