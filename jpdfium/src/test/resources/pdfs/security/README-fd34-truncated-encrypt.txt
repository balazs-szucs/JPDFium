fd34-r6-userpw-trunctrailer.pdf — synthetic fixture (FD34 audit, 2026-12-12)

Provenance: one-page text PDF ("FD34 potato emptyuser probe") written by PyMuPDF, then saved
with pikepdf 10.18.4 using Encryption(owner="ownerpw", user="userpw", R=6, AES, all
permissions denied; qpdf reports R=6, P=-3392). The file was then truncated immediately after
the "/Encrypt" key in the trailer, so the encryption dictionary reference is lost while every
object (including the /Encrypt dictionary object itself) remains in the file.

Expected behaviour: opening refuses as corrupt for every password, and PdfRepair must not
return this input as a usable (unencrypted) reconstruction — repair has no password to give,
so presenting ciphertext streams as a repaired unencrypted document would silently bypass
the password. Pre-fix, the qpdf-core repair stage returned FIXED bytes that opened
passwordless with empty text.
