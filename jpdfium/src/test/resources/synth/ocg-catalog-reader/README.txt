Synthetic Optional Content Group catalog fixture for PdfOptionalContent.

Files:
- input.pdf: single-page PDF 1.7 with a classic xref table and a real
  /OCProperties dictionary. The catalog uses a hex-escaped name (/OC#50roperties)
  and the layer names include a literal escaped string plus a UTF-16BE hex string
  with a FE FF byte order mark ("Layer \u2014 日本語").
- expected.txt: golden text rendering of the parsed OcProperties value.

How to inspect by hand:
1. Open input.pdf in any PDF viewer. The page is intentionally blank; the
   layers are metadata-only Optional Content Groups.
2. Run `strings input.pdf` or open it in a text editor to see objects 3 and 20,
   which hold /OCProperties and /D.
3. Check xref offsets: the trailer at the end points `startxref` at the `xref`
   keyword. Each `n` entry is a 10-digit byte offset into the file; for example
   object 1 begins at byte 15 and object 10 begins at byte 383.
4. expected.txt records the decoded names, intents, usage states, nested /Order
   labels, radio-button groups, usage application events, and computed default
   visibility (BaseState /OFF, /ON makes object 10 visible, /OFF overrides
   object 11, object 13 is locked).
