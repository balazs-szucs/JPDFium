#!/usr/bin/env python3
"""Independent terminal-truth checker for jrel13 saved probes (pikepdf, inheritance-resolved)."""
import pikepdf, sys, json
from pikepdf import Name

def resolve(d, key):
    cur=d
    while cur is not None:
        if key in cur: return cur[key]
        cur = cur.get("/Parent")
    return None

def qual_name(d, seen=None):
    parts=[]; cur=d
    while cur is not None:
        t=cur.get("/T")
        if t is not None: parts.append(str(t))
        cur=cur.get("/Parent")
    return ".".join(reversed(parts))

def fmt(v):
    if v is None: return "<absent>"
    if isinstance(v, pikepdf.Array): return "["+",".join(fmt(x) for x in v)+"]"
    if isinstance(v, pikepdf.Name): return "/"+str(v).lstrip("/")
    return str(v)

def ap_text(w):
    ap=w.get("/AP")
    if ap is None: return "<noAP>"
    n=ap.get("/N")
    if n is None: return "<noAPN>"
    if isinstance(n, pikepdf.Stream):
        try: return "stream:"+n.read_bytes().decode("latin1", "replace")[:200].replace("\n"," ")
        except Exception as e: return f"stream-err{e}"
    # dict of states
    states=[]
    for k in n.keys():
        states.append(str(k))
    return "states:"+",".join(sorted(states))

def dump(path):
    pdf=pikepdf.Pdf.open(path)
    acro=pdf.Root.get("/AcroForm")
    print(f"FILE {path} NeedAppearances={acro.get('/NeedAppearances') if acro else '<noAcro>'} AnnotsFlattenedCheck pages={len(pdf.pages)}")
    # walk fields tree
    terminals=[]
    def walk(node, prefix=""):
        t=node.get("/T"); nm=(prefix+str(t)) if t else prefix.rstrip(".")
        kids=node.get("/Kids")
        ft=node.get("/FT") or resolve(node,"/FT")
        is_widget = str(node.get("/Subtype",""))=="/Widget"
        if kids is not None and not is_widget and any(str(k.get("/Subtype",""))!="/Widget" for k in kids):
            for k in kids:
                if str(k.get("/Subtype",""))!="/Widget": walk(k, nm+"." if nm else "")
            return
        terminals.append((nm,node))
    if acro:
        for f in acro.get("/Fields",[]): walk(f)
    for nm,node in terminals:
        V=resolve(node,"/V"); Ff=resolve(node,"/Ff"); DV=resolve(node,"/DV")
        kids=node.get("/Kids") or []
        widget_kids=[k for k in kids if str(k.get("/Subtype",""))=="/Widget"]
        widgets = widget_kids if widget_kids else ([node] if str(node.get("/Subtype",""))=="/Widget" else [])
        was=";".join(fmt(w.get("/AS"))+"/"+ap_text(w)[:80] for w in widgets) if widgets else "<nowidget>"
        print(f"  FIELD {nm} V={fmt(V)} DV={fmt(DV)} Ff={fmt(Ff)} widgets={len(widgets)} [{was}]")
    for i,page in enumerate(pdf.pages):
        ann=page.get("/Annots")
        if ann:
            for a in ann:
                print(f"  PAGE{i} annot Subtype={a.get('/Subtype')} T={a.get('/T')} AS={fmt(a.get('/AS'))} V={fmt(a.get('/V'))} AP={ap_text(a)[:80]}")

for p in sys.argv[1:]:
    dump(p)
