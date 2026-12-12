#!/usr/bin/env python3
"""Join probe.tsv (extraction) + scan_out.tsv (byte channels) into matrix.tsv."""
import os, re, csv

HERE = os.path.dirname(os.path.abspath(__file__))

probe = {}
with open(os.path.join(HERE, "out", "probe.tsv")) as fh:
    for row in csv.DictReader(fh, delimiter="\t"):
        probe[(row["pdf"], row["op"], row["phase"], row["canary"])] = row

scan = {}
with open(os.path.join(HERE, "scan_out.tsv")) as fh:
    for line in fh:
        parts = line.rstrip("\n").split("\t")
        if parts[0] == "file" or len(parts) < 10:
            continue
        fname, canary = parts[0], parts[1]
        m = re.match(r"(.+)__(.+)\.pdf$", fname)
        if not m:
            continue
        base, op = m.group(1) + ".pdf", m.group(2)
        scan[(base, op, canary)] = parts[2:11]

OPS = ["region_default", "region_sanitize", "words_default", "words_sanitize",
       "pattern_default", "markcommit_default", "apply_default", "inrect_default",
       "inc_words", "inc_region", "inc_pattern", "inc_markcommit", "inc_apply",
       "inc_inrect", "pdfredactor_meta_sanitize", "pdfredactor_incremental",
       "apply_preexisting_default", "apply_preexisting_sanitize",
       "inc_apply_preexisting", "inc_apply_fileopen", "inc_apply1_fileopen"]

def verdict(pdf, op, canary):
    pr = probe.get((pdf, op, "after", canary))
    sc = scan.get((pdf, op, canary))
    note = (pr["note"] if pr else "")
    if pr is None and sc is None:
        return "NO-OP(no file/row)", "-", note[:120]
    ext = pr["extractHit"] if pr else "?"
    keeper = pr["keeperHit"] if pr else "?"
    channels = ""
    surv = []
    if sc:
        names = ["raw", "inflated", "objects", "hexascii", "utf16be", "cmap", "tjjoined", "orphan"]
        channels = ",".join(n for n, v in zip(names, sc) if v == "1") or "-"
        if any(v == "1" for v in sc):
            surv.append("bytes:" + channels)
    if ext == "1":
        surv.append("extract")
    if "EX=" in note:
        ex = re.search(r"EX=([\w.]+)", note)
        return f"ERROR({ex.group(1) if ex else '?'})", channels, note[:160]
    if surv:
        v = "SURVIVOR(" + "+".join(surv) + ")"
    elif sc is None:
        v = "REFUSED/no-output"
    else:
        v = "clean"
    return v, channels, note[:160]

rows = []
with open(os.path.join(HERE, "canaries.tsv")) as fh:
    next(fh)
    for line in fh:
        p = line.rstrip("\n").split("\t")
        rows.append(p)

with open(os.path.join(HERE, "matrix.tsv"), "w") as out:
    out.write("pdf\tcanary\tchannel\top\tverdict\tbyteChannels\textractHit\tkeeperHit\tnote\n")
    for r in rows:
        pdf, canary, channel = r[0], r[1], r[2]
        before = probe.get((pdf, "before", "before", canary))
        out.write(f"{pdf}\t{canary}\t{channel}\tBEFORE\t"
                  f"extractHit={before['extractHit'] if before else '?'}"
                  f"\tkeeperHit={before['keeperHit'] if before else '?'}\t\t\t\n")
        for op in OPS:
            v, ch, note = verdict(pdf, op, canary)
            pr = probe.get((pdf, op, "after", canary))
            out.write(f"{pdf}\t{canary}\t{channel}\t{op}\t{v}\t{ch}\t"
                      f"{pr['extractHit'] if pr else ''}\t{pr['keeperHit'] if pr else ''}\t{note}\n")

print("wrote matrix.tsv")
from collections import Counter
c = Counter()
with open(os.path.join(HERE, "matrix.tsv")) as fh:
    next(fh)
    for line in fh:
        p = line.rstrip("\n").split("\t")
        if len(p) > 4:
            c[p[4].split("(")[0]] += 1
print(c)
