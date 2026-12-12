#!/usr/bin/env python3
"""Coverage deduped by font object; plus join-bug/sentinel impact counts."""
import subprocess, pathlib, re, collections

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
CASES = ROOT / "subagents/jp20-fontapi/cases"
RES = ROOT / "jpdfium/src/test/resources"
probe = (ROOT / "subagents/jp20-fontapi/out/probe-postfix.tsv").read_text().splitlines()

def parse_kv(fields):
    d = {}
    for f in fields:
        if "=" in f:
            k, v = f.split("=", 1); d[k] = v
    return d

audit, inventory, auditall = collections.defaultdict(list), collections.defaultdict(list), collections.defaultdict(list)
for line in probe:
    f = line.split("\t")
    if f[0] == "audit" and len(f) >= 3: audit[f[1]].append((f[2], parse_kv(f[3:])))
    elif f[0] == "inventory" and len(f) >= 3: inventory[f[1]].append((f[2], parse_kv(f[3:])))
    elif f[0] == "auditAll" and len(f) >= 3: auditall[f[1]].append((f[2], parse_kv(f[3:])))

def pdffonts(path):
    try:
        r = subprocess.run(["pdffonts", str(path)], capture_output=True, text=True, timeout=60)
    except Exception:
        return None
    objs = {}
    for line in r.stdout.splitlines()[2:]:
        m = re.match(r"^(.*?)\s{2,}(\S+(?: \S+)?)\s{2,}(\S+)\s+(yes|no)\s+(yes|no)\s+(yes|no)\s+(\d+)\s+(\d+)\s*$", line.strip())
        if not m: continue
        oid = m.group(7) + " " + m.group(8)
        objs[oid] = (m.group(1).strip(), m.group(2).strip(), m.group(4) == "yes")
    return objs

files = [("res", p) for p in sorted(RES.rglob("*.pdf"))] + [("case", p) for p in sorted(CASES.glob("*.pdf"))]
def key_of(kind, p):
    return ("case:" + p.name) if kind == "case" else ("res:" + p.relative_to(RES).as_posix())

stats = collections.Counter()
miss_docs, extra_docs, emb_dis = [], [], []
join_bug = size_leak = weight0 = flags0_res = 0
join_examples = []
for kind, p in files:
    key = key_of(kind, p)
    pf = pdffonts(p)
    if pf is None: stats["pf_fail"] += 1; continue
    stats["docs"] += 1
    pf_objs = list(pf.values())
    stats["pfObjFonts"] += len(pf_objs)
    inv = inventory.get(key, []); aud = audit.get(key, []); aa = auditall.get(key, [])
    stats["invFonts"] += len(inv); stats["audFonts"] += len(aud); stats["aaFonts"] += len(aa)
    def byname(rows): 
        m = collections.defaultdict(list)
        for n, d in rows: m[n].append(d)
        return m
    invm, audm, aam = byname(inv), byname(aud), byname(aa)
    inv_objs = {(d.get("obj", "").strip()): (n, d) for n, d in inv if d.get("obj")}
    stats["invObjMatch"] += sum(1 for oid in pf if oid in inv_objs)
    stats["pfObjWithId"] += sum(1 for oid in pf if oid.isdigit())
    for label, m in (("inv", invm), ("audit", audm), ("auditAll", aam)):
        # name-object coverage: for each pf object, hit if name present in got with >= multiplicity handled by count per name capped
        got_counts = collections.Counter()
        for n, d in (inv if label=="inv" else aud if label=="audit" else aa): got_counts[n] += 1
        pf_counts = collections.Counter(n for n, t, e in pf_objs)
        hit = sum((pf_counts & got_counts).values())
        stats[f"{label}_hit"] += hit
        stats[f"{label}_miss"] += sum(pf_counts.values()) - hit
        stats[f"{label}_extra"] += sum(got_counts.values()) - hit
        if label == "inv" and pf_counts - got_counts: miss_docs.append((key, dict(pf_counts - got_counts), dict(got_counts - pf_counts)))
        if label == "inv" and got_counts - pf_counts: extra_docs.append((key, dict(got_counts - pf_counts)))
    for oid, (n, t, e) in pf.items():
        if oid in inv_objs:
            stats["invEmbCmp"] += 1
            if (inv_objs[oid][1].get("emb") == "true") == e: stats["invEmbAgree"] += 1
            else: emb_dis.append((key, n, oid, "pf", e, "inv", inv_objs[oid][1].get("emb")))
    aud_by = {}
    for n, d in aud: aud_by.setdefault(n, d)
    for n, d in aa:
        a = aud_by.get(n)
        if a is None and "+" in n: a = aud_by.get(n.split("+", 1)[1])
        if a is not None and d.get("size") == "0" and a.get("size") not in (None, "0"):
            join_bug += 1
            if len(join_examples) < 8: join_examples.append((key, n, "aaSize0", "audSize" + a.get("size", ""), "audFlags" + a.get("flags", "")),)
        if d.get("flags") == "0" and d.get("w") == "-1" and d.get("size") == "0": flags0_res += 1
    for n, d in aud:
        if d.get("emb") == "false" and d.get("size") not in (None, "0"): size_leak += 1
        if d.get("w") == "0": weight0 += 1

print("STATS"); 
for k in sorted(stats): print(k, stats[k])
def pct(a,b): return f"{100*a/b:.1f}%" if b else "-"
print(f"pf object fonts={stats['pfObjFonts']} (with objID {stats['pfObjWithId']})")
print(f"inventory name-object coverage {pct(stats['inv_hit'], stats['pfObjFonts'])} miss={stats['inv_miss']} extra={stats['inv_extra']}")
print(f"audit     name-object coverage {pct(stats['audit_hit'], stats['pfObjFonts'])} miss={stats['audit_miss']} extra={stats['audit_extra']}")
print(f"auditAll  name-object coverage {pct(stats['auditAll_hit'], stats['pfObjFonts'])} miss={stats['auditAll_miss']} extra={stats['auditAll_extra']}")
print(f"inventory objID match {stats['invObjMatch']}/{stats['pfObjWithId']}; emb agree {stats['invEmbAgree']}/{stats['invEmbCmp']}")
print(f"joinBug(aa size0 but audit size>0)={join_bug} sizeLeak(audit emb=false&size>0)={size_leak} auditWeight0={weight0} aaResOnlySentinel(flags0,w-1,size0)={flags0_res}")
print("\nJOIN EXAMPLES"); [print(x) for x in join_examples]
print("\nINV EMB DISAGREE"); [print(x) for x in emb_dis]
print("\nINV MISS DOCS (pf objects not in inventory by name-count):")
for x in miss_docs[:25]: print(x)
print("\nINV EXTRA DOCS (first 25):")
for x in extra_docs[:25]: print(x)
print(f"\nmissDocs={len(miss_docs)} extraDocs={len(extra_docs)}")
