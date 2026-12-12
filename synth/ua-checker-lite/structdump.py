#!/usr/bin/env python3
"""Dump PDF structure tree (StructTreeRoot traversal) + catalog tagging facts.
Usage: structdump.py FILE.pdf [FILE2.pdf ...]
Uses pikepdf. Prints: catalog /Lang, /MarkInfo, /ViewerPreferences, /StructTreeRoot
traversal with indent, S, Alt, Lang, Pg/MCID kids, RoleMap, ParentTree keys,
page /StructParents, and content-stream marked-content operators (BDC/BMC/EMC counts).
"""
import sys
import pikepdf


def s(v):
    try:
        return str(v)
    except Exception:
        return repr(v)


def dump_elem(obj, depth, lines, seen):
    ind = "  " * depth
    try:
        oid = f"{obj.objgen}" if hasattr(obj, "objgen") else "?"
    except Exception:
        oid = "?"
    if id(obj) in seen and depth > 0:
        lines.append(f"{ind}<ref-loop {oid}>")
        return
    seen = seen | {id(obj)}
    if isinstance(obj, pikepdf.Name):
        lines.append(f"{ind}MCID/Name {obj}")
        return
    if isinstance(obj, pikepdf.Array):
        for i, c in enumerate(obj):
            lines.append(f"{ind}[{i}]")
            dump_elem(c, depth + 1, lines, seen)
        return
    if isinstance(obj, pikepdf.Dictionary):
        typ = obj.get("/Type", "")
        st = obj.get("/S", "")
        alt = obj.get("/Alt", None)
        lang = obj.get("/Lang", None)
        e = obj.get("/E", None)
        extra = []
        if alt is not None:
            extra.append(f"Alt={s(alt)!r}")
        if lang is not None:
            extra.append(f"Lang={s(lang)!r}")
        if e is not None:
            extra.append(f"E={s(e)!r}")
        lines.append(f"{ind}{typ or '(no Type)'} S={s(st) if st else '-'} obj={oid} " + " ".join(extra))
        k = obj.get("/K", None)
        if k is not None:
            if isinstance(k, pikepdf.Array):
                for c in k:
                    dump_elem(c, depth + 1, lines, seen)
            else:
                dump_elem(k, depth + 1, lines, seen)
        return
    if isinstance(obj, pikepdf.Integer):
        lines.append(f"{ind}MCID {obj}")
        return
    lines.append(f"{ind}{type(obj).__name__} {s(obj)}")


def marked_ops(pdf):
    counts = {"BDC": 0, "BMC": 0, "EMC": 0, "MP": 0, "DP": 0}
    snippets = []
    for i, page in enumerate(pdf.pages):
        try:
            data = page.read_contents() if hasattr(page, "read_contents") else b""
        except Exception:
            continue
        # pikepdf: parse content stream properly
        try:
            ops = list(pikepdf.parse_content_stream(page))
            for operands, operator in ops:
                op = str(operator)
                if op in counts:
                    counts[op] += 1
                    if len(snippets) < 12:
                        snippets.append(f"p{i+1} {operands} {op}")
        except Exception as ex:
            snippets.append(f"p{i+1} parse-error {ex}")
    return counts, snippets


def dump(path):
    pdf = pikepdf.open(path)
    root = pdf.Root
    print(f"== {path} pages={len(pdf.pages)}")
    print(f"  Catalog /Lang = {s(root.get('/Lang')) if '/Lang' in root else '(absent)'}")
    mi = root.get("/MarkInfo")
    print(f"  /MarkInfo = {dict(mi) if isinstance(mi, pikepdf.Dictionary) else mi}")
    vp = root.get("/ViewerPreferences")
    print(f"  /ViewerPreferences = {dict(vp) if isinstance(vp, pikepdf.Dictionary) else vp}")
    print(f"  /PageMode = {root.get('/PageMode')}")
    try:
        print(f"  Info /Title = {pdf.docinfo.get('/Title')!r} /Lang(info n/a)")
    except Exception as ex:
        print(f"  docinfo error {ex}")
    if "/StructTreeRoot" not in root:
        print("  StructTreeRoot: ABSENT (untagged)")
        c, sn = marked_ops(pdf)
        print(f"  content marked-content ops: {c}")
        for x in sn:
            print(f"    {x}")
        pdf.close()
        return
    str_root = root.StructTreeRoot
    rm = str_root.get("/RoleMap")
    print(f"  RoleMap = {dict(rm) if isinstance(rm, pikepdf.Dictionary) else rm}")
    pt = str_root.get("/ParentTree")
    if isinstance(pt, pikepdf.Dictionary):
        nums = pt.get("/Nums")
        print(f"  ParentTree /Nums = {s(nums)[:600]}")
        print(f"  ParentTreeNextKey = {pt.get('/ParentTreeNextKey')}")
    lines = []
    dump_elem(str_root, 0, lines, set())
    for ln in lines:
        print("  " + ln)
    for i, page in enumerate(pdf.pages):
        print(f"  page{i+1} /StructParents = {page.get('/StructParents')}")
    c, sn = marked_ops(pdf)
    print(f"  content marked-content ops: {c}")
    for x in sn:
        print(f"    {x}")
    pdf.close()


if __name__ == "__main__":
    for p in sys.argv[1:]:
        dump(p)
