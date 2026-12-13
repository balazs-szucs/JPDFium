# XFA-backed form synth fixtures (FD521)

Hand-built one-page PDFs (stdlib generator: `gen_synth.py` in this directory;
regenerate by running it here). All declare `Form: XFA` in pdfinfo, i.e. the
catalog `/AcroForm` carries an `/XFA` entry. Page content draws
`page-content`; widget appearance streams draw the field value.

| fixture | shape |
|---|---|
| `fd521_hybrid_widget_xfa.pdf` | `/Subtype /Widget` text field `hybridField`=`hybridVal` in page `/Annots` + AcroForm `/Fields`, plus `/XFA` stream |
| `fd521_hybrid_xfa_array.pdf` | as above, but `/XFA` is the array form `[(config) .. (template) ..]` |
| `fd521_xfawidget.pdf` | `/Subtype /XFAWidget` text field `xfaWidgetField`=`xfaVal` in `/Annots` + `/Fields`, plus `/XFA` stream |
| `fd521_pure_xfa.pdf` | `/XFA` stream only: no `/Annots`, empty `/Fields`, blank page content |
| `fd521_orphan_widget.pdf` | `/Widget` field in AcroForm `/Fields` but absent from the page `/Annots` |

Validated with `qpdf --check` (clean) and `pdfinfo` (`Form: XFA`).
