#!/usr/bin/env python3
"""Build input.pdf: a genuinely tagged PDF (StructTreeRoot + ParentTree + MCIDs)
carrying checker-lite defects: H1->H3 heading skip, Figure without /Alt,
Table with no TH header cell, and no /Lang anywhere. PdfUaChecker must flag
7.2/heading-order, 7.3/1, 7.5/1 and 7.2/34 on it (and not 7.1/11).
Usage: python3 make_fixture.py [output.pdf]
"""
import sys

import pikepdf


def make(out):
    pdf = pikepdf.Pdf.new()
    page = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Page, MediaBox=pikepdf.Array([0, 0, 612, 792]),
        StructParents=0))
    pdf.Root.Pages = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Pages, Kids=pikepdf.Array([page]), Count=1))
    pdf.Root.MarkInfo = pdf.make_indirect(pikepdf.Dictionary(Marked=True))
    pdf.docinfo["/Title"] = "UA Checker-Lite Fixture"

    font = pdf.make_indirect(pikepdf.Dictionary(
        Type=pikepdf.Name.Font, Subtype=pikepdf.Name.Type1, BaseFont=pikepdf.Name.Helvetica,
        Encoding=pikepdf.Name.WinAnsiEncoding))
    page.Resources = pdf.make_indirect(pikepdf.Dictionary(Font=pikepdf.Dictionary(F1=font)))

    content = b"""
/H1 <</MCID 0>> BDC BT /F1 20 Tf 50 740 Td (Top Heading) Tj ET EMC
/H3 <</MCID 1>> BDC BT /F1 14 Tf 50 715 Td (Skipped-Level Heading) Tj ET EMC
/P <</MCID 2>> BDC BT /F1 12 Tf 50 695 Td (Body paragraph text.) Tj ET EMC
/Figure <</MCID 3>> BDC 0 1 0 rg 60 640 80 30 re f EMC
/TD <</MCID 4>> BDC BT /F1 12 Tf 50 600 Td (DataCell) Tj ET EMC
/TD <</MCID 5>> BDC BT /F1 12 Tf 150 600 Td (DataCell2) Tj ET EMC
"""
    page.Contents = pdf.make_stream(content)

    root = pdf.make_indirect(pikepdf.Dictionary(Type=pikepdf.Name.StructTreeRoot))
    pdf.Root.StructTreeRoot = root

    def mk():
        return pdf.make_indirect(pikepdf.Dictionary(Type=pikepdf.Name.StructElem))

    doc_e, h1, h3, p_e, fig, tbl, tr, td1, td2 = (mk() for _ in range(9))

    def set_e(e, s, parent, k=None):
        e.S = pikepdf.Name("/" + s)
        e.P = parent
        if k is not None:
            e.K = k

    def mcid(n):
        return pikepdf.Dictionary(Type=pikepdf.Name.MCR, Pg=page, MCID=n)

    set_e(doc_e, "Document", root, pikepdf.Array([h1, h3, p_e, fig, tbl]))
    set_e(h1, "H1", doc_e, mcid(0))
    set_e(h3, "H3", doc_e, mcid(1))
    set_e(p_e, "P", doc_e, mcid(2))
    set_e(fig, "Figure", doc_e, mcid(3))  # defect: no /Alt
    set_e(tbl, "Table", doc_e, pikepdf.Array([tr]))
    set_e(tr, "TR", tbl, pikepdf.Array([td1, td2]))  # defect: no TH
    set_e(td1, "TD", tr, mcid(4))
    set_e(td2, "TD", tr, mcid(5))

    root.K = doc_e
    root.ParentTree = pdf.make_indirect(pikepdf.Dictionary(
        Nums=pikepdf.Array([0, pikepdf.Array([h1, h3, p_e, fig, td1, td2])]),
        ParentTreeNextKey=1))
    pdf.save(out)
    pdf.close()
    print("wrote", out)


if __name__ == "__main__":
    make(sys.argv[1] if len(sys.argv) > 1 else "input.pdf")
