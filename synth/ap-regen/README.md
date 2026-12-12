# ap-regen: stale appearance / button value types

Human-openable before/after pair for `fix/ghfeat-form-ap-regen`
(`PdfFormFiller`, test: `FormAppearanceRegenTest`).

## input.pdf

One page, four fields, built in code (PDFBox merged field+widget dictionaries):

- `tf` (Tx): `/V (OLD)` with a stale `/AP` that also draws `(OLD)`.
- `agree` (Btn): `/V /Off`, `/AS /Off`, `/AP /N` with `/Yes` and `/Off` states.
- `choice` (Btn radio, Ff bit 15): parent field with kids `A`/`B`, each kid
  `/AS /Off` with its own on-state; group `/V /Off`.
- `extras` (Ch, multi-select): options Wifi/Parking/Breakfast, no selection.

## output.pdf

Produced by `PdfFormFiller.fill(doc).text("tf","NEWVAL").check("agree")
.radio("choice","B").selectMultiple("extras",[Wifi,Breakfast]).apply()` then saved.

What to check in a viewer/renderer:

- `tf` shows **NEWVAL** (before the fix it showed NEWVALOLD concatenated, and the
  stored `/V` was the concatenation).
- `agree` shows the check state, with `/V` and `/AS` as the **name** `/Yes`
  (before: PDF strings `(Yes)`, which viewers read as unchecked).
- Radio kid **B** is filled, A is not; group `/V` is the name `/B`
  (before: parent `/V` stayed `/Off`, kids carried string `/AS`).
- `extras` highlights Wifi and Breakfast; `/V` is the array
  `[(Wifi) (Breakfast)]` with `/I [0 2]`.

Open both files side by side: `input.pdf` shows `OLD` in the text box and empty
button states; `output.pdf` shows the filled values.
