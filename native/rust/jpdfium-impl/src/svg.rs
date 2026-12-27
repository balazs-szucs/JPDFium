//! SVG rasterization to straight RGBA.

use crate::ffi::{
    checked_slice, clear_out_pair, JPDFIUM_ERR_ALLOC, JPDFIUM_ERR_GENERIC, JPDFIUM_ERR_INVALID,
    JPDFIUM_OK,
};

/// Shared system-font resolver for SVG text rendering (loaded lazily once).
fn system_fonts() -> &'static usvg::FontdbResolver {
    static RESOLVER: std::sync::OnceLock<usvg::FontdbResolver> = std::sync::OnceLock::new();
    RESOLVER.get_or_init(usvg::FontdbResolver::system)
}

/// Rasterize an SVG document to straight (unpremultiplied) RGBA using resvg.
///
/// `width`/`height` <= 0 keep the SVG's natural size; otherwise the document is
/// scaled, preserving aspect ratio, to fit the requested box. The output is
/// allocated with libc::malloc and must be freed with jpdfium_rust_free.
///
/// # Safety
/// `svg` must point to `svg_len` readable bytes. When non-null, `out_ptr` and
/// `out_len` must be valid writable pointers; `out_w` and `out_h` must be
/// writable when non-null.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn jpdfium_rust_svg_to_rgba(
    svg: *const u8,
    svg_len: usize,
    width: i32,
    height: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
    out_w: *mut i32,
    out_h: *mut i32,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: optional out parameters were null-checked before writing.
    unsafe {
        if !out_w.is_null() {
            *out_w = 0;
        }
        if !out_h.is_null() {
            *out_h = 0;
        }
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if svg.is_null() || svg_len == 0 {
            return JPDFIUM_ERR_GENERIC;
        }
        // SAFETY: the caller guarantees `svg` is readable for `svg_len` bytes;
        // the helper rejects oversized lengths before forming the slice.
        let Some(data) = (unsafe { checked_slice(svg, svg_len) }) else {
            return JPDFIUM_ERR_GENERIC;
        };
        // Untrusted SVG: allow only inline data: images. The default string
        // resolver reads image files from the local filesystem, which would let a
        // crafted document embed host files into the raster.
        // usvg's default font resolver has no fonts, so <text> in an SVG would
        // parse but rasterize with no fonts at all. Load the system fonts once
        // (shared, lazy) through the font resolver instead of per conversion.
        let options = usvg::Options::default();
        let resolvers = usvg::Resolvers {
            image_href: usvg::ImageHrefResolver {
                resolve_data: usvg::ImageHrefResolver::default_data_resolver(),
                resolve_string: Box::new(|_, _, _| None),
            },
            font: system_fonts(),
        };
        let tree = match usvg::Tree::from_data(data, &options, &resolvers) {
            Ok(tree) => tree,
            Err(_) => return JPDFIUM_ERR_GENERIC,
        };
        let size = tree.size();
        let (natural_w, natural_h) = (size.width(), size.height());
        if !(natural_w.is_finite() && natural_h.is_finite()) || natural_w <= 0.0 || natural_h <= 0.0
        {
            return JPDFIUM_ERR_GENERIC;
        }
        let (target_w, target_h, scale) = if width > 0 && height > 0 {
            let scale = (width as f32 / natural_w).min(height as f32 / natural_h);
            (
                (natural_w * scale).round().max(1.0) as u32,
                (natural_h * scale).round().max(1.0) as u32,
                scale,
            )
        } else {
            (
                natural_w.round().max(1.0) as u32,
                natural_h.round().max(1.0) as u32,
                1.0,
            )
        };

        // Untrusted input sets the output size: cap the dimensions and the total
        // pixels before any allocation so a crafted SVG cannot OOM the JVM.
        // 16384^2 = 268M pixels, the same 1 GiB RGBA bound the bridge renders use.
        const MAX_DIM: u32 = 16384;
        const MAX_PIXELS: u64 = 16384 * 16384;
        if target_w == 0 || target_h == 0 || target_w > MAX_DIM || target_h > MAX_DIM {
            return JPDFIUM_ERR_GENERIC;
        }
        if (target_w as u64) * (target_h as u64) > MAX_PIXELS {
            return JPDFIUM_ERR_GENERIC;
        }
        let Some(byte_len) = (target_w as usize)
            .checked_mul(target_h as usize)
            .and_then(|pixels| pixels.checked_mul(4))
        else {
            return JPDFIUM_ERR_GENERIC;
        };
        if byte_len > isize::MAX as usize {
            return JPDFIUM_ERR_GENERIC;
        }

        // Render straight into a malloc'd buffer: PixmapMut borrows the exact
        // memory the caller will free with jpdfium_rust_free, so there is no
        // intermediate Vec and no second copy. Zero it first (PixmapMut over
        // uninitialised memory would be UB).
        // SAFETY: libc::malloc accepts any positive size.
        let ptr = unsafe { libc::malloc(byte_len) } as *mut u8;
        if ptr.is_null() {
            return JPDFIUM_ERR_ALLOC;
        }
        // SAFETY: ptr is a fresh allocation of `byte_len` bytes, so zeroing
        // that exact range is in bounds.
        unsafe {
            std::ptr::write_bytes(ptr, 0, byte_len);
        }
        // SAFETY: ptr is valid and exclusively owned for `byte_len` writes.
        let buf = unsafe { std::slice::from_raw_parts_mut(ptr, byte_len) };
        let mut pixmap = match tiny_skia::PixmapMut::from_bytes(buf, target_w, target_h) {
            Some(pixmap) => pixmap,
            None => {
                // SAFETY: ptr came from libc::malloc and is not exposed yet.
                unsafe {
                    libc::free(ptr as *mut libc::c_void);
                }
                return JPDFIUM_ERR_GENERIC;
            }
        };
        resvg::render(
            &tree,
            tiny_skia::Transform::from_scale(scale, scale),
            &mut pixmap,
        );
        // End the mutable borrow of `buf` before touching it again.
        let _ = pixmap;

        // tiny-skia stores premultiplied RGBA; the JVM and libvips want straight.
        for px in buf.as_chunks_mut::<4>().0.iter_mut() {
            let a = px[3] as u32;
            if a != 0 && a != 255 {
                px[0] = ((px[0] as u32 * 255 + a / 2) / a) as u8;
                px[1] = ((px[1] as u32 * 255 + a / 2) / a) as u8;
                px[2] = ((px[2] as u32 * 255 + a / 2) / a) as u8;
            }
        }

        // SAFETY: out_ptr/out_len were validated non-null at entry and
        // out_w/out_h are checked before writing.
        unsafe {
            *out_ptr = ptr;
            *out_len = byte_len as i64;
            if !out_w.is_null() {
                *out_w = target_w as i32;
            }
            if !out_h.is_null() {
                *out_h = target_h as i32;
            }
        }
        JPDFIUM_OK
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ffi::jpdfium_rust_free;
    use std::ptr::NonNull;

    const RED_SVG: &[u8] =
        br##"<svg xmlns="http://www.w3.org/2000/svg" width="2" height="2"><rect width="2" height="2" fill="#ff0000"/></svg>"##;

    #[test]
    fn svg_to_rgba_renders_natural_and_scaled_sizes() {
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        let mut out_w = -1i32;
        let mut out_h = -1i32;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_svg_to_rgba(
                RED_SVG.as_ptr(),
                RED_SVG.len(),
                0,
                0,
                &mut out_ptr,
                &mut out_len,
                &mut out_w,
                &mut out_h,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(out_w, 2);
        assert_eq!(out_h, 2);
        assert_eq!(out_len, 16);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let pixels = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) };
        assert!(pixels[0] >= 250 && pixels[1] <= 1 && pixels[2] <= 1 && pixels[3] == 255);
        unsafe { jpdfium_rust_free(out_ptr) };

        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_svg_to_rgba(
                RED_SVG.as_ptr(),
                RED_SVG.len(),
                4,
                4,
                &mut out_ptr,
                &mut out_len,
                &mut out_w,
                &mut out_h,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(out_w, 4);
        assert_eq!(out_h, 4);
        assert_eq!(out_len, 64);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        unsafe { jpdfium_rust_free(out_ptr) };
    }

    #[test]
    fn svg_to_rgba_clears_outputs_on_error() {
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 31i64;
        let mut out_w = 9i32;
        let mut out_h = 8i32;
        let bad = b"<not-svg";
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_svg_to_rgba(
                bad.as_ptr(),
                bad.len(),
                0,
                0,
                &mut out_ptr,
                &mut out_len,
                &mut out_w,
                &mut out_h,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_GENERIC);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);
        assert_eq!(out_w, 0);
        assert_eq!(out_h, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_svg_to_rgba(
                RED_SVG.as_ptr(),
                RED_SVG.len(),
                0,
                0,
                std::ptr::null_mut(),
                &mut out_len,
                std::ptr::null_mut(),
                std::ptr::null_mut(),
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }
}
