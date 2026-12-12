#!/usr/bin/env python3
"""Generate form zoo PDF (pikepdf) + truth.json. Truth resolved by inheritance here."""
import pikepdf, json, os, sys
from pikepdf import Name, Dictionary, Array, Stream

out_dir = sys.argv[1] if len(sys.argv)>1 else "zoo"
os.makedirs(out_dir, exist_ok=True)
pdf = pikepdf.Pdf.new()
p1 = pdf.add_blank_page(page_size=(612,792))
p2 = pdf.add_blank_page(page_size=(612,792))
font = pdf.make_indirect(Dictionary(Type=Name.Font, Subtype=Name.Type1, BaseFont=Name.Helvetica, Encoding=Name.WinAnsiEncoding))
DA = "/Helv 12 Tf 0 g"
truth=[]
def stream_text(text,w,h):
    content = f"BT /Helv 12 Tf 0 0 Td ({text}) Tj ET".encode()
    s = pdf.make_indirect(Stream(pdf, content, Type=Name.XObject, Subtype=Name.Form,
        BBox=Array([0,0,w,h]), Resources=Dictionary(Font=Dictionary(Helv=font))))
    return s
def stream_rect(label,w,h):
    content = f"0 0 {w} {h} re S BT /Helv 8 Tf 0 0 Td ({label}) Tj ET".encode()
    return pdf.make_indirect(Stream(pdf, content, Type=Name.XObject, Subtype=Name.Form,
        BBox=Array([0,0,w,h]), Resources=Dictionary(Font=Dictionary(Helv=font))))
def ap_tx(text,w,h):
    d=Dictionary(); d[Name.N]=stream_text(text,w,h); return d
def ap_btns(states,w,h):
    inner=Dictionary()
    for k in states: inner[Name("/"+(k or "On"))]=stream_rect(k,w,h)
    d=Dictionary(); d[Name.N]=inner; return d
def ap_ch(text,w,h):
    d=Dictionary(); d[Name.N]=stream_text(text,w,h); return d

annots1=[]; annots2=[]
fields_top=[]
y=700
def rect(w=200,h=20):
    global y
    r=[50,y-w*0+0,50+w,y+h]
    y-=30
    return [50, r[1], 50+w, r[1]+h] if False else None

cur=[720]
def alloc(w=200,h=20):
    cur[0]-=30
    return [50,cur[0],50+w,cur[0]+h]

def widget(rect_, parent=None, ap=None, as_=None, annot_flags=4, extra=None):
    d=Dictionary(Type=Name.Annot, Subtype=Name.Widget, Rect=Array(rect_), F=annot_flags, Border=Array([0,0,0]))
    if parent is not None: d[Name.Parent]=parent
    if ap is not None: d[Name.AP]=ap
    if as_ is not None: d[Name.AS]=Name("/"+as_)
    if extra:
        for k,v in extra.items(): d[Name("/"+k.lstrip("/"))]=v
    return pdf.make_indirect(d)

def add_truth(name,ftype,v,dv,ff,widgets,page,note):
    truth.append(dict(name=name,type=ftype,V=v,DV=dv,Ff=ff,widgets=widgets,page=page,note=note))

r=alloc(); w=widget(r, ap=ap_tx("HelloTx",200,20), extra={"T":"txSimple","FT":Name.Tx,"V":"HelloTx","DV":"DefTx","Ff":0,"DA":DA})
annots1.append(w); fields_top.append(w)
add_truth("txSimple","Tx","HelloTx","DefTx",0,1,0,"merged field+widget")

parent=pdf.make_indirect(Dictionary(T="inherit", FT=Name.Tx, V="InheritV", DV="InheritDV", Ff=2, DA=DA))
r2=[50,700,250,720]; wk=widget(r2,parent=parent,ap=ap_tx("InheritV",200,20))
parent[Name.Kids]=Array([wk]); annots2.append(wk); fields_top.append(parent)
add_truth("inherit","Tx","InheritV","InheritDV",2,1,1,"parent FT/V/DV/Ff(required=2), bare kid on p2")

gp=pdf.make_indirect(Dictionary(T="person", FT=Name.Tx, DA=DA))
par=pdf.make_indirect(Dictionary(T="name", V="NestedVal", DV="NestedDV", Parent=gp, DA=DA))
r=alloc(); wk=widget(r,parent=par,ap=ap_tx("NestedVal",200,20))
par[Name.Kids]=Array([wk]); gp[Name.Kids]=Array([par]); annots1.append(wk); fields_top.append(gp)
add_truth("person.name","Tx","NestedVal","NestedDV",0,1,0,"nested gp T+FT, parent T+V, bare kid")

calc_aa=pdf.make_indirect(Dictionary(C=Dictionary(S=Name.JavaScript, JS=pikepdf.String("app.alert('calc')"))))
r=alloc(); w=widget(r, ap=ap_tx("42",200,20), extra={"T":"calcTotal","FT":Name.Tx,"V":"42","DV":"0","Ff":1,"DA":DA,"AA":calc_aa})
annots1.append(w); fields_top.append(w)
add_truth("calcTotal","Tx","42","0",1,1,0,"readonly Ff=1, AA/C JS calc")

r=alloc(); w=widget(r, ap=ap_tx("******",200,20), extra={"T":"passwd","FT":Name.Tx,"V":"secret123","DV":"","Ff":8192,"DA":DA})
annots1.append(w); fields_top.append(w)
add_truth("passwd","Tx","secret123","",8192,1,0,"Ff password bit14=8192")

par=pdf.make_indirect(Dictionary(T="dupTx", FT=Name.Tx, V="DupVal", DV="DupDef", DA=DA))
r=alloc(); w1=widget(r,parent=par,ap=ap_tx("DupVal",200,20))
r=alloc(); w2=widget(r,parent=par,ap=ap_tx("DupVal",200,20))
par[Name.Kids]=Array([w1,w2]); annots1+= [w1,w2]; fields_top.append(par)
add_truth("dupTx","Tx","DupVal","DupDef",0,2,0,"two kids same terminal")

orph=pdf.make_indirect(Dictionary(T="orphanTx", FT=Name.Tx, V="OrphanVal", DV="OrphanDV", DA=DA))
fields_top.append(orph)
add_truth("orphanTx","Tx","OrphanVal","OrphanDV",0,0,0,"terminal in Fields, NO widget/kids")

r=alloc(); w=widget(r, ap=ap_tx("HiddenVal",200,20), annot_flags=6, extra={"T":"hiddenTx","FT":Name.Tx,"V":"HiddenVal","DV":"","Ff":0,"DA":DA})
annots1.append(w); fields_top.append(w)
add_truth("hiddenTx","Tx","HiddenVal","",0,1,0,"widget F=6 hidden")

r=alloc(); w=widget(r, ap=ap_ch("Label B",200,20), extra={"T":"combo","FT":Name.Ch,
  "Opt":Array([Array(["EXP-A","Label A"]),Array(["EXP-B","Label B"]),"Label C"]),"V":"EXP-B","I":Array([1]),"DV":"EXP-A","Ff":131072,"DA":DA})
annots1.append(w); fields_top.append(w)
add_truth("combo","Ch","EXP-B","EXP-A",131072,1,0,"Ff combo=1<<17, Opt pairs export!=label, I=[1], AP=Label B")

r=alloc(); w=widget(r, ap=ap_ch("FreeText42",200,20), extra={"T":"comboEdit","FT":Name.Ch,
  "Opt":Array(["Apple","Banana"]),"V":"FreeText42","DV":"Apple","Ff":393216,"DA":DA})
annots1.append(w); fields_top.append(w)
add_truth("comboEdit","Ch","FreeText42","Apple",393216,1,0,"Ff combo|edit=131072|262144")

r=alloc(h=60); w=widget(r, ap=ap_ch("Red Blue",200,60), extra={"T":"listMulti","FT":Name.Ch,
  "Opt":Array(["Red","Green","Blue","Yellow"]),"V":Array(["Red","Blue"]),"I":Array([0,2]),"DV":Array(["Red"]),"Ff":2097152,"DA":DA})
annots1.append(w); fields_top.append(w)
add_truth("listMulti","Ch",["Red","Blue"],["Red"],2097152,1,0,"Ff multiSelect=1<<21 (PDFium/pdf.js convention; 1<<20 treated single), V/I arrays")

par=pdf.make_indirect(Dictionary(T="inheritedChoice", FT=Name.Ch, Opt=Array(["One","Two","Three"]), V="Two", I=Array([1]), DV="One", DA=DA))
r=alloc(); wk=widget(r,parent=par,ap=ap_ch("Two",200,20))
par[Name.Kids]=Array([wk]); annots1.append(wk); fields_top.append(par)
add_truth("inheritedChoice","Ch","Two","One",0,1,0,"parent FT/Opt/V/I, bare kid")

r=alloc(20,20); w=widget(r, ap=ap_btns(["Yes","Off"],20,20), as_="Yes", extra={"T":"agreeMerged","FT":Name.Btn,"V":Name.Yes,"DV":Name.Off,"Ff":0})
annots1.append(w); fields_top.append(w)
add_truth("agreeMerged","Btn","Yes","Off",0,1,0,"merged, V/AS=/Yes")

par=pdf.make_indirect(Dictionary(T="agreeSep", FT=Name.Btn, V=Name.OnState, DV=Name.Off))
r=alloc(20,20); wk=widget(r,parent=par,ap=ap_btns(["OnState","Off"],20,20),as_="OnState")
par[Name.Kids]=Array([wk]); annots1.append(wk); fields_top.append(par)
add_truth("agreeSep","Btn","OnState","Off",0,1,0,"separate parent V, kid AS=/OnState")

par=pdf.make_indirect(Dictionary(T="agreeMulti", FT=Name.Btn, V=Name.Off, DV=Name.Off))
r=alloc(20,20); w1=widget(r,parent=par,ap=ap_btns(["Yes","Off"],20,20),as_="Off")
r=alloc(20,20); w2=widget(r,parent=par,ap=ap_btns(["Yes","Off"],20,20),as_="Off")
par[Name.Kids]=Array([w1,w2]); annots1+=[w1,w2]; fields_top.append(par)
add_truth("agreeMulti","Btn","Off","Off",0,2,0,"2 kids same checkbox, both Off")

par=pdf.make_indirect(Dictionary(T="gender", FT=Name.Btn, Ff=32768, V=Name.Choice2, DV=Name.Off))
kids=[]
for i,st in enumerate(["Choice1","Choice2","Choice3"]):
    r=alloc(20,20); wk=widget(r,parent=par,ap=ap_btns([st,"Off"],20,20),as_=st if st=="Choice2" else "Off")
    kids.append(wk); annots1.append(wk)
par[Name.Kids]=Array(kids); fields_top.append(par)
add_truth("gender","Btn","Choice2","Off",32768,3,0,"radio Ff=1<<15, kids export Choice1/2/3")

r=alloc(120,20); w=widget(r, ap=ap_btns([""],120,20), extra={"T":"pushBtn","FT":Name.Btn,"Ff":65536})
annots1.append(w); fields_top.append(w)
add_truth("pushBtn","Btn","","",65536,1,0,"pushbutton Ff=1<<16, no V")

r=alloc(200,40); w=widget(r, extra={"T":"signature1","FT":Name.Sig})
annots1.append(w); fields_top.append(w)
add_truth("signature1","Sig","","",0,1,0,"empty Sig, no V/AP")

p1[Name.Annots]=Array(annots1); p2[Name.Annots]=Array(annots2)
acro=pdf.make_indirect(Dictionary(Fields=Array(fields_top), DA=DA,
    DR=Dictionary(Font=Dictionary(Helv=font)), SigFlags=3,
    CO=Array([fields_top[3]])))
acro[Name.NeedAppearances]=pikepdf.Boolean(False)
pdf.Root[Name.AcroForm]=acro
pdf.Root[Name.NeedAppearances]=pikepdf.Boolean(False)
path=os.path.join(out_dir,"zoo.pdf")
pdf.save(path)
json.dump(truth, open(os.path.join(out_dir,"truth.json"),"w"), indent=1)
print(f"wrote {path} fields={len(truth)} pages=2 annots1={len(annots1)} annots2={len(annots2)}")
for t in truth: print(t)
