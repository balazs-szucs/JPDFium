doublespace-headers.pdf draws "Hello PDF-world!" on one page. Open it: a
normal reader shows the page, and doublespace-headers.txt is the extracted
text. Every object header separates its tokens with two spaces instead of
one ("5  0  obj"); PDF whitespace allows any run, including tabs and newlines.

PdfSalvage (used when the native parser rejects a file for other damage, as
in PdfSalvageOpenTest) now scans headers with any whitespace run, and files
an object whose generation overflows int under generation 0 instead of
dropping it. Headers written with tabs or newlines between tokens, and a
page header naming generation 2^64, are covered by that test class.
