# GH-FEATURE 5/10: FORMS territory report

Status: **complete** (2 branches implemented, tested, discrimination-proven, pushed to forks; no PRs/comments).

## GH issue patterns searched

GitHub search API was rate-limited (403) after the first queries; patterns below are
from `gh search` hits obtained before the limit plus web search of the same trackers.
Recurring pain, all in one family: *the stored value `/V` and the drawn appearance
`/AP` (or the appearance state `/AS`) disagree*:

| Pattern | Representative issues |
|---|---|
| Fill writes `/V` (+`NeedAppearances`) but never regenerates `/AP`; flatten then bakes stale/blank | gotenberg/gotenberg#1744 (`set-form`/`flatten-form`), #1750 (checkbox without `/Off` AP); pdf-lib#569, #271; pdfcpu#42 ("half of them still show up empty") |
| Flatten drops radio/checkboxes | pdf-lib#1549 |
| Checkbox/radio `/V`+`/AS` divergence: value written as string, or `/AS` untouched; Acrobat disagrees with Preview | pypdf#3115, pypdf#3630 ("`[radiogroup] = /First` works in Acrobat, not Preview"), pypdf#4526 (update resets `/V`+`/AS` to `/Off`), pikepdf#58 (kids without `/FT`, parent inheritance) |
| Stirling-PDF: flatten loses field text when AP missing; fill drops `/DA` spacing | Stirling-PDF#2006, #9020 |
| `NeedAppearances` discouraged by PDF/A; qpdf#178 asks for reliable appearance generation before print/flatten | qpdf/qpdf#178 |

Distinct sub-patterns checked and **not** re-implemented (already handled):
JS-driven calc fields (no JS runtime in either stack; PDF/A strips JS),
signature fields (SOC `Signatures` + JPDFium `SIGNATURE` type passthrough),
field-tree inheritance on read (PDFium resolves fully-qualified names;
SOC `ButtonAppearances.inherited` walks `/Parent`).

## Our state before

### JPDFium (`PdfFormFiller` / `PdfFormReader`)
- Reader: per-widget scan (`FORM_OnAfterLoadPage` → annots), correct types/values via PDFium.
- Text fill: focus → select-all → replace-selection. **Bug (proven):** on widgets where
  the selection replacement does not delete, the new text is *inserted* (`OLD` →
  `NEWVALOLD`, or appended `OLDNEWVAL` after a click); clearing a field does nothing.
  The edit buffer is committed at page close, overwriting any direct `/V` repair.
- Checkbox/radio: simulated click, else fallback writes `/V`+`/AS` as PDF **strings**
  via `FPDFAnnot_SetStringValue`. **Bug (proven):** viewers read string-typed button
  values as unchecked (pypdf#3115 shape); radio fallback writes on the *kid* dict, so
  the group `/V` on the parent never changes. Regenerating AP after a string write
  (tried during diagnosis) *nulls* the `/AP /N` state streams: removed again.
- Listbox: multi-select fallback overwrote `/V` (array) with the first label string.
- Native `EPDFAnnot_GenerateFormFieldAP` existed in `epdf_annot.h` with **no Java binding**;
  `EPDFForm_SetFieldValue`/`EPDFForm_RedrawFieldWidgets` were bound but unused by the filler.

### SOC (Stirling-Office-Convert)
- `topdf/AcroForms`: creates fields with generated AP (checkbox/radio states, text look XObjects): fine.
- `pdfa/FormAppearances`: regenerates Tx/Ch AP when `NeedAppearances` or AP missing: fine.
- `pdfa/ButtonAppearances`: generated Btn AP only when `/AP /N` missing. **Gap:** when
  `/AP /N` existed but `/AS` disagreed with `/V` (string-typed or stale), it returned
  early and PDF/A output kept showing the wrong state.

## Changes (≤2 branches)

### 1. JPDFium: `fix/ghfeat-form-ap-regen` (worktree `~/IdeaProjects/wt-ghfeat5-jp`, commit `b254e973d`, pushed to fork `origin`)
Files: `doc/PdfFormFiller.java`, `panama/FormFillBindings.java`, `panama/EmbedPdfAnnotationBindings.java`,
test `FormAppearanceRegenTest.java`, `synth/ap-regen/{input,output}.pdf` + README.

- New optional binding `EPDFAnnot_GenerateFormFieldAP`; `regenerateAppearance()` helper
  used after direct `/V` writes (text fallback, choice fallback): never for buttons.
- Text/choice fill now writes through the EPDF form model first
  (`EPDFForm_SetFieldValue` scalar + `EPDFForm_RedrawFieldWidgets`): no edit buffer,
  value *replaced*, appearance redrawn. Widget editing (with click-focus + commit +
  readback verify) remains only for fields the model cannot address (objnum 0).
- Checkbox fallback (click failed): model `SetFieldValue` (name-typed `/V` on the field
  dict) + new binding `EPDFForm_SetFieldWidgetsChecked` (`/AS` names per widget).
- Radio fallback: whole-group model set (parent `/V` name + per-kid `/AS` by export
  value, in model widget order; spans pages). String fallback kept only when no model.
- Listbox: single-select keeps the label `/V` fallback; multi-select no longer clobbers
  the `/V` array/`/I` maintained by `FORM_SetIndexSelected`; AP regenerated.
- Extrapolated feature: appearance regeneration on value-set for SOC-style model writes
  is now the primary fill path (not just a flatten-time concern).

Caveat: model writes do not cut to `/MaxLen` (native header: caller decides) and do not
run widget `/AA` format JS (no JS platform registered headless anyway).

### 2. SOC: `fix/ghfeat-form-btn-state` (worktree `~/IdeaProjects/wt-ghfeat5-soc`, commit `061be04e`, pushed to fork `fork`)
Files: `pdfa/ButtonAppearances.java` (`alignState` + `inheritedDict`), test
`GhFeatButtonStateTest.java`, `synth/btn-state/{input,output}.pdf` + README, `.gitattributes` (`synth/** binary`).

- When a Btn widget already has `/AP /N` as a state dictionary, align `/AS` to the
  inherited `/V` using the widget's own state keys (radio kid: on-state iff group `/V`
  names that kid's key; checkbox: `/AS := /V` when the state exists). A string-typed
  `/V` (pypdf-style) is rewritten as the name on the dictionary that holds it.
- Values with no matching AP state are left untouched (no invented artwork); pushbuttons skipped.

## Synthesized tests + human fixtures

- JP `FormAppearanceRegenTest` (3 tests): builds the form PDF in code (stale `(OLD)` AP,
  merged checkbox, 2-kid radio, multi-select listbox); asserts fill replaces text,
  clears text, writes name-typed `/V`+`/AS` with preserved AP state streams, multi-select
  `/V` array + `/I [0 2]`, and flattened output text is `NEWVAL` not `OLD`.
  Fixture: `synth/ap-regen/input.pdf` → `output.pdf` (see its README).
- SOC `GhFeatButtonStateTest` (3 tests): RawPdf fixtures for lagging checkbox eyeball
  (`/V/Yes` + `/AS/Off`), string-typed `/V(Yes)`, and radio kids vs group `/V /B`;
  asserts `/AS` alignment, name rewrite, ink rendering, veraPDF A-2b compliance.
  Fixture: `synth/btn-state/input.pdf` → `output.pdf` (PDF/A normalised).

## Verification (headless JVMs, ≤2 lanes)

- JP fixed tree: `FormAppearanceRegenTest` 3/3; regression `FlattenApiTest`,
  `ProdReadinessTest`, `FlattenMalformedWidgetTest`, `PdfFormRendererTest`,
  `CropFormZOrderTest`, `FormFlattenValueTest` green; `:jpdfium:spotlessCheck` and
  `DomainConsistencyTest` green.
- SOC fixed tree: `GhFeatButtonStateTest` 3/3 + `MissingWidgetAppearanceTest`,
  `InteractiveTest`, `TaggedFormsTest`, `AnnotationFlattenTest` green.
- Discrimination (second temp worktrees at base commits, test files only, `--no-build-cache`,
  no stash): JP base: all 3 new tests fail (text concatenation `NEWVALOLD`, string button
  values, stale flatten). SOC `main`: all 3 new tests fail. Fixed trees pass. Worktrees removed after.
- Worktree note: fresh JPDFium worktrees have no `native/dist` (gitignored); symlinked the
  main checkout's dist read-only for test runs (never rebuilt shared stream jars); symlink removed before commit.

## Residual risks / not done

- JP: click path for Btn still fails on the synthesized merged-dict widgets for reasons not
  fully diagnosed (PDFium widget handler); model fallback now covers it deterministically.
  Fields with direct-object widgets (objnum 0) still use legacy paths (string fallback for
  Btn; edit-buffer text path), so the concatenation bug can persist there.
- JP: combo fallback still writes the display label to `/V` when PDFium did not (export≠label
  pairs): pre-existing, only reachable when `FORM_SetIndexSelected` fails to maintain `/V`.
- SOC: stale *text* AP (exists, wrong text, no `NeedAppearances`) is still passed through by
  `FormAppearances`: detecting it needs AP-text-vs-`/V` comparison; left as follow-up
  (adjacent to the unmerged SOC extraction branch `fix/fuzzmeta-empty-appearance-text`).
- SOC: radio kid with missing AP and `/AS /Off` gets the group `/V` name as its generated
  on-state (pre-existing `ButtonAppearances` guess; the true export is unrecoverable without AP).

## Branches

- JPDFium fork (`balazs-szucs/JPDFium`): `fix/ghfeat-form-ap-regen` @ `b254e973d`
- SOC fork (`balazs-szucs/Stirling-Office-Convert`): `fix/ghfeat-form-btn-state` @ `061be04e`
- Worktrees: `~/IdeaProjects/wt-ghfeat5-jp`, `~/IdeaProjects/wt-ghfeat5-soc` (dirty checkouts untouched)
