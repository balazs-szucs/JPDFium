#!/usr/bin/env python3
"""MuPDF-render pixel diff + pdftotext recall + pikepdf structural + qpdf check."""
import subprocess, os, sys, glob, json
import pikepdf
from PIL import Image
import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
CORPUS = os.path.join(HERE, "corpus"); OUT = os.path.join(HERE, "out"); WORK = os.path.join(HERE, "work")
os.makedirs(WORK, exist_ok=True)
EXPECT = {
 "01_text_ap": ["HELLOVAL1"], "02_text_noap_needapp": ["NOAPVALNeed"],
 "03_text_noap_plain": ["NOAPVALPlain"], "04a_checkbox_on": ["PAGETEXTANCHOR"],
 "04b_checkbox_off": ["PAGETEXTANCHOR"], "05_radio_opt2": ["PAGETEXTANCHOR"],
 "06_choice_combo": ["CHOICE2VAL"], "07_inherited": ["INHERITVAL7"],
 "08_rotated90": ["ROTVAL8"], "09_scaled_ap": ["SCALEDVAL9"],
 "10_sig_unsigned_plus_text": ["TEXTWITHSIG10", "UNSIGNEDSIGVIS"],
 "11_sig_signed_plus_text": ["TEXTWITHSIG11", "SIGNEDSEAL11"],
 "12_freetext_plus_text": ["TEXT12VAL", "FREETEXTVAL12"],
 "13_noview_widget_plus_visible": ["VISVAL13", "NOVIEWVAL13"],
 "14_pushbutton": ["PUSHBUTTON14"],
 "15_text_noap_fieldda_needapp": ["FIELDDAVARIANT"], "16_text_noap_fieldda": ["FIELDDAVARIANT"],
 "17_hidden_widget": ["HIDDENVAL15", "PAGETEXTANCHOR"],
}

def render(pdf, tag):
    png = os.path.join(WORK, tag + ".png")
    subprocess.run(["mutool", "draw", "-r", "150", "-o", png, pdf], check=True,
                   capture_output=True)
    return np.asarray(Image.open(png).convert("RGB")).astype(np.int16)

def pixdiff(a, b):
    if a.shape != b.shape: return 100.0, "shape-mismatch"
    d = np.abs(a - b).max(axis=2)
    return float((d > 16).mean() * 100), ""

def text(pdf):
    r = subprocess.run(["pdftotext", pdf, "-"], capture_output=True, text=True)
    return r.stdout

def struct(pdf):
    info = {}
    try:
        with pikepdf.open(pdf) as p:
            fields = []
            acro = p.Root.get("/AcroForm", None)
            info["has_acroform"] = acro is not None
            sigs = []
            if acro is not None and "/Fields" in acro:
                def walk(flds, depth=0):
                    for f in flds:
                        ft = str(f.get("/FT", "")); nm = str(f.get("/T", ""))
                        fields.append(f"{nm}:{ft}:V={f.get('/V','-')}")
                        if ft == "/Sig": sigs.append((nm, "/V" in f, str(f.get("/V", {}).get("/ByteRange", "-"))[:60] if "/V" in f else "-"))
                        if "/Kids" in f: walk(f.Kids, depth+1)
                walk(acro.Fields)
            info["fields"] = fields; info["sigs"] = sigs
            annots = []
            for pg in p.pages:
                a = pg.get("/Annots", [])
                for x in a: annots.append(str(x.get("/Subtype", "?")))
            info["annots"] = annots
            page_kids = set()
            for pg in p.pages:
                for x in pg.get("/Annots", []):
                    page_kids.add(x.objgen)
            dang = []
            if acro is not None and "/Fields" in acro:
                def walk2(flds):
                    for f in flds:
                        for k in f.get("/Kids", []):
                            if k.objgen not in page_kids: dang.append(f"{f.get('/T','?')}->{k.objgen}")
                            walk2([k])
                walk2(acro.Fields)
            info["dangling_kids"] = dang
    except Exception as e:
        info["error"] = str(e)
    r = subprocess.run(["qpdf", "--check", pdf], capture_output=True, text=True)
    info["qpdf_ok"] = r.returncode == 0
    info["qpdf_warn"] = (r.stdout + r.stderr).strip().splitlines()[:3]
    return info

rows = []
for src in sorted(glob.glob(os.path.join(CORPUS, "*.pdf"))):
    base = os.path.basename(src)[:-4]
    exp = EXPECT.get(base, ["PAGETEXTANCHOR"])
    before_png = render(src, base + ".before")
    bt = text(src); bs = struct(src)
    row = {"case": base, "before_fields": bs.get("fields"), "before_annots": bs.get("annots"),
           "before_sigs": bs.get("sigs"), "qpdf_before": bs["qpdf_ok"]}
    row["text_before_hit"] = [t for t in exp if t in bt]
    for mode in ["docann", "pageann", "docfull", "pagefull"]:
        flat = os.path.join(OUT, f"{base}.{mode}.pdf")
        if not os.path.exists(flat):
            row[mode] = {"missing": True}; continue
        try:
            a = render(flat, f"{base}.{mode}")
            pct, note = pixdiff(before_png, a)
        except Exception as e:
            pct, note = -1, str(e)[:80]
        ft = text(flat); fs = struct(flat)
        row[mode] = {
            "pixdiff%": round(pct, 4), "note": note,
            "recall": f"{sum(1 for t in exp if t in ft)}/{len(exp)}",
            "hit": [t for t in exp if t in ft],
            "fields": fs.get("fields"), "annots": fs.get("annots"),
            "sigs": fs.get("sigs"), "dangling": fs.get("dangling_kids"),
            "has_acroform": fs.get("has_acroform"), "qpdf_ok": fs.get("qpdf_ok"),
            "qpdf_warn": fs.get("qpdf_warn"),
        }
    rows.append(row)
    print(base, "before:", row["text_before_hit"], bs.get("fields"), bs.get("annots"))
    for m in ["docann", "pageann", "docfull", "pagefull"]:
        r = row[m]
        if r.get("missing"): print(" ", m, "MISSING"); continue
        print(f"  {m:9s} pixdiff={r['pixdiff%']}% recall={r['recall']} hit={r['hit']} fields={r['fields']} annots={r['annots']} dang={r['dangling']} acro={r['has_acroform']} qpdf={r['qpdf_ok']} sigs={r['sigs']}")

with open(os.path.join(HERE, "results.json"), "w") as f: json.dump(rows, f, indent=1, default=str)
print("WROTE", os.path.join(HERE, "results.json"))
