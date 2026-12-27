//! Pixel buffer resizing and ARGB unpacking.

use fast_image_resize as fir;
use fir::images::Image as FirImage;

use crate::ffi::{
    checked_bytes, clear_out_pair, store_bytes, JPDFIUM_ERR_ALLOC, JPDFIUM_ERR_GENERIC,
    JPDFIUM_ERR_INVALID, JPDFIUM_OK,
};

fn resize_pixels_impl(
    src: &[u8],
    src_w: u32,
    src_h: u32,
    dst_w: u32,
    dst_h: u32,
    pixel_type: fir::PixelType,
) -> Result<Vec<u8>, Box<dyn std::error::Error>> {
    if src_w == 0 || src_h == 0 || dst_w == 0 || dst_h == 0 {
        return Err("dimensions must be non-zero".into());
    }

    let src_image = fir::images::ImageRef::new(src_w, src_h, src, pixel_type)?;
    let mut dst_image = FirImage::new(dst_w, dst_h, pixel_type);

    let mut resizer = fir::Resizer::new();
    let options = fir::ResizeOptions::new()
        .resize_alg(fir::ResizeAlg::Convolution(fir::FilterType::Lanczos3));
    resizer.resize(&src_image, &mut dst_image, Some(&options))?;

    Ok(dst_image.into_vec())
}

/// Resize raw interleaved pixel data using SIMD-accelerated Lanczos3 resampling.
///
/// `components` controls the pixel format:
///   1 = grayscale (U8)
///   3 = RGB (U8x3)
///   4 = RGBA (U8x4)
///
/// # Safety
/// `src_pixels` must point to `src_len` valid bytes. When non-null, `out_ptr`
/// and `out_len` must be valid writable pointers.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn jpdfium_rust_resize_pixels(
    src_pixels: *const u8,
    src_len: i64,
    src_width: i32,
    src_height: i32,
    components: i32,
    dst_width: i32,
    dst_height: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        if src_pixels.is_null()
            || src_len <= 0
            || src_width <= 0
            || src_height <= 0
            || dst_width <= 0
            || dst_height <= 0
            || !(1..=4).contains(&components)
            || components == 2
        {
            return JPDFIUM_ERR_GENERIC;
        }

        let Some(expected_len) = (src_width as i64)
            .checked_mul(src_height as i64)
            .and_then(|pixels| pixels.checked_mul(components as i64))
        else {
            return JPDFIUM_ERR_GENERIC;
        };
        if src_len < expected_len {
            return JPDFIUM_ERR_GENERIC;
        }

        // SAFETY: `src_pixels` is readable for `src_len` bytes per the caller
        // and the helper rejects oversized lengths before forming the slice.
        let Some(src_slice) = (unsafe { checked_bytes(src_pixels, src_len) }) else {
            return JPDFIUM_ERR_GENERIC;
        };

        let pixel_type = match components {
            1 => fir::PixelType::U8,
            3 => fir::PixelType::U8x3,
            4 => fir::PixelType::U8x4,
            _ => return JPDFIUM_ERR_GENERIC,
        };

        match resize_pixels_impl(
            src_slice,
            src_width as u32,
            src_height as u32,
            dst_width as u32,
            dst_height as u32,
            pixel_type,
        ) {
            Ok(bytes) => {
                // SAFETY: out_ptr and out_len were validated and cleared above.
                if unsafe { store_bytes(bytes, out_ptr, out_len) } {
                    JPDFIUM_OK
                } else {
                    JPDFIUM_ERR_ALLOC
                }
            }
            Err(_) => JPDFIUM_ERR_GENERIC,
        }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

/// Unpack raw samples into opaque ARGB u32s. Formats: 1=gray8, 2=rgb24,
/// 3=cmyk32, 4=bgr24, 5=bgrx/bgra.
///
/// # Safety
///
/// `src` must be readable for `src_stride * (height - 1) + width * bpp` bytes,
/// where `bpp` is the per-format bytes-per-pixel; `dst` must be writable for
/// `width * height` u32s.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_unpack_pixels(
    src: *const u8,
    width: i32,
    height: i32,
    src_stride: i64,
    format: i32,
    dst: *mut u32,
    dst_len: i64,
) -> i32 {
    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the pointer and length contract checked
        // by `unpack_pixels`.
        unsafe { unpack_pixels(src, width, height, src_stride, format, dst, dst_len) }
    }))
    .unwrap_or(JPDFIUM_ERR_INVALID)
}

/// Unpacking body for [`jpdfium_rust_unpack_pixels`].
///
/// # Safety
///
/// Same contract as [`jpdfium_rust_unpack_pixels`].
unsafe fn unpack_pixels(
    src: *const u8,
    width: i32,
    height: i32,
    src_stride: i64,
    format: i32,
    dst: *mut u32,
    dst_len: i64,
) -> i32 {
    if src.is_null() || dst.is_null() || width <= 0 || height <= 0 {
        return JPDFIUM_ERR_INVALID;
    }
    let bpp: i64 = match format {
        1 => 1,
        2 | 4 => 3,
        3 | 5 => 4,
        _ => return JPDFIUM_ERR_INVALID,
    };
    let Some(pixels) = (width as i64).checked_mul(height as i64) else {
        return JPDFIUM_ERR_INVALID;
    };
    let Some(row_bytes) = (width as i64).checked_mul(bpp) else {
        return JPDFIUM_ERR_INVALID;
    };
    if dst_len < pixels || src_stride < row_bytes {
        return JPDFIUM_ERR_INVALID;
    }
    // Reject strides whose row-major extent overflows or exceeds the addressable
    // range, so the `y * stride` indexing below can never wrap.
    let Some(stride_extent) = src_stride.checked_mul(height as i64) else {
        return JPDFIUM_ERR_INVALID;
    };
    if stride_extent > isize::MAX as i64 {
        return JPDFIUM_ERR_INVALID;
    }
    let Some(dst_bytes) = pixels.checked_mul(4) else {
        return JPDFIUM_ERR_INVALID;
    };
    if dst_bytes > isize::MAX as i64 {
        return JPDFIUM_ERR_INVALID;
    }

    let w = width as usize;
    let h = height as usize;
    let stride = src_stride as usize;

    // SAFETY: the checks above guarantee non-null pointers, that every source
    // row `[y * stride, y * stride + row_bytes)` stays inside `stride_extent`
    // bytes, and that every destination row stays inside `pixels` u32s; both
    // extents are bounded by `isize::MAX`.
    unsafe {
        match format {
            1 => {
                for y in 0..h {
                    let s = std::slice::from_raw_parts(src.add(y * stride), w);
                    let d = std::slice::from_raw_parts_mut(dst.add(y * w), w);
                    for (di, &sv) in d.iter_mut().zip(s) {
                        let v = sv as u32;
                        *di = 0xFF00_0000 | (v << 16) | (v << 8) | v;
                    }
                }
            }
            2 => {
                for y in 0..h {
                    let s = std::slice::from_raw_parts(src.add(y * stride), w * 3);
                    let d = std::slice::from_raw_parts_mut(dst.add(y * w), w);
                    for (px, di) in s.as_chunks::<3>().0.iter().zip(d.iter_mut()) {
                        *di = 0xFF00_0000
                            | ((px[0] as u32) << 16)
                            | ((px[1] as u32) << 8)
                            | (px[2] as u32);
                    }
                }
            }
            3 => {
                for y in 0..h {
                    let s = std::slice::from_raw_parts(src.add(y * stride), w * 4);
                    let d = std::slice::from_raw_parts_mut(dst.add(y * w), w);
                    for (px, di) in s.as_chunks::<4>().0.iter().zip(d.iter_mut()) {
                        let k = px[3] as u32;
                        let c = 255 - (px[0] as u32 + k).min(255);
                        let m = 255 - (px[1] as u32 + k).min(255);
                        let yy = 255 - (px[2] as u32 + k).min(255);
                        *di = 0xFF00_0000 | (c << 16) | (m << 8) | yy;
                    }
                }
            }
            4 => {
                for y in 0..h {
                    let s = std::slice::from_raw_parts(src.add(y * stride), w * 3);
                    let d = std::slice::from_raw_parts_mut(dst.add(y * w), w);
                    for (px, di) in s.as_chunks::<3>().0.iter().zip(d.iter_mut()) {
                        *di = 0xFF00_0000
                            | ((px[2] as u32) << 16)
                            | ((px[1] as u32) << 8)
                            | (px[0] as u32);
                    }
                }
            }
            5 => {
                for y in 0..h {
                    let s = std::slice::from_raw_parts(src.add(y * stride), w * 4);
                    let d = std::slice::from_raw_parts_mut(dst.add(y * w), w);
                    for (px, di) in s.as_chunks::<4>().0.iter().zip(d.iter_mut()) {
                        *di = ((px[3] as u32) << 24)
                            | ((px[2] as u32) << 16)
                            | ((px[1] as u32) << 8)
                            | (px[0] as u32);
                    }
                }
            }
            _ => return JPDFIUM_ERR_INVALID,
        }
    }
    JPDFIUM_OK
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ffi::jpdfium_rust_free;
    use std::ptr::NonNull;

    #[test]
    fn resize_pixels_scales_and_clears_outputs_on_error() {
        let src = [0x40u8];
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_resize_pixels(src.as_ptr(), 1, 1, 1, 1, 2, 2, &mut out_ptr, &mut out_len)
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert!(!out_ptr.is_null());
        assert_eq!(out_len, 4);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let out = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) };
        assert!(out.iter().all(|&b| b.abs_diff(0x40) <= 1));
        unsafe { jpdfium_rust_free(out_ptr) };

        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 99i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_resize_pixels(
                std::ptr::null(),
                1,
                1,
                1,
                1,
                1,
                1,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_GENERIC);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_resize_pixels(src.as_ptr(), 1, 1, 1, 2, 1, 1, &mut out_ptr, &mut out_len)
        };
        assert_eq!(rc, JPDFIUM_ERR_GENERIC);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_resize_pixels(
                src.as_ptr(),
                1,
                1,
                1,
                1,
                1,
                1,
                std::ptr::null_mut(),
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }

    #[test]
    fn unpack_pixels_handles_all_formats() {
        let mut dst = [0u32; 2];
        let gray = [0u8, 0xFF];
        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(gray.as_ptr(), 2, 1, 2, 1, dst.as_mut_ptr(), 2) };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(dst, [0xFF00_0000, 0xFFFF_FFFF]);

        let rgb = [10u8, 20, 30];
        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(rgb.as_ptr(), 1, 1, 3, 2, dst.as_mut_ptr(), 1) };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(dst[0], 0xFF0A_141E);

        let bgr = [30u8, 20, 10];
        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(bgr.as_ptr(), 1, 1, 3, 4, dst.as_mut_ptr(), 1) };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(dst[0], 0xFF0A_141E);

        let bgrx = [30u8, 20, 10, 128];
        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(bgrx.as_ptr(), 1, 1, 4, 5, dst.as_mut_ptr(), 1) };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(dst[0], 0x800A_141E);

        let cmyk_white = [0u8, 0, 0, 0];
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_unpack_pixels(cmyk_white.as_ptr(), 1, 1, 4, 3, dst.as_mut_ptr(), 1)
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(dst[0], 0xFFFF_FFFF);
    }

    #[test]
    fn unpack_pixels_honours_stride_and_rejects_bad_input() {
        let mut dst = [0u32; 2];
        let padded = [0x11u8, 0xEE, 0x22, 0xEE];
        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(padded.as_ptr(), 1, 2, 2, 1, dst.as_mut_ptr(), 2) };
        assert_eq!(rc, JPDFIUM_OK);
        assert_eq!(dst, [0xFF11_1111, 0xFF22_2222]);

        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(padded.as_ptr(), 1, 2, 2, 9, dst.as_mut_ptr(), 2) };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);

        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(padded.as_ptr(), 1, 2, 2, 1, dst.as_mut_ptr(), 1) };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);

        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_unpack_pixels(padded.as_ptr(), 2, 1, 1, 1, dst.as_mut_ptr(), 2) };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_unpack_pixels(padded.as_ptr(), 1, 2, 2, 1, std::ptr::null_mut(), 2)
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }
}
