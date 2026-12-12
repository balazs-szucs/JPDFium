#!/usr/bin/env python3
"""After fill+save: pikepdf truth of terminal /V (resolved via field dict itself, NOT kid),
per-widget /AS + AP state/text. Usage: check_saved.py saved.pdf [field ...]"""
import pikepdf, sys, json
pdf=pikepdf.open(sys.argv[1]); want=set(sys.argv[2:])
def s(v):
    if v is None: return ""
    if isinstance(v,pikepdf.Name): return str(v)[1:]
    if isinstance(v,pikepdf.Array): return [s(x) for x in v]
    return str(v)
def inh(o,k):
    while o is not None:
        if k in o: return o[k]
        o=o.get("/Parent")
    return None
def ap_info(w):
    if "/AP" not in w: return "noAP"
    n=w.AP.get("/N")
    if n is None: return "AP/noN"
    if isinstance(n,pikepdf.Dictionary):
        out={}
        for k in n.keys():
            try: data=n[k].read_bytes().decode("latin1")
            except Exception as e: data=f"<{e}>"
            out[str(k)]=data[:120].replace("\n"," ")
        return out
    try: return "stream:"+n.read_bytes().decode("latin1")[:160]
    except Exception as e: return f"stream<err {e}>"
def walk(o,prefix):
    t=o.get("/T"); name=f"{prefix}.{t}" if prefix and t else (str(t) if t else prefix)
    kids=list(o.get("/Kids",[])) if "/Kids" in o else []
    nonw=[k for k in kids if str(k.get("/Subtype",""))!="/Widget"]
    if nonw:
        for k in nonw: yield from walk(k,name)
        return
    widgets=[k for k in kids if str(k.get("/Subtype",""))=="/Widget"] or ([o] if str(o.get("/Subtype",""))=="/Widget" else [])
    yield dict(name=name, FT=s(inh(o,"/FT")), Vdirect=s(o.get("/V")), Vresolved=s(inh(o,"/V")),
        DV=s(inh(o,"/DV")), I=s(o.get("/I") if "/I" in o else inh(o,"/I")),
        kidVs=[s(w.get("/V")) if "/V" in w else "<absent>" for w in widgets],
        AS=[s(w.get("/AS")) for w in widgets], AP=[ap_info(w) for w in widgets],
        NeedApp=str(pdf.Root.AcroForm.get("/NeedAppearances")) if "/AcroForm" in pdf.Root else "?")
out=[]
for f in pdf.Root.AcroForm.Fields: out+=list(walk(f,""))
for r in out:
    if want and r["name"] not in want: continue
    print(json.dumps(r))
print("TOTAL",len(out))
