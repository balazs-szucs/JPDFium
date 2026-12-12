# jp20-attach - Embedded files / attachments API

Branch: `fix/jp20-attach-metadata-af` (worktree `~/IdeaProjects/wt-jp20-attach`, base `af02f44e2`)
Code commit: `49cb151c8` (pushed to fork `balazs-szucs/JPDFium`, no PR; this report-hash line rides a follow-up docs commit)
Date: 2026-12-12. Machine load 80–130 during runs (18 cores, parallel agents);
gradle wall times inflated. All test runs headless, one gradle lane at a time.
Real natives: `native/dist/darwin-arm64` copied from `wt-dos-jpdfium` (same pin
`pdfium-20261207-d70edea`; dist is gitignored, not committed).

## Inventory (pre-fix surface)

| surface | pre-fix | gap |
|---|---|---|
| `PdfDocument.attachments()/addAttachment(name,bytes)/deleteAttachment(i)` | list/add/delete by index | no metadata, no replace, no find-by-key |
| `doc.Attachment(index,name,data)` + `extension()/hasData()` | name+bytes only | no dates, /Params /Size//CheckSum, /Desc, MIME, AFRelationship, name-tree key |
| `doc.PdfAttachments` (raw) | count/list/get/add/delete | HasKey/GetStringValue bound but **unused**; no setters, no annot linkage |
| `panama.AttachmentBindings` | 9 handles | `GetValueType/SetStringValue/GetDescription/GetSubtype/GetAFRelationship` + all `EPDF*` attachment symbols unbound |
| FileAttachment annotations | `PdfAnnotations.list()` shows type only | `FPDFAnnot_GetFileAttachment/AddFileAttachment` unbound; annot-only files invisible to `attachments()` |
| Save | full rewrite (`save*`) + `saveBytesIncremental()` | delete residue undocumented in API |

Upstream surface (fetched `fpdf_attachment.h` @ pdfium main + `epdf_attachment.h`
@ embedpdf/pdfium `embedpdf/main`, cross-checked with `nm` on the pinned
`libpdfium.dylib`): standard getters exist for value-type, string params,
description, subtype, AFRelationship; EmbedPDF adds name-tree key/index-by-key,
integer params, `SetSubtype/SetName/SetDescription`, streaming extract.
**No `SetAFRelationship` exists upstream, in EPDF, or in the bridge** - verified
by header fetch + symbol table (see Residuals).

## Fixtures & truth (pikepdf 10.18.4 / qpdf 12.4.2)

Generator: `subagents/jp20-attach/gen_fixtures.py` → fixtures in
`jpdfium/src/test/resources/pdfs/general/attachment-*.pdf` (in `general/`, not
a new subdir: `SampleBase` path-sorts resource PDFs and uses the first as every
sample's default input), hashes in `truth.json`.
Cross-checked: `qpdf --list-attachments`, `qpdf --show-attachment=<key> | sha256sum`
(keys are name-tree keys: `--show-attachment=dup.txt` → "attachment dup.txt not found"),
`qpdf --check` clean on all fixtures.

- `attachment-multi-af.pdf` (PDF 2.0): 5 files covering all AFRelationship values
  (Source/Data/Alternative/Supplement/Unspecified), scrambled insertion into a
  sorted name tree, `/Desc` + MIME subtype each, Params
  CreationDate=`D:20230102030405Z`, ModDate=`D:20240102030405Z`,
  Size correct except `e-unspec.txt` (stored 29, actual 22 - deliberate lie).
- `attachment-dup-uf.pdf`: keys `one.txt`/`two.txt`, both filespecs `/UF=/F=dup.txt`.
- `attachment-annot-linked.pdf`: name-tree entry + FileAttachment annot whose `/FS` is the
  **same indirect filespec object** (pikepdf objgen equal), AF=/Data.
- `pdfjs_annotation-fileattachment.pdf` (existing corpus): annot-only FS, no
  name tree; filespec has `/UF` but **no `/F`**, `/EF` has only `/F`.

## Baseline probe (pre-fix code, current API only) - counts & hashes

Probe run (`AttachmentBaselineProbeTest`, since removed) on HEAD pre-fix:

```
multi-af count=5 (order a,b,c,d,e despite scrambled insertion)
  [0] a-source.txt  len=136  sha=79f4ceedc1a17053... (matches pikepdf+qpdf)
  [1] b-data.bin    len=1024 sha=785b0751fc2c53dc... (bytes 0..255 x4)
  [2] c-alt.txt     len=22   sha=36babf0000b2f4cc...
  [3] d-supp.txt    len=21   sha=c62076abf1889849...
  [4] e-unspec.txt  len=22   sha=641cec7fb2d2fbec...
dup-uf count=2, both name=dup.txt, hashes 48a60180... / 2b016169... (distinct)
addAttachment("one.txt")=false (key exists), count 2->2
addAttachment("dup.txt")=true  (key free although UF collides), count 2->3
addAttachment("")=false ; addAttachment("empty.bin",0)=true, len=0
pdfjs annot-only: attachments()=0, page annots=[FILE_ATTACHMENT contents=Test.txt]
insert b,a,c -> listed a,b,c (name-tree order, not insertion)
```

Extraction was already byte-identical on the name-tree path; everything else
(dates/params/AF/key/annot linkage/replace/ModDate-on-add) was missing.

## Hash-equality table (post-fix, Java vs pikepdf/qpdf truth)

`AttachmentApiTest` (14 tests) - all payloads SHA-256 compared to `truth.json`:

| file (key) | Java sha256 == pikepdf == qpdf --show-attachment | len |
|---|---|---|
| a-source.txt | `79f4ceedc1a170532bfa820896ccf8d78fdb25d18cc87bf11b93491885a789ec` ✓ | 136 |
| b-data.bin | `785b0751fc2c53dc14a4ce3d800e69ef9ce1009eb327ccf458afe09c242c26c9` ✓ | 1024 |
| c-alt.txt | `36babf0000b2f4cc7da7170a712d736ddd93b2a399f1c847ad741dd127682398` ✓ | 22 |
| d-supp.txt | `c62076abf188984947173c0a893d1afdbac40313afec434a9ee984b56b99d7f3` ✓ | 21 |
| e-unspec.txt | `641cec7fb2d2fbecd9be19154b33e8fe45db3bc07e0c0d8f17df995388694c6e` ✓ | 22 |
| dup-uf one.txt (UF dup.txt) | `48a601807ec482141fe7e6b18d927fe73eddb1427ec15fbee83a3150f45afb84` ✓ | 17 |
| dup-uf two.txt (UF dup.txt) | `2b016169ec875bc884f9a6def1fdeb90b4e013d83bb271e2d200562f589e3d05` ✓ | 18 |
| annot-linked.txt | `6bbe82b782bf24a0f9d502e6cb83feab3bdd0b64fffabef7be7a91878d772aef` ✓ | 33 |
| pdfjs annot Test.txt | pikepdf: 15 B `Test attachment` sha `1fe1c1a0...`; Java: **0 B** (UF-only gap, below) | 15/0 |

Params reported (post-fix): CreationDate/ModDate exact fixture strings;
stored Size via EPDF integer (136/1024/22/21/**29(lie)** - `paramSizeMatchesData`
true×4, false on e-unspec); CheckSum: PDFium returns `<UPPERHEX>` bracketed -
normalized to lowercase and verified `checkSumHex == md5(data)` for all 5 +
Java-added + empty files; AFRelationship read for all 5 values; MIME + /Desc exact.

Counts before/after (in-test): multi 5 (unchanged by reads); dup add-existing-key
2→2 (rejected), add-free-key `dup.txt` 2→3, empty-name rejected, empty-payload
3→4; ordering probe 0→3 listed a,b,c; replace keeps count (5→5, 1→1);
annot-add: tree count stays 0, annot file readable; deletes: linked 1→0 (tree),
multi delete-all 5→0.

## Residue after delete (baseline outputs, pikepdf decoded/raw scans; outputs deleted)

`subagents/jp20-attach/scan_residue.py` + raw-stream substring search on the
original Flate bytes:

| scenario | name tree | bytes in file |
|---|---|---|
| unlinked delete-all + **full rewrite** (707 B) | empty | **gone** - none of the 5 original raw streams present |
| unlinked delete-all + **incremental save** (3968 B) | empty | **all 5 original raw Flate streams still physically present** (append-only; `FPDFDoc_DeleteAttachment` upstream: "does not remove the attachment data from the PDF file") |
| annot-linked delete + full rewrite (1409 B) | empty | **still present & reachable**: annot `/FS` (same filespec obj) EF/F decodes to `LINKED-SENTINEL-0123456789-UNIQUE`, Params intact |
| annot-linked delete + incremental (1646 B) | empty | same, reachable via annot |
| linked delete + annot removed + full rewrite (736 B) | empty | **gone** (no annot, no stream hits) |

Post-fix test asserts the logical half (tree empty; annot view still extracts
the sentinel after delete+full; purged after annot removal+full;
incremental length > full length). Byte-level purge/leak evidence above is
pikepdf/qpdf-side (Java cannot scan orphan objects). Guidance now in
`PdfAttachments.delete` javadoc.

## Fix (Java-only; no native rebuild)

- `AttachmentBindings`: +standard `GetValueType/SetStringValue/Get|SetDescription/GetSubtype/GetAFRelationship`,
  +optional EPDF `GetAttachmentKey/IndexByKey/GetIntegerValue/SetSubtype/SetName/SetDescription/GetDescription`,
  +`FPDFAnnot_Get|AddFileAttachment`, `EPDFAnnot_GetFileAttachmentForWrite` (bound, unused).
- `Attachment`: 4th component `Info` (key, description, mimeType, creation/mod
  dates, paramSize, raw checkSum, AFRelationship name) with preserved
  3-arg constructor; helpers `checkSumHex()` (strips PDFium `<…>` form),
  `checkSumMatchesData()`, `paramSizeMatchesData()`, `afRelationship()`.
- `AfRelationship` enum (Source/Data/Alternative/Supplement/Unspecified/UNKNOWN).
- `PdfAttachments`: enriched `get/list` snapshots; `indexOfKey/findByKey`,
  `hasParam/paramType/paramString/paramInt/setParam`, `setDescription/setMimeType/setName`,
  `replaceFile` (restores Subtype+ModDate, refreshes Size/CheckSum/CreationDate;
  /Desc+/AFRelationship survive SetFile), `add` now stamps `/ModDate`
  (PDFium SetFile stamps only CreationDate/Size/CheckSum - qpdf parity),
  `fileAttachment(annot | page,idx)`, `addFileAttachment(doc, annot|page,idx,…)` (annot-local, not in tree).
- `PdfDocument`: `attachmentByKey`, `replaceAttachment`, `setAttachmentParam/Description/MimeType/Name` (mark-modified on success).
- `PdfPage`: `fileAttachment(annotIndex)`, `addFileAttachment(annotIndex,…)`.

## Verification

- `./gradlew :jpdfium:integrationTest --tests "*AttachmentApiTest*"` - **pass 14/14**
  (first run 9/14 exposed the `<HEX>` CheckSum form and the UF-only gap; both addressed/documented;
  rerun after fixture relocation to `pdfs/general/` also pass).
- Regression lane: `integrationTest` NativeModeAuditTest + ContentModificationTrackingTest +
  FlattenApiTest - **BUILD SUCCESSFUL**.
- `./gradlew runSample -Psample=11` - **pass**; pikepdf scan of its outputs: Java-added
  `greeting.txt`/`data.csv` carry CreationDate+ModDate (equal, `D:20261212005335`), correct
  Size and MD5 CheckSum, no AF/Subtype (SetFile defaults); pre-existing `linked.txt` keeps
  AF=/Data + fixture dates; `*-no-attachments.pdf` still carries the sentinel via the annot FS.
- Discrimination (stash-free): detached worktree at parent `af02f44e2` + test/fixture copy only →
  `AttachmentApiTest` **fails to compile** (cannot-find-symbol on the new API), 0 tests run.
  Baseline probe on parent (above) additionally shows the old API had no metadata at all.
- Checkstyle: `checkstyleTest` pass; `checkstyleMain` fails with 11 pre-existing
  OneStatementPerLine/MultipleVariableDeclarations warnings in PdfDiff/PdfAutoCrop/
  PdfDocument:1484 - none in touched files (verified in the checkstyle XML report).

## Residuals

1. **AFRelationship write**: no setter in upstream `fpdf_attachment.h`, EPDF
   `epdf_attachment.h`, or the bridge (header fetch + `nm` symbol lists).
   Read works for all five values + UNKNOWN fallback. Trap proven in test:
   `setParam(..,"AFRelationship","Data")` writes `/Params` (wrong dict) and
   leaves the filespec value unchanged. A write needs a new native setter
   (EmbedPDF fork `CPDF_FileSpec` or a qpdf bridge op) - out of Java-only scope.
2. **UF-only filespecs** (filespec `/UF` present, `/F` absent, `/EF` only `/F`):
   PDFium `CPDF_FileSpec::GetFileStream` only finds EF streams keyed by a
   filespec name entry present (`UF→EF/UF`, `F→EF/F`, …), so
   `FPDFAttachment_GetFile` returns empty and `/Params` are unreachable
   (pdfjs fixture), while pikepdf/qpdf read `EF/F` directly. Affects annot
   and name-tree files alike; PDFium/qpdf-written files carry both names.
   No Java workaround (no generic dict edit); needs native-side fallback.
3. **Delete residue**: incremental saves always retain deleted bytes
   (append-only upstream semantics); full rewrites retain bytes reachable
   from a FileAttachment annot sharing the filespec. Documented in javadoc;
   purging requires annot removal + full rewrite (or qpdf `--remove-unreferenced-resources`).
4. Stock (non-EmbedPDF) PDFium builds: EPDF-only reads (stored Size, tree key,
   SetSubtype/SetName) degrade to empty/false; tests `assumeTrue` those handles.
5. `Attachment` record gained a 4th component (`Info`); the 3-arg constructor
   and accessors are preserved, but `equals/hashCode/toString` now include
   `info`, and record-component reflection sees 4 components.
