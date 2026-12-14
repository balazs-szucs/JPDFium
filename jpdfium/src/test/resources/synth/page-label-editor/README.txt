Page label editor fixture trio.

input.pdf is a valid 5-page PDF with no /PageLabels tree.
output.pdf is input.pdf plus an incremental revision that sets these labels:

  page 1: i        (lower-case Roman, from 1)
  page 2: ii
  page 3: 1        (decimal, from 1)
  page 4: 2
  page 5: App-1    (decimal with prefix, from 1)

Open output.pdf in a viewer and check the page-label box (not document page
numbers) against expected.tsv, or use PdfPageLabels.list in JPDFium.
The automated check is PdfPageLabelEditorTest under jpdfium/src/test/java.
