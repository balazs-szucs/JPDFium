#!/usr/bin/env python3
"""MuPDF truth per zoo case: `mutool extract` output files + info, and 72dpi render.
Writes mutool-out/<case>.json and keeps extracted/render files in mutool-out/."""
import glob, json, os, subprocess, sys
HERE = os.path.dirname(os.path.abspath(__file__))
ZOO, OUT = os.path.join(HERE, "zoo"), os.path.join(HERE, "mutool-out")
os.makedirs(OUT, exist_ok=True)
rows = []
for pdf in sorted(glob.glob(os.path.join(ZOO, "*.pdf"))):
    stem = os.path.splitext(os.path.basename(pdf))[0]
    case_dir = os.path.join(OUT, stem); os.makedirs(case_dir, exist_ok=True)
    for f in glob.glob(case_dir + "/*"): os.remove(f)
    ex = subprocess.run(["mutool", "extract", pdf], capture_output=True, text=True, cwd=case_dir)
    files = [os.path.basename(f) for f in sorted(glob.glob(case_dir + "/image*"))]
    pages = 1
    if "16-duplicate" in stem: pages = 2
    renders = []
    for p in range(1, pages + 1):
        out = os.path.join(case_dir, f"render-p{p}.png")
        r = subprocess.run(["mutool", "draw", "-r", "72", "-o", out, pdf, str(p)],
                           capture_output=True, text=True)
        renders.append(os.path.basename(out) if r.returncode == 0 and os.path.exists(out) else f"FAIL:{r.stderr.strip()[-120:]}")
    row = dict(case=stem, extract_rc=ex.returncode, extract_stdout=ex.stdout.strip(),
               extract_files=files, renders=renders)
    rows.append(row); print(json.dumps(row))
json.dump(rows, open(os.path.join(OUT, "truth.json"), "w"), indent=1)
