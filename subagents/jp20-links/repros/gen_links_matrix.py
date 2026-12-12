#!/usr/bin/env python3
"""Generate links-matrix.pdf: one Link annot per action type, pikepdf only.
Canary Launch target is INERT text (never executed by generator/viewers used).
"""
import pikepdf, pathlib
out = pathlib.Path(__file__).with_name("links-matrix.pdf")
pdf = pikepdf.new()
pages = []
for i in range(3):
    p = pdf.add_blank_page(page_size=(612, 792))
    pages.append(p)
p1, p2, p3 = pages

def link(rect, annot_extra=None, action=None, dest=None):
    a = pdf.make_indirect(pikepdf.Dictionary(
        Subtype=pikepdf.Name("/Link"), Rect=pikepdf.Array(rect),
        Border=pikepdf.Array([0, 0, 0]), F=4))
    if action is not None:
        a.A = pdf.make_indirect(action)
    if dest is not None:
        a.Dest = dest
    if annot_extra:
        for k, v in annot_extra.items():
            a["/"+k] = v
    p1["/Annots"] = pikepdf.Array(list(p1.get("/Annots", [])) + [a]) if "/Annots" in p1 else pikepdf.Array([a])
    return a

def act(**kw): return pikepdf.Dictionary(**kw)
def nm(s): return pikepdf.Name("/" + s)

y = 730
def band():
    global y
    r = [100, y-18, 340, y]; y -= 32; return r

link(band(), action=act(S=nm("URI"), URI="https://example.com/uri?x=1&y=2", IsMap=False),
     annot_extra=dict(Border=pikepdf.Array([0,0,2]), H=nm("I"),
        QuadPoints=pikepdf.Array([100,730,340,730,100,712,340,712]),
        C=pikepdf.Array([0,0,1]), F=4, BS=pikepdf.Dictionary(W=2, S=nm("D"), D=pikepdf.Array([3,2]))))
link(band(), action=act(S=nm("GoTo"), D=pikepdf.Array([p3.obj, nm("XYZ"), 0, 800, 0])))
link(band(), dest=pikepdf.Array([p2.obj, nm("Fit")]))
link(band(), action=act(S=nm("GoTo"), D=pikepdf.Array([p3.obj, nm("Fit")])), dest=pikepdf.Array([p2.obj, nm("Fit")]))
link(band(), action=act(S=nm("URI"), URI="https://example.com/both"), dest=pikepdf.Array([p2.obj, nm("Fit")]))
link(band(), action=act(S=nm("GoToR"), F="remote-other.pdf", D=pikepdf.Array([0, nm("Fit")]), NewWindow=True))
link(band(), action=act(S=nm("Launch"), F="/tmp/jp20-links-canary/launch-target.sh",
     Win=pikepdf.Dictionary(F="/tmp/jp20-links-canary/launch-target.sh", Param="CANARY_LAUNCH")))
link(band(), action=act(S=nm("Named"), N=nm("NextPage")))
link(band(), action=act(S=nm("JavaScript"),
     JS="app.alert('JP20_JS_CANARY'); // EXECUTED-MARKER jp20-js-canary-v1"))
link(band(), action=act(S=nm("GoToE"), F="embedded-target.pdf", D=pikepdf.Array([0, nm("Fit")])))
link(band())
link(band(), action=act(S=nm("Named"), N=nm("FirstPage")), annot_extra=dict(F=2))
link(band(), action=act(S=nm("SubmitForm"), F="https://example.com/submit", Flags=4))
nxt = act(S=nm("Named"), N=nm("NextPage"))
link(band(), action=act(S=nm("URI"), URI="https://example.com/chain", Next=nxt))
link(band(), dest="chapter2")
link(band(), action=act(S=nm("URI"), URI="https://example.com/two-quads"),
     annot_extra=dict(QuadPoints=pikepdf.Array([100,300,200,300,100,285,200,285, 210,290,340,290,210,275,340,275]),
        Border=pikepdf.Array([0,0,1]), H=nm("P")))

pdf.Root["/Names"] = pikepdf.Dictionary(
    Dests=pikepdf.Dictionary(Names=pikepdf.Array(["chapter2", pikepdf.Dictionary(D=pikepdf.Array([p2.obj, nm("Fit")]))])),
    JavaScript=pikepdf.Dictionary(Names=pikepdf.Array(["init",
        pikepdf.Dictionary(S=nm("JavaScript"), JS="app.alert('JP20_DOC_JS_CANARY'); // doc-level")])))

pdf.save(out)
print("wrote", out)
