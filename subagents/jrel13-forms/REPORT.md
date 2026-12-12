# JREL13 — forms API completeness beyond jp20-formapi zoo

Status: **complete**. One narrow fix branch pushed to fork; no PR, no posts.
Report: `~/jpdfium-output/office-convert-sweep/subagents/jrel13-forms/REPORT.md` (this file's canonical copy).

## Bases compared (sequential, ≤1 lane at a time)

| Tree | Commit | Strategy |
|---|---|---|
| HEAD `ecc36904e` (`audit-fixes-release-400e4ae`) | pre-fix | PDFium widget-edit path (focus/replace/click), known jp20 insert bug live |
| `origin/fix/jp20-formapi-zoo` `c3cbb4de7` | jp20 | Same path + int-return invokers, kill-focus commit, post-verify, once-per-field |
| `fix/ghfeat-form-ap-regen` `b254e973d` | ghfeat | EPDF form-model primary path (`SetFieldValue`+`RedrawFieldWidgets`/`SetFieldWidgetsChecked`) |

`~/IdeaProjects/JPDFium-port-clone` inspected read-only (branch `fix/leapfrog-headerfooter` @ `af02f44e2`, dirty tree untouched); only its native form-model header contract was used. Main checkout dirty tree untouched; all runs in separate worktrees, no stash.

## Method

- Synth fixture `make_probe.py` (pikepdf) → `probeA.pdf` (`NeedAppearances=false`) / `probeB.pdf` (`true`): 25 terminals, 26 widgets, 2 pages. Beyond jp20 zoo: `/MaxLen`, multiline/comb/password/noExport bits, required-clear, parent/kid `/Ff` overrides, grandparent `/Ff=3` vs terminal `/Ff=0`, hidden annot, two distinct same-name root terminals, orphan, `/DV`-only field, no-AP field, stale-AP field, string-typed button `/V`, unicode fill target.
- Same Java probe harness run once per tree (23 scenarios incl. reader + raw `FPDFAnnot_GetFormFieldFlags` dump), outputs saved per scenario.
- Independent truth: `check_saved.py` (pikepdf, inheritance-resolved terminal `/V`, kid `/AS`, AP stream text, `/I`, `NeedAppearances`). `qpdf --check` clean on probes.

## Reader (identical on all three trees — reader code untouched by both prior fixes)

26 widget entries; 24/25 terminals visible (orphan invisible, known jp20 residual). Values: 23/24 visible exact; exceptions below.

| Probe | Native/PDFium truth | Verdict |
|---|---|---|
| Inherited `roTx` (parent `/Ff=1`, bare kid) | `ro=true`, raw flags `1` | ✓ flags resolve up field ancestors |
| `ovrTx` parent `/Ff=1`, **kid widget** `/Ff=0` | `ro=true`, raw `1` | Widget-dict `/Ff` is dead for separate widgets; field plane wins |
| `ovrTx2` parent `/Ff=0`, kid `/Ff=1` | `ro=false`, raw `0` | Same, inverse |
| `grp.leaf` grandparent `/Ff=3`, terminal `/Ff=0` explicit | `ro/req=false`, raw `0` | Nearest `/Ff` wins; explicit 0 overrides (spec inheritable-attribute rule) |
| Raw bits multiline `4096`, comb `16777216`, password `8192`, noExport `4`, combo `131072`, radio `32768` | returned by `FPDFAnnot_GetFormFieldFlags` | ✗ `FormField` exposes only bits 1–2 (`readOnly`,`required`); all other bits discarded |
| `dvOnly` (no `/V`, `/DV=DefOnly`) | `value=""` | Native `FPDFAnnot_GetFormFieldValue` does not fall back to `/DV` (EPDF model header documents same) |
| `checkboxStr` (`/V` string `"Yes"`, `/AS/Yes`) | `value=Yes, checked=true` | Tolerated by PDFium; string-typed button values are the pypdf#3115 divergence shape for other viewers |
| `sameName` A(`ValA`) + B(`ValB`), distinct root terminals | **both read `ValA`** | ✗ name-keyed identity: PDFium formfill maps name→first field; B's reader value is simply wrong |
| `passwd2` | `value=secret9` plaintext | Reader API returns plaintext; password bit not exposed to mask it (see SOC section) |
| `needAppTx` (`/V=NEEDVAL`, AP=`OLDAPP`) | `value=NEEDVAL` | ✓ reader trusts `/V`, not AP |

## Filler matrix (FillResult claim → pikepdf terminal truth)

HEAD column is jp20's known insert bug in most text rows (not re-litigated); the beyond-zoo content is the jp20/ghfeat columns.

| Scenario | HEAD `ecc3690` | jp20 `c3cbb4d` | ghfeat `b254e97` |
|---|---|---|---|
| Text replace (zoo) | prepends/inserts, clears no-op but "filled" | exact ✓ | exact ✓ (model) |
| `/MaxLen=5`, set `1234567890` | `V=12abc`, filled ✗ | `V=12345` (native truncates), **skipped-but-mutated** | `V=1234567890` full, AP draws only `12345`, filled ✗ |
| Comb `/MaxLen=4`, set `987654` | `V=1234` unchanged, filled ✗ | `V=9876`, comb-spaced AP, skipped-but-mutated | `V=987654`, AP draws 4 cells, filled ✗ |
| Multiline set `L1\nL2\nL3` | `L1\r\nL2\r\nL3line1`, filled | `L1\r\nL2\r\nL3` exact-after-normalize, skipped (verify compares raw `\n`) | `L1\nL2\nL3` exact, filled ✓ |
| Single-line set `A\nB` | `ABorig`, filled | `AB`, skipped-but-mutated | `V="A\nB"`, AP=(AB), filled — V/AP divergence |
| Password set | inserted concat, AP stars = concat length | exact, AP 10 stars ✓ | exact (model redraw masks) |
| Unicode `日本語Ωé` (Helv DA) | `V=…plain`, AP font-substituted | `V` exact; AP embeds ArialUnicodeMS subset, stream text is encoded glyphs ≠ `/V` text | same native AP behaviour |
| `requiredTx` clear `""` | unchanged, filled ✗ | `""`, AP empty, filled | `""`, filled |
| ReadOnly inherited (`roTx`,`ovrTx`) | skipped ✓ | skipped ✓ | skipped ✓ |
| `ovrTx2`/`grp.leaf` fill | inserted | exact ✓ | exact ✓ |
| **Radio bad export `Nope`** | **skipped, but all kids `/AS=/Off`, parent `/V=/Choice2` stale — split-brain mutation** | **same corruption** | **filled, `/V=/Nope` written, all `/AS=/Off`** |
| Radio `null` export | skipped, untouched (accidental) | skipped, untouched | **throws NPE out of `apply()`** |
| Radio valid `Choice3` | ✓ | ✓ | ✓ |
| Combo export≠label, select Label A | `V=EXP-A`, AP=(Label A) ✓ | ✓ | ✓ |
| Select bad label / OOB / negative index | skipped, untouched ✓ | skipped ✓ | skipped ✓ |
| `selectByIndices([0,2])` on single-select list | `V=Blue,I=[2]`, filled (last wins, silently) | `V=Blue,I=[2]`, **skipped-but-mutated** | `V=Blue,I=[2]`, filled |
| `selectMultiple([])` (clear intent) | skipped, untouched — no clear-selection API exists | same | same |
| Text on checkbox / check on text / unknown name | skipped ✓ | skipped ✓ | skipped ✓ |
| `text(name,null)` | skipped, no throw ✓ | skipped ✓ | skipped ✓ |
| Hidden annot (`F=6`) / NoExport (`Ff=4`) fill | filled (insert aside) — no barrier either bit | filled exact | filled exact |
| String-`/V` checkbox uncheck | click succeeds, `/V`→name `/Off` ✓ | ✓ | ✓ |
| `/DV`-only field set | filled, `/V` written ✓ | ✓ | ✓ |
| Distinct `sameName` ×2, set `BothFilled` | A=`BothFilledBothFilledValA`, B `/V=ValB` but AP=(A's text) — V/AP split on B | A=`BothFilled`, B `/V` unchanged but AP=(BothFilled) — still split | **both** `/V=BothFilled`, both AP consistent (objnum-keyed model writes per widget) |
| No-AP field fill | AP generated by PDFium on save ✓ (`FilledNoAP2NoApVal` insert aside) | exact + AP ✓ | exact + AP ✓ |
| No-AP / stale-AP field `flatten()` | flattened=1, value baked ✓ | ✓ | ✓ |
| `NeedAppearances=true` fill (`FreshVal`) | AP regenerated, flag **stays true** | same | same |

Pattern, all three strategies: **normalization/truncation is decided by the write path, never surfaced**. HEAD reports false-filled; jp20's exact-match verify converts several to skipped-but-mutated (`MaxLen`, comb, single-line `\n`, single-select-multi); ghfeat's model writes raw value + redraws clipped AP and reports filled. Native EPDF header is explicit that writers "decide nothing: no cut to `/MaxLen`" and callers must decide — JPDFium currently makes no documented policy choice and exposes no `/MaxLen`/flag accessors to implement one with.

## Appearance regeneration vs native

- Widget-edit path (HEAD/jp20): PDFium regenerates Tx/Ch AP on commit (kill-focus/page-close); password AP re-masked by native code; comb AP draws per-cell. Fallback annot-string writes (focus failure) still skip AP regen and land on kid dicts for separate widgets (jp20 residual, unchanged).
- Model path (ghfeat): `EPDFForm_RedrawFieldWidgets` redraws from `/V` — but redraw truncates display to widget/`MaxLen` geometry while `/V` keeps overlong text (see MaxLen/comb rows): AP-visible ≠ `/V` with no warning.
- Native EPDF repair (`EPDFForm_Repair` + `BAKE_APPEARANCES`) regenerates missing APs and **clears** `NeedAppearances`; JPDFium filler never sets or clears it (all trees: stays `true` after fill+save — harmless for viewers, invalid for PDF/A, and flatten guard `widgetsHaveAppearance` is the only consumer).
- PDFium save backfills a generated AP even for untouched text widgets on loaded pages (observed: `txNoAP` gained AP in unrelated scenarios) — an implicit side effect no API documents.
- Buttons: AP is state-keyed; correct `/V`+`/AS` selects the right sub-stream, no redraw needed (ghfeat correctly never redraws buttons; HEAD/jp20 click path same).

## Flags: readOnly/required

- Reader ro/req are correct incl. inheritance (nearest `/Ff` wins; widget-dict `/Ff` ignored for separate widgets).
- Filler enforces readOnly at the annot loop (inherited flags resolve there too ✓) and reports it only as bare `skipped` — `FillResult` javadoc promises reason annotations ("optionally annotated with the reason in parentheses") that `collectSkipped` never produces. ReadOnly vs not-found vs type-mismatch vs bad-export are indistinguishable.
- Required is never enforced anywhere (clearing `requiredTx` succeeds, all trees). Consistent with native stance (EPDF header: `/Ff ReadOnly` deliberately not enforced by programmatic writers; required is a submit-time Acrobat concept, model export even documents `SKIP_EMPTY_REQUIRED` as opt-in) — but JPDFium enforcing ro while ignoring req is an undocumented asymmetry.
- Combo edit bit (`1<<18`) is the only other bit the filler reads. `FPDFAnnot_SetFormFieldFlags` exists natively; no Java binding exposed.

## Widget vs field identity

- Reader is per-widget with no identity fields (no objnum, no widget index, no terminal id): multi-widget terminals appear as indistinguishable duplicates (except rect/page); distinct same-name terminals are conflated by PDFium's name map (both read `ValA`).
- Filler is name-keyed: same-name distinct terminals both get targeted. HEAD double-applies to the name-mapped first field and redraws both APs from it; jp20 once-per-name leaves B's `/V` stale with A's AP; ghfeat objnum-keyed model writes both terminals (coherent here, but reader still misreports B pre-fill).
- Orphans (widget-less terminals) invisible + unfillable on all trees. EPDF model (`LoadModel`/`CountFields`, already bound) enumerates them, but name/value/flags getters are **not bound** in Java — the fix path exists natively (see inventory).
- Radio identity is per-kid export (reader ✓); filler groups by name ✓ except the bad-export bug below.

## SOC / Stirling-PDF comparison (read-only)

- SOC (`Stirling-Office-Convert/topdf/.../AcroForms.java`) **writes** the full flag word: ro `1`, req `1<<1`, multiline `1<<12`, password `1<<13`, noToggleToOff `1<<14`, radio `1<<15`, combo `1<<17`, multiSelect `1<<21`, plus `/MaxLen`. JPDFium reader drops every bit except 1–2, so SOC-authored multiline/password/maxlen/comb kind info is unrecoverable through JPDFium — round-trip kind loss.
- SOC dedupes widget names at write time (`Names.place`: repeats → `_2` suffixes, dotted names → nested parents when unambiguous). JPDFium has no such guardrail on read/fill; same-name documents are silently conflated by the native name map.
- Stirling-PDF `FormValues` (proprietary) consumes `PdfFormReader` per page and synthesizes text lines from `/V` at widget rects. Consequences today: (a) password fields leak plaintext — type is TEXT, value returned raw, and AP-masked content (asterisks) does not match the needle, so a synthetic plaintext line is injected into conversion output; masking `if alreadyInContent` does not save it; (b) `sameName` B rect gets synthetic `ValA` text (reader's wrong value) because ValB's AP content doesn't contain it; (c) per-widget duplicates are intended (each widget rect shows the value) but indistinguishable from same-name-distinct duplicates without identity fields.
- PDFium native docs (`native/pdfium/include/fpdf_annot.h`, `epdf_form.h` in-repo): annot-level flag/value APIs are widget-scoped and name-mapped; the EPDF model is the objnum-keyed, inheritance-resolved, validate-then-mutate surface. JPDFium binds only 10 EPDF form functions (Load/Close/CountFields/CountWidgets/WidgetObjNum/FieldObjNum/Family/SetValue-none/Reset/Delete/Redraw). Unbound but native-available: `GetFieldName/Flags/ValueKind/CountFieldValues/GetFieldValueAt`, DV getters, `GetFieldMaxLen`, `GetNeedAppearances`, `GetFormKind`, `GetFieldOrigin`, widget rect/checked/on-state/export, `GetFieldIndexByObjNum/ForWidget`, general `SetFieldValue`/`SetFieldDefaultValue`/`SetFieldSelectedIndices`/`SetFieldWidgetsChecked`/`SetFieldFlags`/`SetFieldDisplay`, `Repair`, FDF/XFDF export, create/attach/detach/delete authoring.

## Fix included (this branch)

`fix/jrel13-radio-nonexistent-guard` (base `ecc36904e`): validate the requested radio export against collected members **before any kid is deselected**, in `PdfFormFiller.fillRadioGroup` — the same validate-then-mutate shape the list handler already uses and the EPDF native transactions mandate. Null export returns false instead of reaching `equals`. Portable verbatim to jp20 (guard above its deselect-else) and ghfeat (guard above `modelSetRadioGroup`, which also fixes ghfeat's `/V=/Nope` false-fill and null NPE).

## Proof

- `PdfFormRadioGuardTest` (3 tests, fixture `acroform-jrel13-probe.pdf` from `make_probe.py`): on base **1/3 fails** (`nonexistentExportLeavesGroupUntouched` — Choice2 kid unchecked after), null + valid pass (locks pre-existing accidental null safety). With fix **3/3 pass**.
- Adjacent real-native: `ProdReadinessTest` 3/3 + `FormFlattenValueTest` 1/1 with fix.
- `checkstyleTest` clean; `checkstyleMain` 11 pre-existing errors in untouched files, none in `PdfFormFiller`.
- Recipe: worktree + copied `native/dist/darwin-arm64`, then `./gradlew :jpdfium:cleanIntegrationTest :jpdfium:integrationTest --no-build-cache --tests "*PdfFormRadioGuardTest*" -Djpdfium.integration=true` (per-tree `--no-build-cache`, sequential).

## Residuals (prioritized, not fixed here)

1. **Bad-export guard port** to jp20/ghfeat trees (one-liner above; ghfeat also needs the null guard — same line covers both).
2. **Value-normalization policy** (MaxLen/comb/single-line-newline/single-select-multi): pick reject-vs-truncate-vs-write-raw, surface it in `FillResult` (skipped reasons exist in javadoc only). Needs EPDF `GetFieldMaxLen`/flags bindings to pre-validate instead of mutate-then-mistrust.
3. **Widget/field identity**: bind EPDF model getters (`GetFieldName`, objnum) for a terminal-keyed reader (fixes sameName misread + orphan invisibility); add identity to `FormField` (breaking record change — needs deprecation path).
4. **`NeedAppearances` handling**: clear after successful AP regeneration on fill (native `Repair` precedent), or document why not.
5. **Flag exposure**: raw `/Ff` (or typed password/multiline/comb/noExport/multiSelect) on `FormField` — unblocks Stirling-PDF password masking and SOC kind round-trip.
6. **Multi-select `value`** scalar-first-only (jp20 residual): bind `CountFieldValues`/`GetFieldValueAt` → `values()` component.
7. No `/DV` accessor / reset-to-default; no clear-selection API (`selectMultiple([])` = skipped); no Sig/pushbutton value API (all by current design, but undocumented in `docs/editing.md` beyond "creation not exposed").

## Artifacts

`subagents/jrel13-forms/`: this report, `make_probe.py`, `check_saved.py`, `probe-{output,jp20,ghfeat}.txt` (PROBE lines per tree). Scenario PDFs were scratch (deleted); fixture committed at `jpdfium/src/test/resources/pdfs/general/acroform-jrel13-probe.pdf`.
