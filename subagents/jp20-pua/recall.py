#!/usr/bin/env python3
"""Recall metrics: seqRecall = LCS(expected, extracted-no-ws)/len(expected); charRecall = multiset overlap."""
import json, os, re, subprocess, sys
from collections import Counter

BASE = os.path.dirname(os.path.abspath(__file__))
MAN = json.load(open(os.path.join(BASE, "manifest.json")))

def lcs(a, b):
    if not a or not b: return 0
    prev = [0]*(len(b)+1)
    for ca in a:
        cur = [0]*(len(b)+1)
        for j, cb in enumerate(b, 1):
            cur[j] = prev[j-1]+1 if ca == cb else max(prev[j], cur[j-1])
        prev = cur
    return prev[-1]

def metrics(expected, extracted):
    e = [c for c in expected.replace("\\n", "") if not c.isspace()]
    x = [c for c in extracted if not c.isspace()]
    if not e: return (0,0)
    seq = lcs(e, x)/len(e)*100
    inter = sum((Counter(e) & Counter(x)).values())
    return (seq, inter/len(e)*100)

def run(cmd, f):
    try:
        r = subprocess.run(cmd(f), capture_output=True, text=True, timeout=60)
        return r.stdout
    except Exception as ex:
        return f"<err {ex}>"

def soc(f):
    p = os.path.join(BASE, "soc-out", os.path.basename(f)[:-4] + ".txt")
    return open(p, encoding="utf-8", errors="replace").read() if os.path.exists(p) else ""
extr = {
 "mupdf": lambda f: run(lambda f: ["mutool","draw","-F","txt","-o","-",f], f),
 "poppler": lambda f: run(lambda f: ["pdftotext","-layout",f,"-"], f),
 "soc": soc,
}
probe_path = sys.argv[1] if len(sys.argv) > 1 else None
jp = {}
jpr = {}
if probe_path and os.path.exists(probe_path):
    cur = None
    jpr = {}
    for line in open(probe_path, encoding="utf-8"):
        if line.startswith("FILE "): cur = line[5:].strip(); jp[cur] = ""; jpr[cur] = ""
        elif line.startswith("PLAINR ") and cur:
            jpr[cur] += bytes(line[7:].rstrip("\n"), "utf-8").decode("unicode_escape")
        elif line.startswith("PLAIN ") and cur:
            jp[cur] += bytes(line[6:].rstrip("\n"), "utf-8").decode("unicode_escape")

print(f"{'file':34} {'expected':28} {'eng':8} {'seq%':>6} {'char%':>6}  extracted(no-ws, first 40)")
rows = []
for fname, m in sorted(MAN.items()):
    f = os.path.join(BASE, "repros", fname)
    outs = {k: fn(f) for k, fn in extr.items()}
    if fname in jp: outs["jpdfium"] = jp[fname]
    if fname in jpr and jpr[fname]: outs["jpdfiumR"] = jpr[fname]
    for eng, txt in outs.items():
        seq, char = metrics(m["expected"], txt)
        rows.append((fname, eng, seq, char, "".join(c for c in txt if not c.isspace())[:40]))
        print(f"{fname:34} {m['expected'][:26]!r:28} {eng:8} {seq:6.1f} {char:6.1f}  {rows[-1][4]!r}")
json.dump([{"file":a,"engine":b,"seq":round(c,1),"char":round(d,1)} for a,b,c,d,_ in rows],
          open(os.path.join(BASE, "recall.json"), "w"), indent=1)
