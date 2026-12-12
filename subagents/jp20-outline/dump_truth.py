#!/usr/bin/env python3
"""Dump MuPDF + qpdf truth for every case into truth/."""
import json, os, subprocess, sys

HERE = os.path.dirname(os.path.abspath(__file__))
CASES = os.path.join(HERE, "cases")
OUT = os.path.join(HERE, "truth")
os.makedirs(OUT, exist_ok=True)

def run(args, timeout=30):
    try:
        r = subprocess.run(args, capture_output=True, text=True, timeout=timeout)
        return r.returncode, r.stdout, r.stderr
    except subprocess.TimeoutExpired:
        return -99, "", "TIMEOUT"

for name in sorted(os.listdir(CASES)):
    if not name.endswith(".pdf"):
        continue
    path = os.path.join(CASES, name)
    stem = name[:-4]
    rc, out, err = run(["mutool", "show", path, "outline"])
    with open(os.path.join(OUT, stem + ".mutool.txt"), "w", encoding="utf-8") as f:
        f.write(f"rc={rc}\n{out}\n[stderr]\n{err}")
    rc2, out2, err2 = run(["qpdf", "--json", "--json-key=outlines", path, "-"])
    with open(os.path.join(OUT, stem + ".qpdf-outlines.json"), "w", encoding="utf-8") as f:
        f.write(out2 if rc2 == 0 else f"rc={rc2}\n{err2}")
    rc3, out3, err3 = run(["qpdf", "--json", "--json-key=nameddests", path, "-"])
    with open(os.path.join(OUT, stem + ".qpdf-nameddests.json"), "w", encoding="utf-8") as f:
        f.write(out3 if rc3 == 0 else f"rc={rc3}\n{err3}\n{out3[:200]}")
    print(stem, "mutool rc", rc, "qpdf-out rc", rc2, "qpdf-nd rc", rc3)
print("done")
