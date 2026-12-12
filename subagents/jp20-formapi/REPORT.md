# JP20 Form Field API - report

Branch: `fix/jp20-formapi-zoo` (base `af02f44e2`), worktree `wt-jp20-formapi`.
Fork push target: `balazs-szucs/JPDFium` branch `fix/jp20-formapi-zoo` (no PR).

## API inventory (before)

| Surface | Entry points |
|---|---|
| Read | `PdfFormReader.readAll(rawDoc, pages)` / `readPage(...)` → `List<FormField>` one entry **per widget annot** (`pageIndex,name,type,value,exportValue,checked,readOnly,required,tooltip,options,selectedOptionIndices,rect`). No `PdfDocument` convenience wrapper; caller must hold page handles open (samples S30/S59 show the dance). |
| Write | `PdfFormFiller.fill(doc).text/check/uncheck/checkbox/radio/select/selectByIndex/selectMultiple/selectByIndices/fromMap(...).flatten().apply()/applyAndSave()` → `FillResult(filled,skipped,flattenedPages)`. Read-only fields silently skipped by the annot loop (reported in `skipped`). |
| Types | `FormFieldType`: UNKNOWN/PUSHBUTTON/CHECKBOX/RADIO/COMBOBOX/LISTBOX/TEXT/SIGNATURE (PDFium codes 0-7). No Sig-set, pushbutton-action, reset-to-default, or `/DV` accessor anywhere. |

## Zoo (repro)

`make_zoo.py` (pikepdf) → `zoo/zoo.pdf` + `zoo/truth.json`; independent
inheritance-resolving truth: `truth.py`; saved-file checker: `check_saved.py`
(terminal-field `/V` resolved from the field dict itself - not kid `/V` - plus
per-kid `/AS` and AP stream text). 18 terminal fields, 21 widgets, 2 pages:

Tx merged, Tx parent-inherited (bare kid p2, required), nested `person.name`,
readonly calculated Tx (`AA/C` JS + `/CO`), password Tx, two-widget Tx,
widget-less orphan Tx, hidden-widget Tx, combo (Opt export≠label), editable
combo, multi-select listbox, parent-inherited choice, merged checkbox,
separate checkbox (custom `/OnState`), two-widget checkbox, 3-kid radio group,
pushbutton, empty signature. `qpdf --check` clean; `mutool draw -F txt` renders
the AP values.

Note on zoo bug found by probing: PDFium/pdf.js multi-select bit is `1<<21`
(2097152); the first zoo used `1<<20`, which PDFium treats as single-select
(only last selection kept). Corrected in generator; discrimination confirmed
by toggling only that bit (multi then commits `V=[Green,Yellow] I=[1,3]`).

## Reader matrix (unchanged by this fix - diagnosed, see residuals)

Before = after (reader code untouched). 21 widget entries, 17 distinct names.

| Field | Type seen | Value seen | Verdict |
|---|---|---|---|
| txSimple, person.name, passwd, dupTx×2, hiddenTx | TEXT | exact | ✓ (nested qualified name, inherited values resolve) |
| inherit (p2) | TEXT, required=true | InheritV | ✓ |
| calcTotal | TEXT, readOnly=true | 42 | ✓ |
| combo | COMBOBOX | EXP-B, sel[1], opts=labels | ✓ |
| comboEdit | COMBOBOX | FreeText42 | ✓ |
| listMulti | LISTBOX | **Red only** (truth `[Red,Blue]`), sel[0,2] | ✗ scalar `value` = first element only; selection indices complete |
| inheritedChoice | LISTBOX | Two, sel[1] | ✓ |
| agreeMerged / agreeSep / agreeMulti×2 | CHECKBOX | Yes/OnState/Off, checked correct | ✓ |
| gender×3 | RADIO | Choice2, checked only on Choice2 kid, export per-kid | ✓ |
| pushBtn / signature1 | PUSHBUTTON / SIGNATURE | "" | ✓ |
| orphanTx | - | - | ✗ **invisible**: reader scans page widgets only; widget-less terminals never listed |

Coverage: fields visible 17/18 = **94.4%**; values fully correct 16/18 =
**88.9%** (orphan missing + listMulti partial). Types 17/17 visible correct.
Duplicate widgets appear as duplicate entries (dupTx, agreeMulti, gender) -
per-widget semantics, undocumented on the record.

## Filler matrix - before → after (set → save → reopen, pikepdf terminal truth)

Root cause (one class, three sites): `FORM_SelectAllText`,
`FORM_ForceToKillFocus` and the deselect loop of `FORM_SetIndexSelected`
return `FPDF_BOOL`, but `PdfFormFiller` invoked them through void
"silent" helpers. FFM `invokeExact` with a mismatched descriptor throws
`WrongMethodTypeException`, which those helpers swallow - so select-all,
focus-commit and deselect **never executed**, while errors were invisible.

| Field (op) | Before | After |
|---|---|---|
| txSimple, person.name, inherit, hiddenTx, comboEdit (text) | `FILLED-…<old>` - new text inserted at cursor, old value kept | exact replacement ✓ AP regenerated with new text |
| dupTx (text) | `FILLED-DUPFILLED-DUPDupVal` (applied per widget) | `FILLED-DUP` once ✓ (once-per-field guard) |
| txSimple clear `""`, passwd replace | clear: unchanged but **reported filled**; passwd prepended | `""` / `newpw` exact, honestly reported ✓ |
| combo (select Label A) | correct in multi-op run | `EXP-A`, I=[0], AP regenerated ✓ |
| combo (selectByIndex 2, fill2) | reader ok but **I=[1] stale, AP stale (Label B)** by pikepdf | I=[2], AP=Label C ✓ (real KillFocus commits) |
| listMulti (Green+Yellow) | only Yellow, I=[3], reported filled | `[Green,Yellow]`, I=[1,3] ✓ (+post-verify of committed selection) |
| inheritedChoice (Three) | correct | correct, kid `/V` no longer written ✓ |
| agreeMerged (uncheck) | correct | correct ✓ |
| agreeSep (uncheck, separate widget) | **parent `/V` stayed `/OnState`**, kid got string `/V=/Off` (MuPDF/qpdf resolve parent → still checked) | parent `/V=/Off`, AS=/Off, no kid `/V` ✓ (KillFocus before verify) |
| agreeMulti (check, 2 widgets) | parent `/V=/Off`, kid1 AS=Yes/kid2 AS=Off split-brain | parent `/V=/Yes`, both AS=Yes ✓ (once-per-field) |
| gender (radio Choice3) | correct | correct ✓ |
| calcTotal (readonly), signature1, pushBtn, orphanTx, nonexistent | skipped (honest) except orphan silently unfillable | skipped, reported in `skipped` ✓ |

Coverage: legit fill attempts 13 → correct by terminal truth **4/13 (31%)
before → 13/13 (100%) after**; fill2 scenario 1/4 → 4/4. AP: regenerated by
PDFium for Tx/Ch on the fixed paths (stream text matches new `/V`, incl.
cleared field empty AP); Btn APs are state-keyed (`/Yes` vs `/Off`) so correct
`/AS`+`/V` selects the right sub-stream - no stale-AP case remains in the zoo.
`NeedAppearances` stays false and is not needed.

## Fix (PdfFormFiller.java only, +63/−41)

1. Int invokers for `FORM_SelectAllText` (abort fill if it returns 0 instead
   of inserting), `FORM_ForceToKillFocus` (all sites), `FORM_SetIndexSelected`
   deselect loop; removed the two void silent helpers that hid this.
2. Kill-focus commit before verification reads (text dict `/V` and checkbox
   toggle only land in the dict on kill-focus), and text/list handlers now
   verify the committed value/selection before reporting "filled".
3. Once-per-endpoint-field guard for TEXT/CHECKBOX/COMBOBOX/LISTBOX
   (multi-widget terminals applied once; radio group path unchanged).
4. List/combo: require `FORM_SetFocusedAnnot` success (else SetIndexSelected
   would mutate the previously focused field); dropped the annot-level
   single-label `/V` fallback (lands on kid dict for separate widgets,
   clobbers multi-select arrays) in favour of PDFium's kill-focus commit.

## Proof

- Regression test `PdfFormFillerZooTest` (4 tests, fixture
  `jpdfium/src/test/resources/pdfs/general/acroform-zoo.pdf`):
  discrimination run stash-free in a separate base worktree
  (`wt-jp20-formapi-base` @ `af02f44e2`, test+fixture only): **3/4 fail**
  (reader characterization passes). With fix: **4/4 pass**.
- Adjacent integration tests with real natives: zoo + FlattenApiTest (23) +
  ProdReadinessTest (3) + FormFlattenValueTest (1) + PdfFormRendererTest (1)
  = **32/32 pass**.
- Checkstyle: `checkstyleTest` passes; `checkstyleMain` fails on 11
  pre-existing warnings in untouched files (PdfDiff/PdfAutoCrop/PdfDocument),
  none in `PdfFormFiller`.
- Recipe used: copy gitignored `native/dist/darwin-arm64` + natives resources
  from `JPDFium-port-clone` (stageNatives reads `native/dist/<platform>`),
  then `./gradlew :jpdfium:cleanIntegrationTest :jpdfium:integrationTest
  --no-build-cache --tests "*PdfFormFillerZooTest*" -Djpdfium.integration=true`
  (`--no-build-cache` needed: the zoo lives outside Gradle inputs and cached
  test results do not restore the probe's external outputs).

## Residual diagnoses (not fixed here)

- **Widget-less terminal fields invisible** to reader and unfillable
  (filler reports them skipped, honestly). Fix needs an AcroForm-tree read
  path (e.g. EPDF form model name/value getters - not currently bound).
- **Multi-select `value` is scalar-first-only** in `FormField`
  (`Red` for `[Red,Blue]`); full truth is in `options`+`selectedOptionIndices`.
  A `values()` record component would be the API fix.
- No `/DV` (default value / reset) accessor and no reset-to-default API;
  clear-to-`""` works. No Sig signing/value API and no pushbutton action API
  (both report skipped when targeted). Password/multiline/comb/hidden flags
  are not exposed on `FormField` (only readOnly/required from Ff bits 1–2).
- Checkbox annot-level fallback (click-failure path) still writes `/V`+`/AS`
  on the widget annot; for separate-widget fields that lands on the kid dict.
  Unreached in the zoo after the commit fix, but remains a latent stale-parent
  risk if a click ever fails verification.
- Text fallback when `FORM_SetFocusedAnnot` fails writes `/V` on the annot
  without the new verification; same kid-dict caveat, pre-existing path.

## Artifacts

`subagents/jp20-formapi/`: this report, `make_zoo.py`, `truth.py`,
`check_saved.py`, `zoo/zoo.pdf`, `zoo/truth.json`, `before.txt`, `after.txt`,
`before-saved.txt`, `after-saved.txt`. Generated filled PDFs deleted.
