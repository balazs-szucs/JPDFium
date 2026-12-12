#!/usr/bin/env python3
"""Scan saved PDFs for a sentinel payload in ANY indirect stream (decoded),
reachable or not. Usage: scan_residue.py <sentinel-text> <pdf>..."""
import sys
import pikepdf

sentinel = sys.argv[1].encode()
for path in sys.argv[2:]:
    pdf = pikepdf.open(path)
    hits = []
    for obj in pdf.objects:
        try:
            if obj.is_stream():
                data = obj.read_bytes()
                if sentinel in data:
                    hits.append((str(obj.objgen), str(obj.get('/Type')), str(obj.get('/Subtype'))))
        except Exception:
            pass
    names = []
    try:
        ef = pdf.Root.Names.EmbeddedFiles.Names
        names = [str(ef[i]) for i in range(0, len(ef), 2)]
    except Exception:
        pass
    annots = []
    for page in pdf.pages:
        for a in page.get('/Annots') or []:
            fs = a.get('/FS')
            annots.append((str(a.Subtype), str(fs.UF) if fs is not None and '/UF' in fs else None,
                           str(fs.objgen) if fs is not None else None))
    print(f"{path}: sentinelStreams={hits} nameTreeKeys={names} annots={annots}")
    pdf.close()
