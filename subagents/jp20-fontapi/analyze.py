#!/usr/bin/env python3
"""Compare probe.tsv (Java wrapper APIs) vs pdffonts truth (+ qpdf qdf flags for crafted)."""
import subprocess, pathlib, re, sys, collections, json

ROOT = pathlib.Path(__file__).resolve().parent.parent.parent
CASES = ROOT / "subagents/jp20-fontapi/cases"
RES = ROOT / "jpdfium/src/test/resources"
probe = (ROOT / "subagents/jp20-fontapi/out/probe.tsv").read_text().splitlines()

def parse_kv(fields):
    d = {}
    for f in fields:
        if "=" in f:
            k, v = f.split("=", 1); d[k] = v
    return d

audit, inventory, auditall = collections.defaultdict(list), collections.defaultdict(list), collections.defaultdict(list)
openerr = {}
meta = []
for line in probe:
    f = line.split("\t")
    if f[0] == "audit" and len(f) >= 3: audit[f[1]].append((f[2], parse_kv(f[3:])))
    elif f[0] == "inventory" and len(f) >= 3: inventory[f[1]].append((f[2], parse_kv(f[3:])))
    elif f[0] == "auditAll" and len(f) >= 3: auditall[f[1]].append((f[2], parse_kv(f[3:])))
    elif f[0] == "open": openerr[f[1]] = f[2:]
    elif f[0] in ("mode", "std14", "fontname", "fonttype", "embedMissing.std14", "embedMissing.std14.proof",
                  "embedMissing.missing", "classify.arial", "subset.arial", "embedSubset.nonretain",
                  "classify.garbage", "classify.null", "subset.emptyCps", "register", "register.afterClear",
                  "embedMissing.std14.afterAuditAll", "embedMissing.std14.afterInventory", "corpus"):
        meta.append(line)

def pdffonts(path):
    try:
        r = subprocess.run(["pdffonts", str(path)], capture_output=True, text=True, timeout=60)
    except Exception as e:
        return None
    rows = []
    for line in r.stdout.splitlines()[2:]:
        m = re.match(r"^(.*?)\s{2,}(\S+(?: \S+)?)\s{2,}(\S+)\s+(yes|no)\s+(yes|no)\s+(yes|no)\s+(\d+)\s+(\d+)\s*$", line.strip())
        if not m:
            parts = line.rsplit(None, 6)
            if len(parts) == 7: rows.append((parts[0], parts[1], parts[3] == "yes"))
            continue
        rows.append((m.group(1).strip(), m.group(2).strip(), m.group(4) == "yes", int(m.group(7))))
    return rows

def relkey(kind, path):
    if kind == "case": return "case:" + path.name
    return "res:" + path.relative_to(RES).as_posix()

files = []
for p in sorted(RES.rglob("*.pdf")): files.append(("res", p))
for p in sorted(CASES.glob("*.pdf")): files.append(("case", p))

stats = collections.Counter()
mismatch = []
for kind, p in files:
    key = relkey(kind, p)
    pf = pdffonts(p)
    if pf is None:
        stats["pdffonts_fail"] += 1; continue
    pf_names = collections.Counter(n for n, *_ in pf)
    inv_names = collections.Counter(n for n, _ in inventory.get(key, []))
    aud_names = collections.Counter(n for n, _ in audit.get(key, []))
    aa_names = collections.Counter(n for n, _ in auditall.get(key, []))
    stats["docs"] += 1
    stats["pfFonts"] += sum(pf_names.values()); stats["invFonts"] += sum(inv_names.values())
    stats["audFonts"] += sum(aud_names.values()); stats["aaFonts"] += sum(aa_names.values())
    # name coverage (multiset intersection)
    for label, got in (("inv", inv_names), ("audit", aud_names), ("auditAll", aa_names)):
        inter = sum((pf_names & got).values())
        stats[f"{label}_nameHit"] += inter
        stats[f"{label}_nameMiss"] += sum(pf_names.values()) - inter
        stats[f"{label}_nameExtra"] += sum(got.values()) - inter
        if kind == "case" or (pf_names - got) or (got - pf_names):
            if kind == "case":
                mismatch.append(f"CASE {key} {label}: pf={dict(pf_names)} got={dict(got)}")
    inv_by = {}
    for n, d in inventory.get(key, []): inv_by.setdefault(n, []).append(d.get("emb") == "true")
    aud_by = {}
    for n, d in audit.get(key, []): aud_by.setdefault(n, []).append(d.get("emb") == "true")
    aa_by = {}
    for n, d in auditall.get(key, []): aa_by.setdefault(n, []).append(d.get("emb") == "true")
    pf_by = collections.defaultdict(list)
    for n, t, e, *rest in pf: pf_by[n].append(e)
    for n, embs in pf_by.items():
        for label, mp in (("inv", inv_by), ("audit", aud_by), ("auditAll", aa_by)):
            if n in mp:
                if set(mp[n]) == set(embs): stats[f"{label}_embAgree"] += 1
                else:
                    stats[f"{label}_embDisagree"] += 1
                    if kind == "case": mismatch.append(f"CASE-EMB {key} {label} {n}: pf={embs} got={mp[n]}")
                stats[f"{label}_embComparedPairs"] += 1
    if kind == "case":
        mismatch.append(f"CASE-DETAIL {key} pf={pf} inv={inventory.get(key)} aud={audit.get(key)} aa={auditall.get(key)}")

print("== STATS ==")
for k in sorted(stats): print(k, stats[k])
def pct(a, b): return f"{100*a/b:.1f}%" if b else "-"
print(f"inventory name coverage vs pdffonts: {pct(stats['inv_nameHit'], stats['pfFonts'])} ({stats['inv_nameHit']}/{stats['pfFonts']}) extra={stats['inv_nameExtra']}")
print(f"audit name coverage vs pdffonts:      {pct(stats['audit_nameHit'], stats['pfFonts'])} ({stats['audit_nameHit']}/{stats['pfFonts']}) extra={stats['audit_nameExtra']}")
print(f"auditAll name coverage vs pdffonts:   {pct(stats['auditAll_nameHit'], stats['pfFonts'])} ({stats['auditAll_nameHit']}/{stats['pfFonts']}) extra={stats['auditAll_nameExtra']}")
for l in ("inv", "audit", "auditAll"):
    print(f"{l} emb agree: {pct(stats[l+'_embAgree'], stats[l+'_embComparedPairs'])} ({stats[l+'_embAgree']}/{stats[l+'_embComparedPairs']}) disagree={stats[l+'_embDisagree']}")
print("open errors:", len(openerr))
for k, v in list(openerr.items())[:10]: print(" OPENERR", k, v[:2])
print("\n== META ==")
for l in meta: print(l)
print("\n== CASE MISMATCHES ==")
for l in mismatch: print(l)
print("\n== SUBTYPE PAIRS (inventory subtype -> pdffonts type) ==")
pairs = collections.Counter()
for kind, p in files:
    key = relkey(kind, p); pf = pdffonts(p)
    if not pf: continue
    pf_by = collections.defaultdict(list)
    for n, t, e, *r in pf: pf_by[n].append(t)
    for n, d in inventory.get(key, []):
        for t in pf_by.get(n, ["<none>"]): pairs[(d.get("sub"), t)] += 1
for k, v in sorted(pairs.items(), key=lambda x: -x[1]): print(v, k)
