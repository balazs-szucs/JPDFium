#!/usr/bin/env python3
"""Generate outline/destination truth corpus with pikepdf (object-level control).

Writes cases/*.pdf + truth.json describing, per case, the exact outline tree
(objects) and named destinations as authored. Also emits per-case object dump
via pikepdf re-walk (independent read-back in dump_truth.py style below).
"""
import json, os, sys
import pikepdf
from pikepdf import Name, Dictionary, Array, String, Object

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "cases")
os.makedirs(OUT, exist_ok=True)
truth = {}

def new_pdf(npages=5):
    pdf = pikepdf.Pdf.new()
    pages = []
    for _ in range(npages):
        p = pdf.add_blank_page(page_size=(612, 792))
        pages.append(p)
    return pdf, pages

def item(pdf, title, parent):
    d = Dictionary(Title=String(title), Parent=parent)
    return pdf.make_indirect(d)

def wire_children(parent_ref, kids):
    """kids: list of item refs (already parented). Set First/Last/Next/Prev."""
    if not kids:
        return
    parent_ref.First = kids[0]
    parent_ref.Last = kids[-1]
    for i, k in enumerate(kids):
        if i > 0:
            k.Prev = kids[i - 1]
        if i < len(kids) - 1:
            k.Next = kids[i + 1]

def set_root(pdf, roots, total_count):
    outlines = Dictionary(Type=Name.Outlines, Count=total_count)
    oref = pdf.make_indirect(outlines)
    wire_children(oref, roots)
    pdf.Root.Outlines = oref
    return oref

def save(pdf, name):
    path = os.path.join(OUT, name)
    pdf.save(path, object_stream_mode=pikepdf.ObjectStreamMode.disable,
             compress_streams=False)
    pdf.close()
    return path

def page_indexes(pages):
    return {id(p): i for i, p in enumerate(pages)}

def dest_arr(page, spec):
    return Array([page.obj, *spec])

def case_deep20():
    pdf, pages = new_pdf(5)
    outlines_ref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    parent = outlines_ref
    prev = None
    chain = []
    NP = outlines_ref
    for lvl in range(20):
        it = item(pdf, f"L{lvl}", parent)
        it.Dest = dest_arr(pages[lvl % 5], [Name.Fit])
        chain.append(it)
        if lvl > 0:
            wire_children(chain[lvl - 1], [it])
        parent = it
    rootb = item(pdf, "RootB", outlines_ref)
    rootb.Dest = dest_arr(pages[4], [Name.Fit])
    for lvl in range(20):
        chain[lvl].Count = 19 - lvl if lvl < 19 else 0
    outlines_ref.First = chain[0]
    outlines_ref.Last = rootb
    chain[0].Next = rootb
    rootb.Prev = chain[0]
    outlines_ref.Count = 21
    pdf.Root.Outlines = outlines_ref
    save(pdf, "deep20.pdf")
    entries = [{"depth": i, "title": f"L{i}", "page": i % 5, "dest": ["Fit"]}
               for i in range(20)]
    entries.append({"depth": 0, "title": "RootB", "page": 4, "dest": ["Fit"]})
    truth["deep20.pdf"] = {"entries": entries, "named": []}

def case_dest_types():
    pdf, pages = new_pdf(5)
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    specs = [
        ("XYZ", pages[0], [Name.XYZ, 72, 700, 2.5]),
        ("Fit", pages[1], [Name.Fit]),
        ("FitH", pages[2], [Name.FitH, 750]),
        ("FitV", pages[3], [Name.FitV, 100]),
        ("FitR", pages[4], [Name.FitR, 10, 20, 300, 400]),
        ("FitB", pages[0], [Name.FitB]),
        ("FitBH", pages[1], [Name.FitBH, 650]),
        ("FitBV", pages[2], [Name.FitBV, 50]),
        ("XYZnulls", pages[3], [Name.XYZ, None, None, None]),
    ]
    kids = []
    entries = []
    pidx = page_indexes(pages)
    for nm, pg, spec in specs:
        it = item(pdf, nm, oref)
        it.Dest = dest_arr(pg, spec)
        kids.append(it)
        entries.append({"depth": 0, "title": nm, "page": pidx[id(pg)],
                        "dest": [str(s).lstrip("/") if isinstance(s, pikepdf.Name) else
                                 (None if s is None else float(s) if isinstance(s, float) else int(s))
                                 for s in spec]})
    wire_children(oref, kids)
    oref.Count = len(kids)
    pdf.Root.Outlines = oref
    save(pdf, "dest-types.pdf")
    truth["dest-types.pdf"] = {"entries": entries, "named": []}

def case_named():
    pdf, pages = new_pdf(5)
    tree = [
        ("ch1", pages[0], [Name.XYZ, 10, 700, 1.5]),
        ("ch2", pages[1], [Name.FitH, 720]),
        ("ch3", pages[2], [Name.FitR, 0, 100, 400, 700]),
        ("fitname", pages[3], [Name.Fit]),
        ("my dest", pages[4], [Name.FitV, 33]),
        ("章二", pages[4], [Name.XYZ, 5, 6, 0]),
        ("fitb", pages[0], [Name.FitB]),
        ("fitbh", pages[1], [Name.FitBH, 650]),
        ("fitbv", pages[2], [Name.FitBV, 50]),
        ("xyznulls", pages[3], [Name.XYZ, None, None, None]),
        ("int999", None, [Name.Fit]),
        ("intneg", None, [Name.FitH, 100]),
    ]
    names_arr = Array()
    named_truth = []
    intpages = {"int999": 999, "intneg": -5}
    pidx = page_indexes(pages)
    tree.sort(key=lambda e: e[0].encode("utf-16-be"))
    for nm, pg, spec in tree:
        names_arr.append(String(nm))
        if pg is None:
            names_arr.append(Array([intpages[nm], *spec]))
            pgindex = intpages[nm]
        else:
            names_arr.append(dest_arr(pg, spec))
            pgindex = pidx[id(pg)]
        named_truth.append({"name": nm, "page": pgindex,
                            "dest": [str(s).lstrip("/") if isinstance(s, pikepdf.Name) else
                                     (None if s is None else float(s) if isinstance(s, float) else int(s)) for s in spec],
                            "form": "nametree"})
    dests_root = Dictionary(Names=names_arr)
    pdf.Root.Names = Dictionary(Dests=pdf.make_indirect(dests_root))
    d = Dictionary()
    for nm, pg, spec in [("dict1", pages[1], [Name.XYZ, 1, 2, 3]),
                         ("dict2", pages[4], [Name.Fit]),
                         ("ch1", pages[4], [Name.Fit])]:
        d[Name("/" + nm)] = dest_arr(pg, spec)
        named_truth.append({"name": nm, "page": pidx[id(pg)],
                            "dest": [str(s).lstrip("/") if isinstance(s, pikepdf.Name) else
                                     (None if s is None else float(s) if isinstance(s, float) else int(s)) for s in spec],
                            "form": "dict", "note": "dup-of-nametree" if nm == "ch1" else ""})
    pdf.Root.Dests = d
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    kids = []
    entries = []
    def add(title, page, how):
        it = item(pdf, title, oref)
        if how == "dest-string":
            it.Dest = String("ch1")
        elif how == "dest-name":
            it.Dest = Name("/ch2")
        elif how == "goto-string":
            it.A = Dictionary(Type=Name.Action, S=Name.GoTo, D=String("ch3"))
        elif how == "goto-explicit":
            it.A = Dictionary(Type=Name.Action, S=Name.GoTo,
                              D=dest_arr(pages[3], [Name.XYZ, 9, 9, 9]))
        elif how == "dest-dictobj":
            it.Dest = String("dict2")
        kids.append(it)
        entries.append({"depth": 0, "title": title, "page": page, "how": how})
    add("ND-dest-string", 0, "dest-string")
    add("ND-dest-name", 1, "dest-name")
    add("ND-goto-string", 2, "goto-string")
    add("ND-goto-explicit", 3, "goto-explicit")
    add("ND-dest-dictobj", 4, "dest-dictobj")
    wire_children(oref, kids)
    oref.Count = len(kids)
    pdf.Root.Outlines = oref
    save(pdf, "namedests.pdf")
    truth["namedests.pdf"] = {"entries": entries, "named": named_truth}

def case_actions():
    pdf, pages = new_pdf(5)
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    kids, entries = [], []
    def add(title, page, setup, how):
        it = item(pdf, title, oref)
        setup(it)
        kids.append(it)
        entries.append({"depth": 0, "title": title, "page": page, "how": how})
    add("ACT-goto", 2, lambda it: it.__setitem__(Name.A, Dictionary(
        Type=Name.Action, S=Name.GoTo, D=dest_arr(pages[2], [Name.Fit]))), "goto-explicit")
    add("ACT-gotor", -1, lambda it: it.__setitem__(Name.A, Dictionary(
        Type=Name.Action, S=Name.GoToR, F=String("other.pdf"),
        D=Array([2, Name.XYZ, 0, 800, 0]))), "gotor-other.pdf-p2")
    add("ACT-gotor-named", -1, lambda it: it.__setitem__(Name.A, Dictionary(
        Type=Name.Action, S=Name.GoToR, F=String("other.pdf"), D=String("extchap"))), "gotor-named")
    add("ACT-uri", -1, lambda it: it.__setitem__(Name.A, Dictionary(
        Type=Name.Action, S=Name.URI, URI=String("https://example.org/x?y=1"))), "uri")
    add("ACT-launch", -1, lambda it: it.__setitem__(Name.A, Dictionary(
        Type=Name.Action, S=Name.Launch, F=String("reader.exe"))), "launch")
    add("ACT-gotoe", -1, lambda it: it.__setitem__(Name.A, Dictionary(
        Type=Name.Action, S=Name.GoToE, F=String("other.pdf"),
        D=dest_arr(pages[1], [Name.Fit]))), "gotoe")
    def both(it):
        it.Dest = dest_arr(pages[0], [Name.Fit])
        it.A = Dictionary(Type=Name.Action, S=Name.URI, URI=String("https://both.example/"))
    add("ACT-both-dest-and-uri", 0, both, "dest-pg1+uri-action")
    hdr = item(pdf, "ACT-header-only", oref)
    kids.append(hdr)
    child = item(pdf, "ACT-header-child", hdr)
    child.Dest = dest_arr(pages[4], [Name.Fit])
    wire_children(hdr, [child])
    hdr.Count = 1
    entries.append({"depth": 0, "title": "ACT-header-only", "page": -999, "how": "no-dest-no-action"})
    entries.append({"depth": 1, "title": "ACT-header-child", "page": 4, "how": "dest"})
    wire_children(oref, kids)
    oref.Count = len(kids) + 1
    pdf.Root.Outlines = oref
    save(pdf, "actions.pdf")
    truth["actions.pdf"] = {"entries": entries, "named": []}

def case_broken():
    pdf, pages = new_pdf(5)
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    kids, entries = [], []
    def add(title, page, setup, how):
        it = item(pdf, title, oref)
        setup(it)
        kids.append(it)
        entries.append({"depth": 0, "title": title, "page": page, "how": how})
    add("BRK-int-oob", -1, lambda it: it.__setitem__(Name.Dest, Array([999, Name.Fit])), "int-999")
    add("BRK-int-neg", -1, lambda it: it.__setitem__(Name.Dest, Array([-5, Name.Fit])), "int--5")
    nonpage = pdf.make_indirect(Dictionary(NotAPage=True))
    add("BRK-nonpage-ref", -1, lambda it: it.__setitem__(Name.Dest, Array([nonpage, Name.Fit])), "ref-to-nonpage-obj")
    orphan = pages[4]
    add("BRK-orphaned-page", -1, lambda it: it.__setitem__(Name.Dest, dest_arr(orphan, [Name.Fit])), "ref-to-removed-page")
    add("BRK-named-missing", -1, lambda it: it.__setitem__(Name.Dest, String("no-such-dest")), "named-missing")
    add("BRK-goto-missing-named", -1, lambda it: it.__setitem__(Name.A, Dictionary(
        Type=Name.Action, S=Name.GoTo, D=String("ghost"))), "goto-named-missing")
    add("BRK-empty-dest-arr", -1, lambda it: it.__setitem__(Name.Dest, Array()), "empty-array")
    add("BRK-dest-int-in-unknown-type", 1, lambda it: it.__setitem__(Name.Dest, Array([pages[1].obj, Name.Bogus])), "unknown-viewtype")
    add("BRK-ok-control", 1, lambda it: it.__setitem__(Name.Dest, dest_arr(pages[1], [Name.Fit])), "ok")
    wire_children(oref, kids)
    oref.Count = len(kids)
    pdf.Root.Outlines = oref
    del pdf.pages[4]
    save(pdf, "broken.pdf")
    truth["broken.pdf"] = {"entries": entries, "named": []}

def case_count_lies():
    pdf, pages = new_pdf(5)
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    def parent(title, page, count, nkids):
        it = item(pdf, title, oref)
        it.Dest = dest_arr(pages[page], [Name.Fit])
        it.Count = count
        kids = []
        for i in range(nkids):
            c = item(pdf, f"{title}.{i}", it)
            c.Dest = dest_arr(pages[(page + i) % 5], [Name.Fit])
            kids.append(c)
        wire_children(it, kids)
        return it
    a = parent("CL-closed-lie", 0, -5, 2)
    b = parent("CL-open-lie", 1, 99, 3)
    c = parent("CL-zero-with-kids", 2, 0, 1)
    d = item(pdf, "CL-leaf-count-neg", oref)
    d.Dest = dest_arr(pages[3], [Name.Fit]); d.Count = -3
    e = item(pdf, "CL-leaf-count-pos", oref)
    e.Dest = dest_arr(pages[4], [Name.Fit]); e.Count = 7
    wire_children(oref, [a, b, c, d, e])
    oref.Count = 777
    pdf.Root.Outlines = oref
    save(pdf, "count-lies.pdf")
    entries = [
        {"depth": 0, "title": "CL-closed-lie", "page": 0, "count": -5},
        {"depth": 1, "title": "CL-closed-lie.0", "page": 0},
        {"depth": 1, "title": "CL-closed-lie.1", "page": 1},
        {"depth": 0, "title": "CL-open-lie", "page": 1, "count": 99},
        {"depth": 1, "title": "CL-open-lie.0", "page": 1},
        {"depth": 1, "title": "CL-open-lie.1", "page": 2},
        {"depth": 1, "title": "CL-open-lie.2", "page": 3},
        {"depth": 0, "title": "CL-zero-with-kids", "page": 2, "count": 0},
        {"depth": 1, "title": "CL-zero-with-kids.0", "page": 2},
        {"depth": 0, "title": "CL-leaf-count-neg", "page": 3, "count": -3},
        {"depth": 0, "title": "CL-leaf-count-pos", "page": 4, "count": 7},
    ]
    truth["count-lies.pdf"] = {"entries": entries, "named": [], "rootCount": 777}

def case_openclosed():
    pdf, pages = new_pdf(5)
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    def parent(title, page, count, childtitles):
        it = item(pdf, title, oref)
        it.Dest = dest_arr(pages[page], [Name.Fit])
        it.Count = count
        kids = []
        for ct in childtitles:
            c = item(pdf, ct, it)
            c.Dest = dest_arr(pages[page], [Name.Fit])
            kids.append(c)
        wire_children(it, kids)
        return it
    o = parent("OC-open", 0, 2, ["OC-open.1", "OC-open.2"])
    c = parent("OC-closed", 1, -2, ["OC-closed.1", "OC-closed.2"])
    ch = parent("OC-chain", 2, 2, ["OC-chain-mid"])
    mid = ch.First
    gc = item(pdf, "OC-chain-leaf", mid)
    gc.Dest = dest_arr(pages[2], [Name.Fit])
    wire_children(mid, [gc])
    mid.Count = 1
    wire_children(oref, [o, c, ch])
    oref.Count = 7
    pdf.Root.Outlines = oref
    save(pdf, "openclosed.pdf")
    entries = [
        {"depth": 0, "title": "OC-open", "page": 0, "count": 2, "state": "open"},
        {"depth": 1, "title": "OC-open.1", "page": 0},
        {"depth": 1, "title": "OC-open.2", "page": 0},
        {"depth": 0, "title": "OC-closed", "page": 1, "count": -2, "state": "closed"},
        {"depth": 1, "title": "OC-closed.1", "page": 1},
        {"depth": 1, "title": "OC-closed.2", "page": 1},
        {"depth": 0, "title": "OC-chain", "page": 2, "count": 2, "state": "open"},
        {"depth": 1, "title": "OC-chain-mid", "page": 2, "count": 1, "state": "open"},
        {"depth": 2, "title": "OC-chain-leaf", "page": 2},
    ]
    truth["openclosed.pdf"] = {"entries": entries, "named": [], "rootCount": 7}

def case_unicode():
    pdf, pages = new_pdf(5)
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    titles = [
        "第十二章 概览",
        "Emoji 🎉🔥 test",
        "العربية عنوان",
        "e\u0301 combining",
        "Ñoño - dash ‘quotes’",
        "",
        "Tab\tand newline\ninside",
        "日本語テスト・タイトル",
        "Long " + "x" * 400,
        "Ωμέγα αλφα",
    ]
    kids = []
    entries = []
    for i, t in enumerate(titles):
        it = item(pdf, t, oref)
        it.Dest = dest_arr(pages[i % 5], [Name.Fit])
        kids.append(it)
        entries.append({"depth": 0, "title": t, "page": i % 5})
    wire_children(oref, kids)
    oref.Count = len(kids)
    pdf.Root.Outlines = oref
    save(pdf, "unicode.pdf")
    truth["unicode.pdf"] = {"entries": entries, "named": []}

def case_cycle():
    pdf, pages = new_pdf(3)
    oref = pdf.make_indirect(Dictionary(Type=Name.Outlines))
    a = item(pdf, "CY-A", oref); a.Dest = dest_arr(pages[0], [Name.Fit])
    b = item(pdf, "CY-B", a);    b.Dest = dest_arr(pages[1], [Name.Fit])
    a.First = b; a.Last = b; a.Count = 1
    b.First = a; b.Last = a; b.Count = 1
    sib = item(pdf, "CY-sibling", oref); sib.Dest = dest_arr(pages[2], [Name.Fit])
    sib.Next = sib
    oref.First = a; oref.Last = sib; a.Next = sib; sib.Prev = a
    oref.Count = 3
    pdf.Root.Outlines = oref
    save(pdf, "cycle.pdf")
    truth["cycle.pdf"] = {"entries": [
        {"depth": 0, "title": "CY-A", "page": 0, "note": "First-cycle to CY-B"},
        {"depth": 1, "title": "CY-B", "page": 1, "note": "First cycles back to CY-A"},
        {"depth": 0, "title": "CY-sibling", "page": 2, "note": "Next self-loop"},
    ], "named": []}

if __name__ == "__main__":
    for fn in [case_deep20, case_dest_types, case_named, case_actions,
               case_broken, case_count_lies, case_openclosed, case_unicode,
               case_cycle]:
        fn()
        print("built", fn.__name__)
    with open(os.path.join(OUT, "..", "truth.json"), "w", encoding="utf-8") as f:
        json.dump(truth, f, ensure_ascii=False, indent=1)
    print("truth.json written,", len(truth), "cases")
