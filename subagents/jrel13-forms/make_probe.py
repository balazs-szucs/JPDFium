#!/usr/bin/env python3
"""jrel13 synth probe PDF: flags inheritance, identity, AP states. pikepdf only (independent truth)."""
import pikepdf, json, os, sys
from pikepdf import Name, Dictionary, Array, Stream

out_dir = sys.argv[1]
os.makedirs(out_dir, exist_ok=True)

def make(need_app, fname):
    pdf = pikepdf.Pdf.new()
    p1 = pdf.add_blank_page(page_size=(612, 792))
    p2 = pdf.add_blank_page(page_size=(612, 792))
    font = pdf.make_indirect(Dictionary(Type=Name.Font, Subtype=Name.Type1, BaseFont=Name.Helvetica, Encoding=Name.WinAnsiEncoding))
    DA = "/Helv 12 Tf 0 g"
    def stream_text(text, w, h):
        content = f"BT /Helv 12 Tf 0 0 Td ({text}) Tj ET".encode()
        return pdf.make_indirect(Stream(pdf, content, Type=Name.XObject, Subtype=Name.Form,
            BBox=Array([0,0,w,h]), Resources=Dictionary(Font=Dictionary(Helv=font))))
    def stream_rect(label, w, h):
        content = f"0 0 {w} {h} re S BT /Helv 8 Tf 0 0 Td ({label}) Tj ET".encode()
        return pdf.make_indirect(Stream(pdf, content, Type=Name.XObject, Subtype=Name.Form,
            BBox=Array([0,0,w,h]), Resources=Dictionary(Font=Dictionary(Helv=font))))
    def ap_tx(text,w,h): return Dictionary(N=stream_text(text,w,h))
    def ap_btns(states,w,h):
        inner=Dictionary()
        for k in states: inner[Name("/"+(k or "On"))]=stream_rect(k,w,h)
        return Dictionary(N=inner)
    cur=[740]
    def alloc(w=220,h=20):
        cur[0]-=30; return [50,cur[0],50+w,cur[0]+h]
    annots=[]; annots2=[]; fields=[]; truth=[]
    def widget(rect_, parent=None, ap=None, as_=None, annot_flags=4, extra=None):
        d=Dictionary(Type=Name.Annot, Subtype=Name.Widget, Rect=Array(rect_), F=annot_flags, Border=Array([0,0,0]))
        if parent is not None: d[Name.Parent]=parent
        if ap is not None: d[Name.AP]=ap
        if as_ is not None: d[Name.AS]=Name("/"+as_)
        if extra:
            for k,v in extra.items(): d[Name("/"+k.lstrip("/"))]=v
        return pdf.make_indirect(d)
    def T(name,ftype,V,DV,Ff,widgets,page,note):
        truth.append(dict(name=name,type=ftype,V=V,DV=DV,Ff=Ff,widgets=widgets,page=page,note=note))

    # txSimple merged
    w=widget(alloc(), ap=ap_tx("HelloTx",220,20), extra={"T":"txSimple","FT":Name.Tx,"V":"HelloTx","DV":"DefTx","Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("txSimple","Tx","HelloTx","DefTx",0,1,0,"merged")
    # txMaxLen MaxLen=5
    w=widget(alloc(), ap=ap_tx("abc",220,20), extra={"T":"txMaxLen","FT":Name.Tx,"V":"abc","MaxLen":5,"DA":DA}); annots.append(w); fields.append(w); T("txMaxLen","Tx","abc",None,0,1,0,"MaxLen5")
    # txMulti multiline Ff 1<<12
    w=widget(alloc(220,60), ap=ap_tx("line1",220,60), extra={"T":"txMulti","FT":Name.Tx,"V":"line1","Ff":4096,"DA":DA}); annots.append(w); fields.append(w); T("txMulti","Tx","line1",None,4096,1,0,"multiline bit13(1<<12)"); cur[0]-=40
    # txSingle (newline target)
    w=widget(alloc(), ap=ap_tx("orig",220,20), extra={"T":"txSingle","FT":Name.Tx,"V":"orig","Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("txSingle","Tx","orig",None,0,1,0,"single-line")
    # txComb comb Ff 1<<24 MaxLen4
    w=widget(alloc(), ap=ap_tx("1234",220,20), extra={"T":"txComb","FT":Name.Tx,"V":"1234","MaxLen":4,"Ff":16777216,"DA":DA}); annots.append(w); fields.append(w); T("txComb","Tx","1234",None,16777216,1,0,"comb bit25(1<<24)")
    # passwd2 password 1<<13
    w=widget(alloc(), ap=ap_tx("******",220,20), extra={"T":"passwd2","FT":Name.Tx,"V":"secret9","Ff":8192,"DA":DA}); annots.append(w); fields.append(w); T("passwd2","Tx","secret9",None,8192,1,0,"password bit14")
    # requiredTx Ff=2
    w=widget(alloc(), ap=ap_tx("ReqVal",220,20), extra={"T":"requiredTx","FT":Name.Tx,"V":"ReqVal","Ff":2,"DA":DA}); annots.append(w); fields.append(w); T("requiredTx","Tx","ReqVal",None,2,1,0,"required")
    # roTx parent Ff=1 bare kid
    par=pdf.make_indirect(Dictionary(T="roTx",FT=Name.Tx,V="ParentRO",Ff=1,DA=DA)); wk=widget(alloc(),parent=par,ap=ap_tx("ParentRO",220,20)); par[Name.Kids]=Array([wk]); annots.append(wk); fields.append(par); T("roTx","Tx","ParentRO",None,1,1,0,"parent readonly bare kid")
    # ovrTx parent Ff=1, kid widget dict Ff=0
    par=pdf.make_indirect(Dictionary(T="ovrTx",FT=Name.Tx,V="OverVal",Ff=1,DA=DA)); wk=widget(alloc(),parent=par,ap=ap_tx("OverVal",220,20),extra={"Ff":0}); par[Name.Kids]=Array([wk]); annots.append(wk); fields.append(par); T("ovrTx","Tx","OverVal",None,"par1/kid0",1,0,"kidFf0 override?")
    # ovrTx2 parent Ff=0, kid Ff=1
    par=pdf.make_indirect(Dictionary(T="ovrTx2",FT=Name.Tx,V="Over2Val",Ff=0,DA=DA)); wk=widget(alloc(),parent=par,ap=ap_tx("Over2Val",220,20),extra={"Ff":1}); par[Name.Kids]=Array([wk]); annots.append(wk); fields.append(par); T("ovrTx2","Tx","Over2Val",None,"par0/kid1",1,0,"kidFf1 on widget dict?")
    # reqInheritLeaf: gp Ff=3 (ro+req), terminal parent Ff=0 explicit, bare kid
    gp=pdf.make_indirect(Dictionary(T="grp",FT=Name.Tx,Ff=3,DA=DA)); par=pdf.make_indirect(Dictionary(T="leaf",V="LeafVal",Ff=0,Parent=gp,DA=DA)); wk=widget(alloc(),parent=par,ap=ap_tx("LeafVal",220,20)); par[Name.Kids]=Array([wk]); gp[Name.Kids]=Array([par]); annots.append(wk); fields.append(gp); T("grp.leaf","Tx","LeafVal",None,"gp3/par0",1,0,"explicit0 override gp?")
    # noExportTx Ff=4
    w=widget(alloc(), ap=ap_tx("NoExpVal",220,20), extra={"T":"noExportTx","FT":Name.Tx,"V":"NoExpVal","Ff":4,"DA":DA}); annots.append(w); fields.append(w); T("noExportTx","Tx","NoExpVal",None,4,1,0,"NoExport bit3")
    # hiddenTx2 annot F=6
    w=widget(alloc(), ap=ap_tx("HiddenVal",220,20), annot_flags=6, extra={"T":"hiddenTx2","FT":Name.Tx,"V":"HiddenVal","Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("hiddenTx2","Tx","HiddenVal",None,0,1,0,"annot F hidden|print=6")
    # sameName x2 distinct root terminals
    for lab,val in [("A","ValA"),("B","ValB")]:
        w=widget(alloc(), ap=ap_tx(val,220,20), extra={"T":"sameName","FT":Name.Tx,"V":val,"Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("sameName"+lab,"Tx",val,None,0,1,0,"distinct same-name terminal "+lab)
    # orphan2
    orph=pdf.make_indirect(Dictionary(T="orphan2",FT=Name.Tx,V="Orphan2Val",DA=DA)); fields.append(orph); T("orphan2","Tx","Orphan2Val",None,0,0,0,"orphan")
    # dvOnly: no V, DV only
    w=widget(alloc(), ap=ap_tx("",220,20), extra={"T":"dvOnly","FT":Name.Tx,"DV":"DefOnly","Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("dvOnly","Tx",None,"DefOnly",0,1,0,"DV only, no V")
    # txNoAP no appearance
    w=widget(alloc(), extra={"T":"txNoAP","FT":Name.Tx,"V":"NoApVal","Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("txNoAP","Tx","NoApVal",None,0,1,0,"NO AP stream")
    # unicodeTx
    w=widget(alloc(), ap=ap_tx("plain",220,20), extra={"T":"unicodeTx","FT":Name.Tx,"V":"plain","Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("unicodeTx","Tx","plain",None,0,1,0,"unicode fill target")
    # comboExp
    w=widget(alloc(), ap=ap_tx("Label B",220,20), extra={"T":"comboExp","FT":Name.Ch,"Opt":Array([Array(["EXP-A","Label A"]),Array(["EXP-B","Label B"]),"Label C"]),"V":"EXP-B","I":Array([1]),"Ff":131072,"DA":DA}); annots.append(w); fields.append(w); T("comboExp","Ch","EXP-B",None,131072,1,0,"combo export!=label")
    # listSingle single-select
    w=widget(alloc(220,50), ap=ap_tx("Red",220,50), extra={"T":"listSingle","FT":Name.Ch,"Opt":Array(["Red","Green","Blue"]),"V":"Red","I":Array([0]),"Ff":0,"DA":DA}); annots.append(w); fields.append(w); T("listSingle","Ch","Red",None,0,1,0,"single list"); cur[0]-=30
    # checkboxStr string-typed V
    d=Dictionary(Type=Name.Annot,Subtype=Name.Widget,Rect=Array(alloc(20,20)),F=4,Border=Array([0,0,0]),AP=ap_btns(["Yes","Off"],20,20),AS=Name.Yes,T="checkboxStr",FT=Name.Btn,V=pikepdf.String("Yes"),DV=Name.Off,Ff=0)
    w=pdf.make_indirect(d); annots.append(w); fields.append(w); T("checkboxStr","Btn","Yes(str)","Off",0,1,0,"string-typed button V")
    # radioGrp
    par=pdf.make_indirect(Dictionary(T="radioGrp",FT=Name.Btn,Ff=32768,V=Name.Choice2,DV=Name.Off)); kids=[]
    for st in ["Choice1","Choice2","Choice3"]:
        wk=widget(alloc(20,20),parent=par,ap=ap_btns([st,"Off"],20,20),as_=st if st=="Choice2" else "Off"); kids.append(wk); annots.append(wk)
    par[Name.Kids]=Array(kids); fields.append(par); T("radioGrp","Btn","Choice2","Off",32768,3,0,"radio")
    # agreeBox merged checkbox Yes currently Off
    w=widget(alloc(20,20), ap=ap_btns(["Yes","Off"],20,20), as_="Off", extra={"T":"agreeBox","FT":Name.Btn,"V":Name.Off,"Ff":0}); annots.append(w); fields.append(w); T("agreeBox","Btn","Off",None,0,1,0,"merged checkbox")
    # needAppTx (only meaningful doclevel) stale AP OLDAPP V=NEEDVAL
    w=widget([350,700,570,720], ap=ap_tx("OLDAPP",220,20), extra={"T":"needAppTx","FT":Name.Tx,"V":"NEEDVAL","Ff":0,"DA":DA}); annots2.append(w); fields.append(w); T("needAppTx","Tx","NEEDVAL",None,0,1,1,"stale AP; doc NeedAppearances varies")

    p1[Name.Annots]=Array(annots); p2[Name.Annots]=Array(annots2)
    acro=pdf.make_indirect(Dictionary(Fields=Array(fields),DA=DA,DR=Dictionary(Font=Dictionary(Helv=font)),SigFlags=3,NeedAppearances=pikepdf.Boolean(need_app)))
    pdf.Root[Name.AcroForm]=acro
    pdf.save(os.path.join(out_dir,fname))
    json.dump(truth,open(os.path.join(out_dir,fname+".truth.json"),"w"),indent=1)
    print(fname,"fields",len(truth),"annots",len(annots),len(annots2),"NeedApp",need_app)

make(False,"probeA.pdf")
make(True,"probeB.pdf")
