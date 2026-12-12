#!/usr/bin/env python3
"""Independent truth: walk AcroForm Fields, resolve inherited FT/V/DV/Ff/Opt/I, count widgets."""
import pikepdf, sys, json
pdf=pikepdf.open(sys.argv[1] if len(sys.argv)>1 else "zoo/zoo.pdf")
def inh(obj,key):
    o=obj
    while o is not None:
        if key in o: return o[key]
        o=o.get("/Parent")
    return None
def s(v):
    if v is None: return ""
    if isinstance(v, pikepdf.Name): return str(v)[1:]
    if isinstance(v, pikepdf.Array): return [s(x) for x in v]
    return str(v)
def walk(obj,prefix,page_of_widget):
    t=obj.get("/T"); name=f"{prefix}.{t}" if prefix and t else (str(t) if t else prefix)
    kids=obj.get("/Kids")
    is_widget = str(obj.get("/Subtype",""))=="/Widget"
    if kids is None or (is_widget and kids is None) or (kids is not None and len(kids)>0 and str(kids[0].get("/Subtype",""))!="/Widget" if False else False):
        pass
    kid_list=list(kids) if kids is not None else []
    widget_kids=[k for k in kid_list if str(k.get("/Subtype",""))=="/Widget"]
    nonwidget=[k for k in kid_list if str(k.get("/Subtype",""))!="/Widget"]
    if nonwidget:
        for k in nonwidget: yield from walk(k,name,page_of_widget)
        return
    widgets = widget_kids if widget_kids else ([obj] if is_widget else [])
    yield dict(name=name, FT=s(inh(obj,"/FT")), V=s(inh(obj,"/V")), DV=s(inh(obj,"/DV")),
        Ff=int(inh(obj,"/Ff") or 0), Opt=s(inh(obj,"/Opt")), I=s(inh(obj,"/I")),
        widgets=len(widgets), AS=[s(w.get("/AS")) for w in widgets],
        APkeys=[sorted([str(k) for k in w.AP.N.keys()]) if "/AP" in w and "/N" in w.AP and isinstance(w.AP.N, pikepdf.Dictionary) else ("stream" if "/AP" in w else "none") for w in widgets])
wpage={}
for pi,page in enumerate(pdf.pages):
    for a in page.get("/Annots",[]):
        wpage[id(a)]=pi
fields=list(pdf.Root.AcroForm.Fields)
out=[]
for f in fields: out+=list(walk(f,"",wpage))
print(json.dumps(out,indent=1))
print(f"TOTAL terminal={len(out)} widgets={sum(x['widgets'] for x in out)}")
