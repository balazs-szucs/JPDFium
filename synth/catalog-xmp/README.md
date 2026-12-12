# catalog-xmp compress fixture (JPDFium)

One page ("Compress me please") whose catalog `/Metadata` stream is a
32,156-byte stored (uncompressed) XMP packet built from 400 repetitions of
one `rdf:Description` element. Everything else in the file is tiny, so the
size change isolates the catalog-metadata technique.

| file | bytes |
|---|---|
| input.pdf | 32,876 |
| compressed.pdf (JPDFium `PdfCompressor` LOSSLESS preset) | 1,082 |

Saving: 31,794 bytes (−96.7%). The catalog XMP stream goes from 32,156 stored
bytes to 305 FlateDecode bytes; the decoded packet is byte-identical
(verified with pikepdf). `qpdf --check` passes on both files. Both PDFium's
save and qpdf deliberately leave the catalog metadata stream stored; the new
`compressCatalogMetadata` pass (enabled by the LOSSLESS preset) recompresses
it and rewrites the qpdf output compactly.

Regenerate / verify:

```bash
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew :jpdfium:test \
  --tests "stirling.software.jpdfium.doc.PdfCompressorMetadataTest"
JAVA_TOOL_OPTIONS=-Djava.awt.headless=true ./gradlew :jpdfium:integrationTest \
  --tests "stirling.software.jpdfium.doc.PdfCompressorMetadataTest"
```

The unit tests build this shape in memory (byte-level assertions, no
natives); the gated integration test runs the full LOSSLESS pipeline. This
fixture is the human-openable version, produced by `PdfCompressor.compress`
with `CompressPreset.LOSSLESS` on the input above.
