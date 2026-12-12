# ua-checker-lite: human fixture

`input.pdf` is a genuinely tagged PDF (StructTreeRoot + ParentTree + MCIDs,
built by `make_fixture.py` with pikepdf) carrying four checker-lite defects:

| Defect | Rule | Expected finding |
|---|---|---|
| H1 followed by H3 | 7.2 heading order | `7.2/heading-order` |
| Figure with no `/Alt` | 7.3/1 | `7.3/1` |
| Table > TR > TD only (no TH) | 7.5/1 | `7.5/1` |
| No `/Lang` anywhere | 7.2/34 | `7.2/34` |

`structdump.txt` is the `structdump.py` traversal of `input.pdf` (catalog
facts + tree + marked-content counts). Regenerate:

```sh
python3 make_fixture.py input.pdf
python3 structdump.py input.pdf > structdump.txt
```

Verify the feature end-to-end (native-backed) with a run over this file
through `PdfUaChecker.check(doc)`, or the pure core via
`PdfUaCheckerTest` (headless):

```sh
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew :jpdfium:test \
  --tests "stirling.software.jpdfium.doc.PdfUaCheckerTest" --no-build-cache
```

Checker-lite is a triage subset of PDF/UA-1, not a conformance claim:
raw structure types only (no RoleMap), catalog `/Lang` unread (wrapper
exposes no accessor), content-stream rules out of scope. veraPDF remains
the conformance oracle.
