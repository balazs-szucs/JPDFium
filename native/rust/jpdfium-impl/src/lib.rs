// jpdfium-impl - Rust-powered PDF processing functions for JPDFium.
//
// Exports the C ABI surface declared in native/bridge/include/jpdfium_rust.h,
// compiled into libjpdfium_rust.a and linked into libjpdfium.so:
//
//   compress.rs - PDF stream compression (lopdf + zopfli) and PNG optimisation
//   repair.rs   - tolerant PDF XRef rebuild / repair
//   image.rs    - pixel scaling (fast_image_resize) and ARGB unpacking
//   svg.rs      - SVG rasterization (resvg)
//   codecs.rs   - CMYK/JPEG, CCITT G4, and JBIG2 encoders
//   shape.rs    - Harfrust shaping, cluster mapping, and shaping sessions
//   subset.rs   - skera font subsetting
//   ffi.rs      - shared helpers plus jpdfium_has_rust / jpdfium_rust_free
//
// Every public export validates and clears its out parameters on entry and
// contains panics with catch_unwind so unwinding never crosses the C ABI.
// Output buffers are libc::malloc-backed so callers can release them with
// jpdfium_rust_free (or free()) regardless of Rust's internal allocator.

mod codecs;
mod compress;
mod ffi;
mod image;
mod repair;
mod shape;
mod subset;
mod svg;

pub use codecs::{
    jpdfium_rust_encode_ccitt_g4, jpdfium_rust_encode_cmyk_jpeg, jpdfium_rust_encode_jbig2,
    jpdfium_rust_encode_jpeg, jpdfium_rust_encode_jpeg_ex,
};
pub use compress::{jpdfium_rust_compress_pdf, jpdfium_rust_compress_png};
pub use ffi::{jpdfium_has_rust, jpdfium_rust_free};
pub use image::{jpdfium_rust_resize_pixels, jpdfium_rust_unpack_pixels};
pub use repair::jpdfium_rust_repair_lopdf;
pub use shape::{
    jpdfium_rust_shape_clusters, jpdfium_rust_shape_session_clusters,
    jpdfium_rust_shape_session_create, jpdfium_rust_shape_session_destroy, jpdfium_rust_text_shape,
    jpdfium_rust_text_shape_packed, JpdfiumShapedGlyph,
};
pub use subset::{jpdfium_rust_font_subset, jpdfium_rust_font_subset_glyphs};
pub use svg::jpdfium_rust_svg_to_rgba;

/// Shared fixtures for unit tests in sibling modules.
#[cfg(test)]
pub(crate) mod test_support {
    use lopdf::{dictionary, Document, Object, Stream};
    use std::io::Cursor;

    /// Build a small valid one-page PDF with a compressible content stream.
    pub(crate) fn minimal_pdf() -> Vec<u8> {
        let mut doc = Document::with_version("1.5");
        let pages_id = doc.new_object_id();
        let page_id = doc.new_object_id();
        let content_id = doc.add_object(Stream::new(
            dictionary! {},
            b"0 0 100 100 re S\n".repeat(64),
        ));
        let page = dictionary! {
            "Type" => "Page",
            "Parent" => pages_id,
            "MediaBox" => vec![0.into(), 0.into(), 200.into(), 200.into()],
            "Contents" => content_id,
            "Resources" => dictionary! {},
        };
        doc.objects.insert(page_id, Object::Dictionary(page));
        let pages = dictionary! {
            "Type" => "Pages",
            "Kids" => vec![page_id.into()],
            "Count" => 1,
        };
        doc.objects.insert(pages_id, Object::Dictionary(pages));
        let catalog_id = doc.add_object(dictionary! {
            "Type" => "Catalog",
            "Pages" => pages_id,
        });
        doc.trailer.set("Root", catalog_id);
        let mut out = Vec::new();
        doc.save_to(&mut Cursor::new(&mut out))
            .expect("sample PDF must save");
        out
    }
}
