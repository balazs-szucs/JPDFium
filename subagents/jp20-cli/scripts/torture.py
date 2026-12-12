#!/usr/bin/env python3
"""JP20 CLI black-box torture harness.

Invokes the real JVM CLI (JpdfiumCli.main) as a subprocess per case in a
fresh temp dir, records rc/stdout/stderr/file side-effects, checks encoded
expectations, deletes all case outputs, writes a JSON+md summary.

Usage: torture.py --label before|after [--only ID,ID...]
Exit 0 always (verdicts live in results); findings are data, not harness errors.
"""
import argparse, concurrent.futures, glob, hashlib, json, os, re, shutil, subprocess, sys, tempfile, time

WT = "/Users/brios/IdeaProjects/wt-jp20-cli"
TMPROOT = "/private/var/folders/10/4hn925296yx_fqxp5g2z__v40000gn/T/opencode"
XZ = sorted(glob.glob(os.path.expanduser("~/.gradle/caches/modules-2/files-2.1/org.tukaani/xz/1.12/*/xz-1.12.jar")))[0]
CP = ":".join([
    f"{WT}/jpdfium/build/libs/jpdfium-1.3.4-SNAPSHOT.jar",
    f"{WT}/jpdfium-natives/jpdfium-natives-darwin-arm64/build/libs/jpdfium-natives-darwin-arm64-1.3.4-SNAPSHOT.jar",
    XZ,
])
GEN = f"{WT}/jpdfium/src/test/resources/pdfs/general"
SECRET = "s3cretPW!"
WRONG = "wr0ngPW!"

def sha(p):
    try: return hashlib.sha256(open(p,'rb').read()).hexdigest()[:12]
    except Exception: return None

def three_page_bytes():
    sb = ["%PDF-1.4\n"]; objs = [None]*10
    objs[1] = "<< /Type /Catalog /Pages 2 0 R >>\n"
    objs[2] = "<< /Type /Pages /Kids [3 0 R 4 0 R 5 0 R] /Count 3 >>\n"
    for i, name in enumerate(["PAGEONE","PAGETWO","PAGETHREE"]):
        text = f"BT /F1 24 Tf 72 720 Td ({name}) Tj ET\n"
        objs[3+i] = (f"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] "
                     f"/Resources << /Font << /F1 6 0 R >> >> /Contents {7+i} 0 R >>\n")
        objs[7+i] = f"<< /Length {len(text)} >>\nstream\n{text}endstream\n"
    objs[6] = "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\n"
    offs = [0]*10; body = "".join(sb)
    for i in range(1,10):
        offs[i] = len(body); body += f"{i} 0 obj\n{objs[i]}endobj\n"
    xref = len(body); body += "xref\n0 10\n0000000000 65535 f \n"
    for i in range(1,10): body += f"{offs[i]:010d} 00000 n \n"
    body += f"trailer\n<< /Size 10 /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n"
    return body.encode("iso-8859-1")

def build_fixtures(base):
    fx = {}
    fx["basic"] = os.path.join(base, "basic-text.pdf"); shutil.copy(f"{GEN}/basic-text.pdf", fx["basic"])
    fx["moz"] = os.path.join(base, "mozilla.pdf"); shutil.copy(f"{GEN}/mozilla_tracemonkey.pdf", fx["moz"])
    fx["three"] = os.path.join(base, "three.pdf"); open(fx["three"], "wb").write(three_page_bytes())
    fx["garbage"] = os.path.join(base, "garbage.pdf"); open(fx["garbage"], "w").write("this is not a pdf at all\n")
    fx["empty"] = os.path.join(base, "empty.pdf"); open(fx["empty"], "wb").close()
    data = open(fx["basic"], "rb").read()
    fx["trunc"] = os.path.join(base, "truncated.pdf"); open(fx["trunc"], "wb").write(data[:200])
    fx["enc"] = os.path.join(base, "encrypted.pdf")
    src = os.path.join(base, "EncryptFixture.java")
    shutil.copy(f"{WT}/subagents/jp20-cli/scripts/EncryptFixture.java", src)
    env = dict(os.environ, JAVA_TOOL_OPTIONS="-Djava.awt.headless=true")
    classes = os.path.join(base, "classes"); os.makedirs(classes)
    subprocess.run(["javac", "-cp", CP, "-d", classes, src], check=True, env=env, capture_output=True, text=True)
    r = subprocess.run(["java", "--enable-native-access=ALL-UNNAMED", "-cp", f"{classes}:{CP}", "EncryptFixture", fx["basic"], fx["enc"], SECRET, "0wnerPW!"],
                       env=env, capture_output=True, text=True, timeout=120)
    if r.returncode != 0 or not os.path.exists(fx["enc"]):
        print("ENCRYPT FIXTURE FAILED", r.returncode, r.stdout, r.stderr[-2000:]); sys.exit(3)
    return fx

def C(cid, argv, expect, setup=None, stdin_file=False, java_args=None, timeout=60, note=""):
    return dict(id=cid, argv=argv, expect=expect, setup=setup, stdin_file=stdin_file,
                java_args=java_args or [], timeout=timeout, note=note)

def cp_setup(kind):
    def f(d, fx):
        p = os.path.join(d, kind + ".pdf"); shutil.copy(fx[kind], p); return {"in": p}
    return f

def sentinel_setup(name="out.pdf", content="SENTINEL-DO-NOT-CLOBBER"):
    def f(d, fx):
        p = os.path.join(d, "basic-text.pdf"); shutil.copy(fx["basic"], p)
        o = os.path.join(d, name); open(o, "w").write(content)
        return {"in": p, "out": o}
    return f

CASES = []
def add(*cs): CASES.extend(cs)

add(
 C("A01-noargs", [], {"rc":2, "stdout_lacks":"jpdfium - PDF", "stderr_has":"Operations:"}),
 C("A02-help", ["help"], {"rc":0, "stdout_has":"Operations:"}),
 C("A03-dashhelp", ["--help"], {"rc":0, "stdout_has":"Operations:"}),
 C("A04-h", ["-h"], {"rc":0, "stdout_has":"Operations:"}),
 C("A05-help-extra", ["help","junk"], {"rc":2}),
 C("A06-unknown-op", ["does-not-exist"], {"rc":2, "stdout_lacks":"jpdfium - PDF", "stderr_has":"unknown operation"}),
 C("A07-info-help-flag", ["info","--help"], {"rc":2}),
 C("A08-version", ["version"], {"rc":0, "stdout_has":"1.3.4", "note":"version string present"}),
 C("A09-version-long", ["--version"], {"rc":0, "stdout_has":"1.3.4"}),
 C("A10-version-short", ["-v"], {"rc":0, "stdout_has":"1.3.4"}),
 C("A11-version-extra", ["version","junk"], {"rc":2}),
 C("A12-version-bogus-flag", ["version","--bogus"], {"rc":2}),
 C("A13-version-verbose", ["version","--verbose"], {"rc":0}),
)
B = lambda cid, argv, exp, **kw: C(cid, argv, exp, setup=cp_setup("basic"), **kw)
add(
 B("B01-extra-positional-flatten", ["flatten","{in}","{d}/out.pdf","extra"], {"rc":2,"absent":["out.pdf"]}),
 B("B02-extra-positional-info", ["info","{in}","extra"], {"rc":2}),
 B("B03-extra-positional-text", ["text","{in}","{d}/out.txt","junk"], {"rc":2,"absent":["out.txt"]}),
 B("B04-unknown-flag", ["flatten","{in}","{d}/out.pdf","--bogus"], {"rc":2,"absent":["out.pdf"]}),
 B("B05-foreign-flag-dpi-on-flatten", ["flatten","{in}","{d}/out.pdf","--dpi","72"], {"rc":2,"absent":["out.pdf"]}),
 B("B06-foreign-flag-preset-on-info", ["info","{in}","--preset","PRINT"], {"rc":2}),
 B("B07-bool-force-eq-false", ["flatten","{in}","{d}/out.pdf","--force=false"], {"rc":2,"absent":["out.pdf"]}),
 B("B08-bool-quiet-eq-true", ["flatten","{in}","{d}/out.pdf","--quiet=true"], {"rc":2,"absent":["out.pdf"]}),
 B("B09-missing-flag-value", ["flatten","{in}","{d}/out.pdf","--dpi"], {"rc":2,"absent":["out.pdf"]}),
 B("B10-value-looks-like-flag", ["redact-words","{in}","{d}/out.pdf","--words","--quiet"], {"rc":2,"absent":["out.pdf"]}),
 B("B11-missing-positionals", ["flatten"], {"rc":2}),
 B("B12-missing-one-positional", ["flatten","{in}"], {"rc":2}),
 B("B13-info-missing", ["info"], {"rc":2}),
 B("B14-merge-one-input", ["merge","{d}/out.pdf","{in}"], {"rc":2,"absent":["out.pdf"]}),
 B("B15-merge-noargs", ["merge"], {"rc":2}),
 B("B16-text-one-positional", ["text","{in}"], {"rc":2}),
 B("B17-bench-bad-int", ["bench","{in}","--dpi","abc"], {"rc":2,"stdout_lacks":"Performance Benchmark"}),
 B("B18-render-dpi0", ["render","{in}","{d}/r","--dpi","0"], {"rc":2,"absent":["r"]}),
 B("B19-render-dpi-neg", ["render","{in}","{d}/r","--dpi","-5"], {"rc":2}),
 B("B20-render-dpi-frac", ["render","{in}","{d}/r","--dpi","1.5"], {"rc":2}),
 B("B21-split-per0", ["split","{in}","{d}/s","--pages-per","0"], {"rc":2,"absent":["s"]}),
 B("B22-split-per-neg", ["split","{in}","{d}/s","--pages-per","-1"], {"rc":2}),
 B("B23-rotate45", ["rotate","{in}","{d}/out.pdf","--degrees","45"], {"rc":2,"absent":["out.pdf"]}),
 B("B24-rotate0", ["rotate","{in}","{d}/out.pdf","--degrees","0"], {"rc":0,"out":{"out.pdf":True}}),
 B("B25-rotate-neg90", ["rotate","{in}","{d}/out.pdf","--degrees","-90"], {"rc":0,"out":{"out.pdf":True}}),
 B("B26-rotate360", ["rotate","{in}","{d}/out.pdf","--degrees","360"], {"rc":0,"out":{"out.pdf":True}}),
 C("B27-pages-range-0", ["pages","{in}","{d}/out.pdf","--range","0"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B28-pages-range-inverted", ["pages","{in}","{d}/out.pdf","--range","2-1"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B29-pages-range-1-0", ["pages","{in}","{d}/out.pdf","--range","1-0"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B30-pages-range-neg", ["pages","{in}","{d}/out.pdf","--range","-1"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B31-pages-range-trailing-dash", ["pages","{in}","{d}/out.pdf","--range","1-"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B32-pages-range-alpha", ["pages","{in}","{d}/out.pdf","--range","a"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B33-pages-range-commas-only", ["pages","{in}","{d}/out.pdf","--range",","], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B34-pages-range-empty", ["pages","{in}","{d}/out.pdf","--range",""], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B35-pages-range-double-dash", ["pages","{in}","{d}/out.pdf","--range","1-2-3"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B36-pages-range-spaces-valid", ["pages","{in}","{d}/out.pdf","--range"," 2 - 3 "], {"rc":0,"out":{"out.pdf":True}}, setup=cp_setup("three")),
 C("B37-pages-range-oob", ["pages","{in}","{d}/out.pdf","--range","1-999"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B38-pages-range-huge-dos", ["pages","{in}","{d}/out.pdf","--range","1-2147483647"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three"), timeout=45),
 C("B39-pages-range-order-31", ["pages","{in}","{d}/out.pdf","--range","3,1"], {"rc":0,"out":{"out.pdf":True}}, setup=cp_setup("three"), note="order recorded factually; expect only rc/out"),
 B("B40-rect-short", ["redact-region","{in}","{d}/out.pdf","--rect","1,2,3"], {"rc":2,"absent":["out.pdf"]}),
 B("B41-rect-alpha", ["redact-region","{in}","{d}/out.pdf","--rect","a,b,c,d"], {"rc":2,"absent":["out.pdf"]}),
 B("B42-rect-negative-wh", ["redact-region","{in}","{d}/out.pdf","--rect","0,0,-5,10"], {"rc":2,"absent":["out.pdf"]}),
 B("B43-rect-nan", ["redact-region","{in}","{d}/out.pdf","--rect","NaN,0,10,10"], {"rc":2,"absent":["out.pdf"]}),
 B("B44-color-bad", ["background","{in}","{d}/out.pdf","--color","xyz"], {"rc":2,"absent":["out.pdf"]}),
 B("B45-color-5hex", ["background","{in}","{d}/out.pdf","--color","12345"], {"rc":2,"absent":["out.pdf"]}),
 B("B46-preset-typo", ["compress","{in}","{d}/out.pdf","--preset","TYPO"], {"rc":2,"absent":["out.pdf"]}),
 B("B47-preset-lowercase", ["compress","{in}","{d}/out.pdf","--preset","web"], {"rc":0,"out":{"out.pdf":True}}),
 B("B48-paper-a5", ["scale","{in}","{d}/out.pdf","--paper","A5"], {"rc":2,"absent":["out.pdf"]}),
 B("B49-fit-bogus", ["scale","{in}","{d}/out.pdf","--fit","bogus"], {"rc":2,"absent":["out.pdf"]}),
 B("B50-watermark-nan-opacity", ["watermark","{in}","{d}/out.pdf","--text","X","--opacity","NaN"], {"rc":2,"absent":["out.pdf"]}),
 B("B51-watermark-neg-size", ["watermark","{in}","{d}/out.pdf","--text","X","--size","-1"], {"rc":2,"absent":["out.pdf"]}),
 B("B52-autocrop-nan-margin", ["auto-crop","{in}","{d}/out.pdf","--margin","NaN"], {"rc":2,"absent":["out.pdf"]}),
 B("B53-autocrop-neg-margin", ["auto-crop","{in}","{d}/out.pdf","--margin","-5"], {"rc":2,"absent":["out.pdf"]}),
 B("B54-bates-digits0", ["bates","{in}","{d}/out.pdf","--digits","0"], {"rc":2,"absent":["out.pdf"]}),
 B("B55-bates-digits-neg", ["bates","{in}","{d}/out.pdf","--digits","-1"], {"rc":2,"absent":["out.pdf"]}),
 B("B56-bates-start-neg", ["bates","{in}","{d}/out.pdf","--start","-5"], {"rc":2,"absent":["out.pdf"]}),
 B("B57-bates-start0", ["bates","{in}","{d}/out.pdf","--start","0"], {"rc":0,"out":{"out.pdf":True}}, note="start0 fact recorded"),
 B("B58-deskew-nan", ["deskew","{in}","{d}/out.pdf","--max-angle","NaN"], {"rc":2,"absent":["out.pdf"]}),
 B("B59-headerfooter-none", ["header-footer","{in}","{d}/out.pdf"], {"rc":2,"absent":["out.pdf"]}),
 B("B60-nup-cols0", ["nup","{in}","{d}/out.pdf","--cols","0"], {"rc":2,"absent":["out.pdf"]}),
 B("B61-nup-cols-neg", ["nup","{in}","{d}/out.pdf","--cols","-1"], {"rc":2,"absent":["out.pdf"]}),
 B("B62-bench-iter0", ["bench","{in}","--iterations","0"], {"rc":2,"stdout_lacks":"Performance Benchmark"}),
 C("B63-redact-page-oob", ["redact-region","{in}","{d}/out.pdf","--rect","0,0,10,10","--page","99"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 C("B64-redact-page0", ["redact-region","{in}","{d}/out.pdf","--rect","0,0,10,10","--page","0"], {"rc":2,"absent":["out.pdf"]}, setup=cp_setup("three")),
 B("B65-flatten-page-oob-1p", ["flatten","{in}","{d}/out.pdf","--page","2"], {"rc":2,"absent":["out.pdf"]}),
 B("B66-rotate-foreign-page", ["rotate","{in}","{d}/out.pdf","--page","1"], {"rc":2,"absent":["out.pdf"]}),
 B("B67-opacity-over1", ["watermark","{in}","{d}/out.pdf","--text","X","--opacity","10"], {"rc":2,"absent":["out.pdf"]}, note="expectation set after BEFORE run showed rc0 acceptance"),
 B("B68-int-overflow", ["render","{in}","{d}/r","--dpi","9999999999"], {"rc":2,"absent":["r"]}),
)
def H(cid, argv, outname=None, **kw):
    exp = {"rc":0}
    if outname: exp["out"] = {outname: True}
    return C(cid, argv, exp, setup=cp_setup("basic"), **kw)
add(
 H("C01-info", ["info","{in}"], note="payload"),
 H("C02-text", ["text","{in}","{d}/out.txt"], "out.txt"),
 H("C03-render", ["render","{in}","{d}/r","--dpi","72"], "r/page-001.png"),
 H("C04-flatten", ["flatten","{in}","{d}/out.pdf"], "out.pdf"),
 H("C05-compress", ["compress","{in}","{d}/out.pdf","--preset","LOSSLESS"], "out.pdf"),
 H("C06-autocrop", ["auto-crop","{in}","{d}/out.pdf","--margin","2"], "out.pdf"),
 H("C07-watermark", ["watermark","{in}","{d}/out.pdf","--text","CONFIDENTIAL"], "out.pdf"),
 H("C08-headerfooter", ["header-footer","{in}","{d}/out.pdf","--header","H","--footer","F"], "out.pdf"),
 H("C09-bates", ["bates","{in}","{d}/out.pdf","--prefix","B-"], "out.pdf"),
 H("C10-repair", ["repair","{in}","{d}/out.pdf"], "out.pdf"),
 H("C11-rotate", ["rotate","{in}","{d}/out.pdf","--degrees","90"], "out.pdf"),
 H("C12-mirror-h", ["mirror-h","{in}","{d}/out.pdf"], "out.pdf"),
 H("C13-mirror-v", ["mirror-v","{in}","{d}/out.pdf"], "out.pdf"),
 H("C14-grayscale", ["grayscale","{in}","{d}/out.pdf"], "out.pdf"),
 H("C15-background", ["background","{in}","{d}/out.pdf","--color","FFEEEE"], "out.pdf"),
 H("C16-deskew", ["deskew","{in}","{d}/out.pdf"], "out.pdf"),
 H("C17-scale", ["scale","{in}","{d}/out.pdf","--paper","A4","--fit","page"], "out.pdf"),
 H("C18-reverse", ["reverse","{in}","{d}/out.pdf"], "out.pdf"),
 H("C19-nup", ["nup","{in}","{d}/out.pdf","--cols","2","--rows","2"], "out.pdf"),
 H("C20-sanitize", ["sanitize","{in}","{d}/out.pdf"], "out.pdf"),
 H("C21-toc", ["toc","{in}","{d}/out.pdf"], "out.pdf"),
 H("C22-bench", ["bench","{in}","--dpi","72","--iterations","1"]),
 H("C23-redact-region", ["redact-region","{in}","{d}/out.pdf","--rect","0,0,100,100","--remove"], "out.pdf"),
 H("C24-redact-words", ["redact-words","{in}","{d}/out.pdf","--words","Sample","--remove"], "out.pdf"),
 H("C25-redact-pattern", ["redact-pattern","{in}","{d}/out.pdf","--pattern","Sample","--remove"], "out.pdf"),
 C("C26-merge", ["merge","{d}/out.pdf","{in}","{in2}"], {"rc":0,"out":{"out.pdf":True}},
   setup=lambda d,fx: (shutil.copy(fx["basic"], os.path.join(d,"a.pdf")), shutil.copy(fx["three"], os.path.join(d,"b.pdf")), {"in":os.path.join(d,"a.pdf"),"in2":os.path.join(d,"b.pdf")})[2]),
 C("C27-split", ["split","{in}","{d}/s","--pages-per","2"], {"rc":0,"out":{"s/part-001.pdf":True,"s/part-002.pdf":True}}, setup=cp_setup("three")),
 C("C28-pages", ["pages","{in}","{d}/out.pdf","--range","2-3"], {"rc":0,"out":{"out.pdf":True}}, setup=cp_setup("three")),
 C("C29-flatten-quiet", ["flatten","{in}","{d}/out.pdf","--quiet"], {"rc":0,"stdout_lacks":"flattened","out":{"out.pdf":True}}, setup=cp_setup("basic")),
 C("C30-info-quiet-payload", ["info","{in}","--quiet"], {"rc":0,"stdout_has":"Pages:"}, setup=cp_setup("basic"), note="quiet does not suppress info payload (documented)"),
)
def D(cid, kind, argv_tmpl, extra_expect=None):
    exp = {"rc":1}
    if extra_expect: exp.update(extra_expect)
    return C(cid, argv_tmpl, exp, setup=cp_setup(kind))
add(
 D("D01-info-garbage","garbage",["info","{in}"]),
 D("D02-info-truncated","trunc",["info","{in}"]),
 D("D03-info-empty","empty",["info","{in}"]),
 D("D04-info-missing","basic",["info","{d}/nope.pdf"]),
 D("D05-text-garbage","garbage",["text","{in}","{d}/out.txt"], {"absent":["out.txt"]}),
 D("D06-text-truncated","trunc",["text","{in}","{d}/out.txt"], {"absent":["out.txt"]}),
 D("D07-flatten-garbage","garbage",["flatten","{in}","{d}/out.pdf"], {"absent":["out.pdf"]}),
 D("D08-flatten-empty","empty",["flatten","{in}","{d}/out.pdf"], {"absent":["out.pdf"]}),
 D("D09-render-garbage","garbage",["render","{in}","{d}/r"], {"absent":["r"]}),
 D("D10-render-missing","basic",["render","{d}/nope.pdf","{d}/r"], {"absent":["r"]}),
 D("D11-split-garbage","garbage",["split","{in}","{d}/s"], {"absent":["s"]}),
 D("D12-split-missing","basic",["split","{d}/nope.pdf","{d}/s"], {"absent":["s"]}),
 D("D13-compress-garbage","garbage",["compress","{in}","{d}/out.pdf"], {"absent":["out.pdf"]}),
 D("D14-repair-garbage","garbage",["repair","{in}","{d}/out.pdf"], {"absent":["out.pdf"]}),
 D("D15-repair-empty","empty",["repair","{in}","{d}/out.pdf"], {"absent":["out.pdf"]}),
 D("D16-pages-garbage","garbage",["pages","{in}","{d}/out.pdf","--range","1"], {"absent":["out.pdf"]}),
 D("D17-nup-garbage","garbage",["nup","{in}","{d}/out.pdf"], {"absent":["out.pdf"]}),
 D("D18-bench-garbage","garbage",["bench","{in}"], {"stdout_lacks":"Performance Benchmark"}),
 D("D19-bench-missing","basic",["bench","{d}/nope.pdf"], {"stdout_lacks":"Performance Benchmark"}),
 D("D20-watermark-garbage","garbage",["watermark","{in}","{d}/out.pdf","--text","X"], {"absent":["out.pdf"]}),
)
def merge_corrupt_setup(d, fx):
    a = os.path.join(d,"a.pdf"); shutil.copy(fx["basic"], a)
    g = os.path.join(d,"garbage.pdf"); shutil.copy(fx["garbage"], g)
    return {"in":a, "garbage":g}
add(
 C("D21-merge-corrupt-2nd", ["merge","{d}/out.pdf","{in}","{garbage}"], {"rc":1,"absent":["out.pdf"]}, setup=merge_corrupt_setup),
)
add(
 C("E01-flatten-existing-noforce", ["flatten","{in}","{out}"], {"rc":2,"unchanged":["out.pdf"]}, setup=sentinel_setup()),
 C("E02-flatten-existing-force", ["flatten","{in}","{out}","--force"], {"rc":0}, setup=sentinel_setup()),
 C("E03-split-existing-part-noforce", ["split","{in}","{d}/s"], {"rc":2,"unchanged":["s/part-001.pdf"]},
   setup=lambda d,fx: (shutil.copy(fx["three"], os.path.join(d,"in.pdf")), os.makedirs(os.path.join(d,"s")), open(os.path.join(d,"s","part-001.pdf"),"w").write("SENTINEL"),
                       {"in":os.path.join(d,"in.pdf")})[3]),
 C("E04-split-existing-part-force", ["split","{in}","{d}/s","--force"], {"rc":0},
   setup=lambda d,fx: (shutil.copy(fx["three"], os.path.join(d,"in.pdf")), os.makedirs(os.path.join(d,"s")), open(os.path.join(d,"s","part-001.pdf"),"w").write("SENTINEL"),
                       {"in":os.path.join(d,"in.pdf")})[3]),
 C("E05-render-existing-png-noforce", ["render","{in}","{d}/r"], {"rc":2,"unchanged":["r/page-001.png"]},
   setup=lambda d,fx: (shutil.copy(fx["basic"], os.path.join(d,"in.pdf")), os.makedirs(os.path.join(d,"r")), open(os.path.join(d,"r","page-001.png"),"w").write("SENTINEL"),
                       {"in":os.path.join(d,"in.pdf")})[3]),
 C("E06-merge-out-eq-input1-force", ["merge","{in}","{in}","{in2}","--force"], {"rc":2,"unchanged":["a.pdf"]},
   setup=lambda d,fx: (shutil.copy(fx["basic"], os.path.join(d,"a.pdf")), shutil.copy(fx["basic"], os.path.join(d,"b.pdf")),
                       {"in":os.path.join(d,"a.pdf"),"in2":os.path.join(d,"b.pdf")})[2]),
 C("E07-merge-out-eq-input1-noforce", ["merge","{in}","{in}","{in2}"], {"rc":2,"unchanged":["a.pdf"]},
   setup=lambda d,fx: (shutil.copy(fx["basic"], os.path.join(d,"a.pdf")), shutil.copy(fx["basic"], os.path.join(d,"b.pdf")),
                       {"in":os.path.join(d,"a.pdf"),"in2":os.path.join(d,"b.pdf")})[2]),
 C("E08-flatten-dotdot-samefile", ["flatten","{d}/sub/../in.pdf","{in}","--force"], {"rc":2,"unchanged":["in.pdf"]},
   setup=lambda d,fx: (os.makedirs(os.path.join(d,"sub")), shutil.copy(fx["basic"], os.path.join(d,"in.pdf")), {"in":os.path.join(d,"in.pdf")})[2]),
)
def symlink_setup(d, fx):
    real = os.path.join(d,"real.pdf"); shutil.copy(fx["basic"], real)
    link = os.path.join(d,"link.pdf"); os.symlink(real, link)
    return {"in":link, "real":real}
add(
 C("E09-flatten-symlink-alias-samefile", ["flatten","{in}","{real}","--force"], {"rc":2,"unchanged":["real.pdf"]}, setup=symlink_setup),
 C("E10-flatten-samefile-plain-force", ["flatten","{in}","{in}","--force"], {"rc":2,"unchanged":["basic.pdf"]}, setup=cp_setup("basic")),
)
def merge_sentinel_setup(d, fx):
    m = merge_corrupt_setup(d, fx); out = os.path.join(d,"out.pdf"); open(out,"w").write("SENTINEL-GOOD")
    m["out"] = out; return m
add(C("E11-merge-corrupt-force-preserves-out", ["merge","{out}","{in}","{garbage}","--force"], {"rc":1,"unchanged":["out.pdf"]}, setup=merge_sentinel_setup))
add(
 C("F01-info-encrypted-nopw", ["info","{in}"], {"rc":1}, setup=cp_setup("enc")),
 C("F02-info-encrypted-correctpw", ["info","{in}","--password",SECRET], {"rc":0,"stdout_has":"Pages:","stderr_lacks":SECRET,"stdout_lacks":SECRET}, setup=cp_setup("enc")),
 C("F03-text-encrypted-correctpw", ["text","{in}","{d}/out.txt","--password",SECRET], {"rc":0,"out":{"out.txt":True},"stderr_lacks":SECRET,"stdout_lacks":SECRET}, setup=cp_setup("enc")),
 C("F04-text-encrypted-wrongpw", ["text","{in}","{d}/out.txt","--password",WRONG], {"rc":1,"absent":["out.txt"],"stderr_lacks":WRONG,"stdout_lacks":WRONG}, setup=cp_setup("enc")),
 C("F05-flatten-encrypted-correctpw", ["flatten","{in}","{d}/out.pdf","--password",SECRET], {"rc":1,"absent":["out.pdf"],"stderr_lacks":SECRET}, setup=cp_setup("enc"), note="native pageFlatten rejects encrypted docs even with correct user/owner pw (verified manually); clean rc1 residual"),
 C("F06-info-encrypted-eqpw", ["info","{in}",f"--password={SECRET}"], {"rc":0,"stdout_has":"Pages:"}, setup=cp_setup("enc")),
 C("F07-merge-encrypted-nopw", ["merge","{d}/out.pdf","{in}","{in}"], {"rc":1,"absent":["out.pdf"]}, setup=cp_setup("enc"), note="merge has no password API; must fail cleanly no partial"),
 C("F08-render-encrypted-correctpw", ["render","{in}","{d}/r","--password",SECRET], {"rc":0,"out":{"r/page-001.png":True},"stderr_lacks":SECRET}, setup=cp_setup("enc")),
)
add(
 C("G01-valid-content-txt-ext", ["info","{in}"], {"rc":0,"stdout_has":"Pages:"},
   setup=lambda d,fx: (shutil.copy(fx["basic"], os.path.join(d,"valid.pdf.txt")), {"in":os.path.join(d,"valid.pdf.txt")})[1]),
 C("G02-text-content-pdf-ext", ["info","{in}"], {"rc":1},
   setup=lambda d,fx: (open(os.path.join(d,"fake.pdf"),"w").write("hello not pdf"), {"in":os.path.join(d,"fake.pdf")})[1]),
 C("G03-flatten-out-txt-ext", ["flatten","{in}","{d}/out.txt"], {"rc":0,"out":{"out.txt":True}}, setup=cp_setup("basic"), note="extension ignored fact"),
 C("G04-text-out-pdf-ext", ["text","{in}","{d}/out.pdf"], {"rc":0,"out":{"out.pdf":True}}, setup=cp_setup("basic"), note="extension ignored fact"),
 C("G05-render-outdir-is-file", ["render","{in}","{d}/afile"], {"rc":1},
   setup=lambda d,fx: (shutil.copy(fx["basic"], os.path.join(d,"in.pdf")), open(os.path.join(d,"afile"),"w").write("x"), {"in":os.path.join(d,"in.pdf")})[2]),
 C("G06-flatten-missing-parent", ["flatten","{in}","{d}/no/dir/out.pdf"], {"rc":0,"out":{"no/dir/out.pdf":True}}, setup=cp_setup("basic"), note="expectation revised: BEFORE proved parents auto-created (consistent with split/render)"),
 C("G07-stdin-dash-not-claimed", ["info","-"], {"rc":1}, setup=cp_setup("basic"), stdin_file=True, note="FACT ONLY: stdin not claimed in help"),
 C("G08-stdout-dash-not-claimed", ["text","{in}","{d}/-"], {"rc":0,"out":{"-":True}}, setup=cp_setup("basic"), note="FACT: '-' is a literal relative filename, not stdout (path placed in case dir for determinism)"),
 C("G09-info-locale-de", ["info","{in}"], {"rc":0,"stdout_has":"595.0"}, setup=cp_setup("basic"), java_args=["-Duser.language=de","-Duser.country=DE"]),
 C("G10-flatten-locale-de", ["flatten","{in}","{d}/out.pdf"], {"rc":0,"stdout_has":"(0."}, setup=cp_setup("basic"), java_args=["-Duser.language=de","-Duser.country=DE"], note="elapsed seconds dot-decimal; may be flaky if 0.00x format (0.xx)"),
)

def snapshot(d):
    out = {}; dirs = set()
    for root, subdirs, files in os.walk(d):
        for sd in subdirs:
            dirs.add(os.path.relpath(os.path.join(root, sd), d))
        for f in files:
            p = os.path.join(root, f); rel = os.path.relpath(p, d)
            out[rel] = sha(p)
    return out, dirs

def exists(post, dirs, name):
    return name in post or name in dirs

def run_case(case, fx):
    d = tempfile.mkdtemp(prefix="jp20case.", dir=TMPROOT)
    res = {"id": case["id"], "note": case.get("note","")}
    try:
        named = case["setup"](d, fx) if case["setup"] else {}
        named["d"] = d
        argv = [a.format(**named) if "{" in a else a for a in case["argv"]]
        res["argv"] = [a.replace(d, "$DIR") for a in argv]
        pre, pre_dirs = snapshot(d)
        env = dict(os.environ, JAVA_TOOL_OPTIONS="-Djava.awt.headless=true")
        cmd = ["java", "--enable-native-access=ALL-UNNAMED", *case["java_args"], "-cp", CP,
               "stirling.software.jpdfium.JpdfiumCli", *argv]
        stdin_data = None
        t0 = time.time()
        try:
            pr = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=case["timeout"],
                                input=open(named["in"],"rb").read().decode("iso-8859-1") if case["stdin_file"] and "in" in named else None)
            res["rc"] = pr.returncode; res["duration_s"] = round(time.time()-t0,2)
            res["stdout"] = pr.stdout; res["stderr"] = pr.stderr
        except subprocess.TimeoutExpired as e:
            res["rc"] = "TIMEOUT"; res["duration_s"] = round(time.time()-t0,2)
            res["stdout"] = (e.stdout or b"").decode("utf-8","replace") if e.stdout else ""
            res["stderr"] = (e.stderr or b"").decode("utf-8","replace") if e.stderr else ""
        res["stderr_clean"] = "\n".join(l for l in res["stderr"].splitlines() if not l.startswith("Picked up JAVA_TOOL_OPTIONS"))
        post, post_dirs = snapshot(d)
        res["post_dirs"] = sorted(post_dirs)
        res["new_files"] = sorted(set(post) - set(pre))
        res["changed_files"] = sorted(k for k in post if k in pre and post[k] != pre[k])
        res["post_files"] = sorted(post)
        exp = case["expect"]; fails = []
        if "rc" in exp:
            want = exp["rc"] if isinstance(exp["rc"], list) else [exp["rc"]]
            if res["rc"] not in want: fails.append(f"rc={res['rc']} want {want}")
        for name, want in exp.get("out", {}).items():
            got = exists(post, post_dirs, name)
            if got != want: fails.append(f"out {name} exists={got} want {want}")
        for name in exp.get("absent", []):
            if exists(post, post_dirs, name) and not exists(pre, pre_dirs, name): fails.append(f"absent {name} present")
        for name in exp.get("unchanged", []):
            if name in pre and post.get(name) != pre[name]: fails.append(f"unchanged {name} changed")
            if name not in pre: fails.append(f"unchanged {name} not in pre")
        if "stdout_has" in exp and exp["stdout_has"] not in res["stdout"]: fails.append(f"stdout lacks {exp['stdout_has']!r}")
        if "stdout_lacks" in exp and exp["stdout_lacks"] in res["stdout"]: fails.append(f"stdout has forbidden {exp['stdout_lacks']!r}")
        if "stderr_has" in exp and exp["stderr_has"] not in res["stderr_clean"]: fails.append(f"stderr lacks {exp['stderr_has']!r}")
        if "stderr_lacks" in exp and exp["stderr_lacks"] in res["stderr_clean"]: fails.append(f"stderr LEAKS {exp['stderr_lacks']!r}")
        if "stdout_lacks" in exp and exp["stdout_lacks"] == SECRET and SECRET in res["stdout"]: fails.append("stdout LEAKS SECRET")
        res["verdict"] = "PASS" if not fails else "FAIL"
        res["fails"] = fails
        res["stdout_head"] = res["stdout"][:300].replace("\n","\\n")
        res["stderr_head"] = res["stderr_clean"][:300].replace("\n","\\n")
    except Exception as e:
        res["verdict"] = "HARNESS-ERROR"; res["fails"] = [repr(e)]
    finally:
        shutil.rmtree(d, ignore_errors=True)
    return res

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--label", required=True); ap.add_argument("--only")
    args = ap.parse_args()
    only = set(args.only.split(",")) if args.only else None
    base = tempfile.mkdtemp(prefix="jp20fx.", dir=TMPROOT)
    try:
        fx = build_fixtures(base)
        cases = [c for c in CASES if only is None or c["id"] in only]
        print(f"[{args.label}] {len(cases)} cases, fixtures in {base}")
        results = []
        with concurrent.futures.ThreadPoolExecutor(max_workers=2) as ex:
            futs = {ex.submit(run_case, c, fx): c["id"] for c in cases}
            for fut in concurrent.futures.as_completed(futs):
                r = fut.result(); results.append(r)
                print(f"{r['verdict']:7} {r['id']:42} rc={r.get('rc')} {'; '.join(r.get('fails',[]))}", flush=True)
        results.sort(key=lambda r: r["id"])
        outdir = f"{WT}/subagents/jp20-cli/results"; os.makedirs(outdir, exist_ok=True)
        with open(f"{outdir}/{args.label}.json","w") as f: json.dump(results, f, indent=1)
        npass = sum(1 for r in results if r["verdict"]=="PASS")
        with open(f"{outdir}/{args.label}.md","w") as f:
            f.write(f"# JP20 CLI torture ({args.label}) - {npass}/{len(results)} PASS\n\n")
            f.write("| case | verdict | rc | fails | stdout_head | stderr_head |\n|---|---|---|---|---|---|\n")
            for r in results:
                f.write(f"| {r['id']} | {r['verdict']} | {r.get('rc')} | {'; '.join(r.get('fails',[]))[:160]} | {r.get('stdout_head','')[:110]} | {r.get('stderr_head','')[:110]} |\n")
        print(f"[{args.label}] PASS {npass}/{len(results)} -> results/{args.label}.json|md")
    finally:
        shutil.rmtree(base, ignore_errors=True)

if __name__ == "__main__":
    main()
