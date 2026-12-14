XMP metadata reader fixture trio.

input.pdf is a valid PDF whose catalog /Metadata stream holds a Flate-compressed
XMP packet (dc:title, dc:creator, dc:subject, xmp:CreatorTool, xmp:CreateDate,
pdf:Producer). expected.tsv lists the values PdfXmpMetadata should return, one
expanded XML name and value per line in document order.

Open input.pdf in a viewer and inspect document properties/XMP; compare with
expected.tsv. The automated check is PdfXmpMetadataTest under
jpdfium/src/test/java.
