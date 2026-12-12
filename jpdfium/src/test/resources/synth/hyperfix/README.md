# Hyperfix synth fixtures (JPDFium)

`photo-texture-q95.pdf` - human-openable synthetic PDF: one textured
photographic image (1000x750, smooth gradients + seeded noise + ellipses,
JPEG quality 95) placed at exactly 200 dpi (360x270 pt on a 612x792 page).
Generated 2026-12-12 with Pillow (deterministic seed 42) plus a minimal
hand-written PDF wrapper (classic xref, /DCTDecode image XObject).
Valid per `qpdf --check`. Same fixture as the SOC optimize module copy.

Used by `PdfCompressEngineTest.synthPhotoLowReencodesInPlace` (LOW must
re-encode at q80 in place and shrink >25% with small render drift) and
`PdfCompressEngineTest.synthPhotoLosslessIsPixelIdenticalAndSmaller`
(LOSSLESS must be pixel-identical at 72 dpi and smaller).
