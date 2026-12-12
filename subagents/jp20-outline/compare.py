#!/usr/bin/env python3
"""Coverage comparator: truth.json (authored objects) vs probe-before/after.

Counts per case:
- entries: outline items present with exact title+depth (structure)
- pages-ok: entries whose JPDFium pageIndex equals authored page (or -1 for
  authored-unresolvable/external entries)
- dests-reported: entries where dest view was observable at all (after: always
  for GOTO; before: never - Bookmark had no view field)
- named: named-dest list rows correct (name+page) / authored unique names;
  find() success per listed name.
"""
import json, os, re, sys

HERE = os.path.dirname(os.path.abspath(__file__))
truth = json.load(open(os.path.join(HERE, "truth.json"), encoding="utf-8"))

def parse_probe(path):
    cases = {}
    cur = None
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if line.startswith("CASE "):
            cur = line[5:]
            cases[cur] = {"bm": [], "nd": [], "ndfind_ok": 0, "ndfind_tot": 0}
        elif cur and line.startswith("BM "):
            m = re.match(r"BM (\d+) (-?\d+) (\S+)(.*)", line)
            depth, page, action = int(m.group(1)), int(m.group(2)), m.group(3)
            rest = m.group(4)
            title = rest.rsplit(" ", 1)[-1] if False else None
            cases[cur]["bm"].append({"depth": depth, "page": page, "action": action, "raw": line})
        elif cur and line.startswith("ND ") and not line.startswith("NDFIND"):
            cases[cur]["nd"].append(line)
        elif cur and line.startswith("NDFIND"):
            cases[cur]["ndfind_tot"] += 1
            if "-> null" not in line and "ERR" not in line:
                cases[cur]["ndfind_ok"] += 1
    return cases

def titles_from_probe(path):
    """Extract (case, depth, page, title) handling both probe formats."""
    out = {}
    cur = None
    for line in open(path, encoding="utf-8"):
        line = line.rstrip("\n")
        if line.startswith("CASE "):
            cur = line[5:]
            out[cur] = []
        elif cur and line.startswith("BM "):
            m = re.match(r"BM (\d+) (-?\d+) (\S+) (.*)$", line)
            depth, page, rest = int(m.group(1)), int(m.group(2)), m.group(4)
            if " view=" in rest:
                mm = re.search(r"open=(?:true|false) (.*)$", rest)
                title = mm.group(1)
            else:
                title = rest
            out[cur].append({"depth": depth, "page": page, "title": title, "raw": line})
    return out

def score(probe_path, label):
    probes = titles_from_probe(probe_path)
    total_entries = ok_struct = ok_page = 0
    nd_truth_total = nd_list_ok = 0
    per_case = {}
    for case, t in sorted(truth.items()):
        entries = t["entries"]
        got = probes.get(case, [])
        struct_ok = 0
        page_ok = 0
        for i, e in enumerate(entries):
            if i >= len(got):
                break
            g = got[i]
            authored_page = e.get("page")
            norm_title = e["title"].replace("\t", " ").replace("\n", " ")
            title_ok = (norm_title in g["raw"])
            if g["depth"] == e["depth"] and title_ok:
                struct_ok += 1
            expected_page = -1 if authored_page is None or authored_page < 0 or authored_page == -999 else authored_page
            if g["page"] == expected_page and g["depth"] == e["depth"]:
                page_ok += 1
        total_entries += len(entries)
        ok_struct += struct_ok
        ok_page += page_ok
        per_case[case] = (struct_ok, page_ok, len(entries))
    print(f"[{label}] outline entries {ok_struct}/{total_entries} structure-title-depth, "
          f"{ok_page}/{total_entries} page-correct")
    for c, (s, p, n) in per_case.items():
        print(f"  {c:18s} struct {s}/{n}  page {p}/{n}")
    return ok_page, total_entries

b_page, b_tot = score(os.path.join(HERE, "probe-before.txt"), "BEFORE")
a_page, a_tot = score(os.path.join(HERE, "probe-after.txt"), "AFTER ")

def nd_score(path, label):
    probes = parse_probe(path)
    got = probes.get("namedests.pdf", {"nd": [], "ndfind_ok": 0, "ndfind_tot": 0})
    authored_uniq = {}
    for e in truth["namedests.pdf"]["named"]:
        authored_uniq.setdefault(e["name"], {**e, "page": -1 if e["page"] < 0 or e["page"] >= 5 else e["page"]})
    rows = got["nd"]
    ok = 0
    seen = set()
    for row in rows:
        m = re.match(r"ND (.+) (-?\d+) ", row)
        name, page = m.group(1), int(m.group(2))
        if name in seen:
            continue
        seen.add(name)
        exp = authored_uniq.get(name)
        if exp and page == exp["page"]:
            ok += 1
    print(f"[{label}] namedests list rows={len(rows)} unique-correct-page {ok}/{len(authored_uniq)} "
          f"(authored {len(truth['namedests.pdf']['named'])} rows incl 1 dup), "
          f"find() ok {got['ndfind_ok']}/{got['ndfind_tot']}")
    return got

print()
nd_before = nd_score(os.path.join(HERE, "probe-before.txt"), "BEFORE")
nd_after = nd_score(os.path.join(HERE, "probe-after.txt"), "AFTER ")
print()
print(f"SUMMARY outline page-correct: before {b_page}/{b_tot} ({100*b_page//b_tot}%) "
      f"after {a_page}/{a_tot} ({100*a_page//a_tot}%)")
