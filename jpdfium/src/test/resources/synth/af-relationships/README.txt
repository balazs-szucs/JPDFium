FD459 synth trio: PDF embedded files with AF relationships
============================================================

input.pdf   Hand-built (uncompressed, PDF 1.7) one-page tagged PDF claiming
            PDF/A-3 in its XMP /Metadata (pdfaid:part=3, conformance=B).
            It carries four embedded files, each a /Filespec with an
            /EmbeddedFile stream in /EF and an /AFRelationship name:

              source-data.xml  /Source       "AF-SOURCE-DATA-00459"
              data.csv         /Data         "AF-DATA-ROW-00459"
              alternative.txt  /Alternative  "AF-ALTERNATIVE-TEXT-00459"
              coid-notes.txt   /COID         "AF-COID-NOTES-00459"

            Association points exercised (the /AF arrays):
              * catalog        /AF [source-data.xml, data.csv, coid-notes.txt]
              * structure elem /AF [source-data.xml]
              * FileAttachment annotation /FS source-data.xml, /AF [source-data.xml]
              * Text annotation /AF [alternative.txt]
            All four files also appear in the catalog
            /Names -> /EmbeddedFiles name tree.

            NOTE on "/COID": the standard /AFRelationship names are Source,
            Data, Alternative, Supplement, and Unspecified. COID is not one
            of them; coid-notes.txt is a deliberate probe that qpdf/PDFium
            preserve an arbitrary relationship name token verbatim. Expect a
            veraPDF/PDF/A validator to reject the COID value itself.

output.pdf  input.pdf after a qpdf structural optimize
            (PdfOptimizer.compress: recompress + generate object streams).
            Regenerate by running AfProbeTest.probe4 or any qpdf optimize;
            tests assert properties (names/bytes/relationships), never bytes.

Verify by hand:
  qpdf --check input.pdf
  qpdf --qdf --object-streams=disable output.pdf - | grep AFRelationship
  -> one /Source, one /Data, one /Alternative, one /COID

Covered by AfRelationshipsTest (jpdfium module):
  PDFium save round-trip, PdfOptimizer, PdfCompressor (PDF/A path),
  PdfMerger, PdfSplit.extractPages, and the output.pdf fixture all keep
  names, bytes, /AFRelationship, /Desc, and /Subtype. Page import into a
  rebuilt document (PdfPageImporter) carries file content and /Desc over
  by name; /AFRelationship + /Subtype cannot be recreated on copies with
  stock PDFium (getters exist, no AFRelationship setter in this build).
