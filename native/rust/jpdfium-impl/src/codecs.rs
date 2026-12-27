//! Bilevel and raster image codec encoders (CMYK JPEG, mozjpeg, CCITT G4, JBIG2).

use std::cell::RefCell;
use std::slice;

use crate::ffi::{
    clear_out_pair, malloc_copy, store_bytes, vec_to_c_buf, JPDFIUM_ERR_ALLOC, JPDFIUM_ERR_GENERIC,
    JPDFIUM_ERR_INVALID, JPDFIUM_OK,
};

thread_local! {
    /// Reused encoding buffer. JPEG output is copied into a libc allocation
    /// for the C ABI, but the scratch Vec keeps its capacity between images.
    static CMYK_JPEG_BUFFER: RefCell<Vec<u8>> = const { RefCell::new(Vec::new()) };
}

/// Unpack one MSB-first packed 1-bit row into `emit` calls for each pixel.
fn unpack_msb_row_bits(row: &[u8], width: usize, mut emit: impl FnMut(u8)) {
    let full_bytes = width / 8;
    let tail_bits = width % 8;
    for &byte in &row[..full_bytes] {
        for shift in (0..8).rev() {
            emit((byte >> shift) & 1);
        }
    }
    if tail_bits > 0 {
        let byte = row[full_bytes];
        for shift in ((8 - tail_bits)..8).rev() {
            emit((byte >> shift) & 1);
        }
    }
}

/// Encode 4-component DeviceCMYK sample data as a CMYK JPEG byte stream.
///
/// `cmyk` must point to `cmyk_len` bytes holding `width * height * 4` samples
/// in standard DeviceCMYK order, one byte per channel, where 0 means no ink.
/// The encoder writes an Adobe APP14 marker with transform=0 and stores the
/// samples inverted (255 - value), matching the `/Decode [1 0 1 0 1 0 1 0]`
/// entry PDFium attaches when it re-embeds a 4-component JPEG - so the values
/// round-trip through PDFium's image pipeline back to the intended ink levels.
///
/// Returns 0 and fills out_ptr/out_len on success. The output is allocated
/// with libc::malloc and must be freed with jpdfium_rust_free.
///
/// # Safety
/// `cmyk` must point to `cmyk_len` readable bytes; the out pointers must be
/// valid writable pointers.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_encode_cmyk_jpeg(
    cmyk: *const u8,
    cmyk_len: i64,
    width: i32,
    height: i32,
    quality: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the input and out-pointer contract; the
        // body validates lengths before forming any slice.
        unsafe { encode_cmyk_jpeg(cmyk, cmyk_len, width, height, quality, out_ptr, out_len) }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

/// Encoding body, separated so the exported wrapper can contain panics.
///
/// # Safety
/// `cmyk` must point to `cmyk_len` readable bytes; the out pointers must be
/// valid writable pointers.
#[allow(clippy::too_many_arguments)]
unsafe fn encode_cmyk_jpeg(
    cmyk: *const u8,
    cmyk_len: i64,
    width: i32,
    height: i32,
    quality: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    if cmyk.is_null() || width <= 0 || height <= 0 || width > 65535 || height > 65535 {
        return JPDFIUM_ERR_INVALID;
    }

    let Some(needed) = (width as usize)
        .checked_mul(height as usize)
        .and_then(|pixels| pixels.checked_mul(4))
    else {
        return JPDFIUM_ERR_INVALID;
    };
    let Some(available) = usize::try_from(cmyk_len).ok() else {
        return JPDFIUM_ERR_INVALID;
    };
    if needed > available || needed > isize::MAX as usize {
        return JPDFIUM_ERR_INVALID;
    }

    // SAFETY: `cmyk` is non-null and readable for `cmyk_len >= needed` bytes,
    // and `needed` fits within the maximum slice length.
    let data = unsafe { slice::from_raw_parts(cmyk, needed) };
    let quality = quality.clamp(1, 100) as u8;

    let mut buffer = CMYK_JPEG_BUFFER.with(|cell| std::mem::take(&mut *cell.borrow_mut()));
    buffer.clear();
    let encoder = jpeg_encoder::Encoder::new(&mut buffer, quality);
    let encoded = encoder
        .encode(
            data,
            width as u16,
            height as u16,
            jpeg_encoder::ColorType::Cmyk,
        )
        .is_ok();
    if !encoded || buffer.is_empty() {
        CMYK_JPEG_BUFFER.with(|cell| *cell.borrow_mut() = buffer);
        return JPDFIUM_ERR_GENERIC;
    }

    // SAFETY: `buffer` is a non-empty valid byte slice; malloc_copy returns a
    // caller-owned libc allocation.
    let ptr = unsafe { malloc_copy(&buffer) };
    let len = buffer.len();
    let capacity = buffer.capacity();
    if capacity > 4 * 1024 * 1024 {
        // A single huge JPEG must not pin its capacity to a long-lived worker.
        CMYK_JPEG_BUFFER.with(|cell| *cell.borrow_mut() = Vec::new());
    } else {
        CMYK_JPEG_BUFFER.with(|cell| *cell.borrow_mut() = buffer);
    }
    if ptr.is_null() {
        return JPDFIUM_ERR_GENERIC;
    }
    // SAFETY: out_ptr and out_len were validated non-null by the wrapper.
    unsafe {
        *out_ptr = ptr;
        *out_len = len as i64;
    }
    JPDFIUM_OK
}

/// Encode interleaved 8-bit gray (1 byte/px) or RGB (3 bytes/px) pixels as a
/// baseline JPEG with optimized Huffman tables. RGB uses 4:2:0 chroma.
///
/// The encoder uses optimized Huffman tables, trellis quantization and
/// deringing; its output can differ from ImageIO at the same quality setting.
///
/// # Safety
/// `pixels` must point to `pixels_len` readable bytes; the out pointers must be
/// valid writable pointers.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn jpdfium_rust_encode_jpeg(
    pixels: *const u8,
    pixels_len: i64,
    width: i32,
    height: i32,
    components: i32,
    quality: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: delegating to the `_ex` entry point, which validates the out
    // pointers, clears them on entry, and contains panics.
    unsafe {
        jpdfium_rust_encode_jpeg_ex(
            pixels, pixels_len, width, height, components, quality, 0, out_ptr, out_len,
        )
    }
}

/// As [`jpdfium_rust_encode_jpeg`], with a progressive-scan flag.
///
/// # Safety
/// `pixels` must point to `pixels_len` readable bytes; the out pointers must be
/// valid writable pointers.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn jpdfium_rust_encode_jpeg_ex(
    pixels: *const u8,
    pixels_len: i64,
    width: i32,
    height: i32,
    components: i32,
    quality: i32,
    progressive: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the input and out-pointer contract; the
        // body validates lengths before forming any slice.
        unsafe {
            encode_jpeg(
                pixels,
                pixels_len,
                width,
                height,
                components,
                quality,
                progressive != 0,
                out_ptr,
                out_len,
            )
        }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

/// Encoding body, separated so the exported wrapper can contain panics.
///
/// # Safety
/// `pixels` must point to `pixels_len` readable bytes; the out pointers must
/// be valid writable pointers.
#[allow(clippy::too_many_arguments)]
unsafe fn encode_jpeg(
    pixels: *const u8,
    pixels_len: i64,
    width: i32,
    height: i32,
    components: i32,
    quality: i32,
    progressive: bool,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    let color = match components {
        1 => mozjpeg_rs::Subsampling::Gray,
        3 => mozjpeg_rs::Subsampling::S420,
        _ => return JPDFIUM_ERR_INVALID,
    };
    if pixels.is_null() || width <= 0 || height <= 0 || width > 65535 || height > 65535 {
        return JPDFIUM_ERR_INVALID;
    }

    let Some(needed) = (width as usize)
        .checked_mul(height as usize)
        .and_then(|pixels| pixels.checked_mul(components as usize))
    else {
        return JPDFIUM_ERR_INVALID;
    };
    let Some(available) = usize::try_from(pixels_len).ok() else {
        return JPDFIUM_ERR_INVALID;
    };
    if needed > available || needed > isize::MAX as usize {
        return JPDFIUM_ERR_INVALID;
    }

    // SAFETY: `pixels` is non-null and readable for `pixels_len >= needed`
    // bytes, and `needed` fits within the maximum slice length.
    let data = unsafe { slice::from_raw_parts(pixels, needed) };
    let quality = quality.clamp(1, 100) as u8;

    // Baseline is the default for maximum reader compatibility; progressive
    // saves 4-5% more on scans. Both presets enable trellis quantization,
    // deringing and optimized Huffman tables.
    let preset = if progressive {
        mozjpeg_rs::Preset::ProgressiveBalanced
    } else {
        mozjpeg_rs::Preset::BaselineBalanced
    };
    let encoder = mozjpeg_rs::Encoder::new(preset)
        .quality(quality)
        .subsampling(color)
        .trellis(mozjpeg_rs::TrellisConfig::default())
        .optimize_huffman(true)
        .overshoot_deringing(true);
    let encoded = if components == 1 {
        encoder.encode_gray(data, width as u32, height as u32)
    } else {
        encoder.encode_rgb(data, width as u32, height as u32)
    };
    let buffer = match encoded {
        Ok(bytes) if !bytes.is_empty() => bytes,
        _ => return JPDFIUM_ERR_GENERIC,
    };

    // SAFETY: out_ptr and out_len were validated non-null by the wrapper.
    if unsafe { store_bytes(buffer, out_ptr, out_len) } {
        JPDFIUM_OK
    } else {
        JPDFIUM_ERR_ALLOC
    }
}

/// Encode a packed 1-bit image as CCITT Group 4 (T.6) for PDF
/// `/CCITTFaxDecode` with `/K -1`.
///
/// `pixels` is row-major, MSB-first, one bit per pixel. A set bit is white by
/// default (DeviceGray convention); `invert` flips that interpretation. The
/// caller supplies the final `/BlackIs1` value to match.
///
/// # Safety
/// `pixels` must point to `pixels_len` readable bytes; the out pointers must be
/// valid writable pointers.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn jpdfium_rust_encode_ccitt_g4(
    pixels: *const u8,
    pixels_len: i64,
    width: i32,
    height: i32,
    invert: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the input and out-pointer contract; the
        // body validates lengths before forming any slice.
        unsafe {
            encode_ccitt_g4(
                pixels,
                pixels_len,
                width,
                height,
                invert != 0,
                out_ptr,
                out_len,
            )
        }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

/// Encoding body for [`jpdfium_rust_encode_ccitt_g4`].
///
/// # Safety
/// `pixels` must point to `pixels_len` readable bytes; the out pointers must be
/// valid writable pointers.
#[allow(clippy::too_many_arguments)]
unsafe fn encode_ccitt_g4(
    pixels: *const u8,
    pixels_len: i64,
    width: i32,
    height: i32,
    invert: bool,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    let Some(pixel_count) = (width as i64).checked_mul(height as i64) else {
        return JPDFIUM_ERR_INVALID;
    };
    if pixels.is_null()
        || width <= 0
        || height <= 0
        || width > 64 * 1024
        || height > 64 * 1024
        || pixel_count > 64 * 1024 * 1024
    {
        return JPDFIUM_ERR_INVALID;
    }
    let width_px = width as usize;
    let height_px = height as usize;
    let row_bytes = width_px.div_ceil(8);
    let Some(needed) = row_bytes.checked_mul(height_px) else {
        return JPDFIUM_ERR_INVALID;
    };
    let Some(available) = usize::try_from(pixels_len).ok() else {
        return JPDFIUM_ERR_INVALID;
    };
    if needed > available || needed > isize::MAX as usize {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: `pixels` is non-null and readable for `pixels_len >= needed`
    // bytes, and `needed` fits within the maximum slice length.
    let data = unsafe { slice::from_raw_parts(pixels, needed) };
    let writer = fax::VecWriter::with_capacity(needed / 8 + 64);
    let mut encoder = fax::encoder::Encoder::new(writer);
    // A set bit is white unless inverted; compare each unpacked bit against
    // this value so the invert branch stays out of the pixel loop.
    let white_bit = if invert { 0 } else { 1 };
    let mut line = Vec::with_capacity(width_px);
    for y in 0..height_px {
        let row = &data[y * row_bytes..(y + 1) * row_bytes];
        line.clear();
        unpack_msb_row_bits(row, width_px, |bit| {
            line.push(if bit == white_bit {
                fax::Color::White
            } else {
                fax::Color::Black
            });
        });
        if encoder
            .encode_line(line.iter().copied(), width_px as u32)
            .is_err()
        {
            return JPDFIUM_ERR_GENERIC;
        }
    }
    let writer = match encoder.finish() {
        Ok(writer) => writer,
        Err(_) => return JPDFIUM_ERR_GENERIC,
    };
    let buffer = writer.finish();
    // SAFETY: out_ptr and out_len were validated non-null by the wrapper.
    if unsafe { store_bytes(buffer, out_ptr, out_len) } {
        JPDFIUM_OK
    } else {
        JPDFIUM_ERR_ALLOC
    }
}

/// Encode a packed 1-bit image as a PDF JBIG2 fragment pair.
///
/// `pixels` is row-major, MSB-first, one bit per pixel; a set bit means white
/// (DeviceGray). The returned `page` is the image stream; `globals`, when
/// non-empty, is the `/JBIG2Globals` stream.
///
/// # Safety
/// `pixels` must point to `pixels_len` readable bytes; all out pointers must be
/// valid writable pointers.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn jpdfium_rust_encode_jbig2(
    pixels: *const u8,
    pixels_len: i64,
    width: i32,
    height: i32,
    invert: i32,
    page_out: *mut *mut u8,
    page_len: *mut i64,
    globals_out: *mut *mut u8,
    globals_len: *mut i64,
) -> i32 {
    if page_out.is_null() || page_len.is_null() || globals_out.is_null() || globals_len.is_null() {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: all four out pointers were checked non-null and the caller
    // guarantees they are valid for writes.
    unsafe {
        *page_out = std::ptr::null_mut();
        *page_len = 0;
        *globals_out = std::ptr::null_mut();
        *globals_len = 0;
    }
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the input and out-pointer contract; the
        // body validates lengths before forming any slice.
        unsafe {
            encode_jbig2(
                pixels,
                pixels_len,
                width,
                height,
                invert != 0,
                page_out,
                page_len,
                globals_out,
                globals_len,
            )
        }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

/// Encoding body for [`jpdfium_rust_encode_jbig2`].
///
/// # Safety
/// `pixels` must point to `pixels_len` readable bytes; all out pointers must be
/// valid writable pointers.
#[allow(clippy::too_many_arguments)]
unsafe fn encode_jbig2(
    pixels: *const u8,
    pixels_len: i64,
    width: i32,
    height: i32,
    invert: bool,
    page_out: *mut *mut u8,
    page_len: *mut i64,
    globals_out: *mut *mut u8,
    globals_len: *mut i64,
) -> i32 {
    let Some(pixel_count) = (width as i64).checked_mul(height as i64) else {
        return JPDFIUM_ERR_INVALID;
    };
    if pixels.is_null()
        || width <= 0
        || height <= 0
        || width > 64 * 1024
        || height > 64 * 1024
        || pixel_count > 64 * 1024 * 1024
    {
        return JPDFIUM_ERR_INVALID;
    }
    let width_px = width as usize;
    let height_px = height as usize;
    let row_bytes = width_px.div_ceil(8);
    let Some(needed) = row_bytes.checked_mul(height_px) else {
        return JPDFIUM_ERR_INVALID;
    };
    let Some(available) = usize::try_from(pixels_len).ok() else {
        return JPDFIUM_ERR_INVALID;
    };
    if needed > available || needed > isize::MAX as usize {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: `pixels` is non-null and readable for `pixels_len >= needed`
    // bytes, and `needed` fits within the maximum slice length.
    let packed = unsafe { slice::from_raw_parts(pixels, needed) };
    let Some(raster_len) = width_px.checked_mul(height_px) else {
        return JPDFIUM_ERR_INVALID;
    };
    // A set bit means white (raster 0) unless inverted, so the unpacked
    // raster value is `bit ^ white_bit`.
    let white_bit = if invert { 0 } else { 1 };
    let mut raster = Vec::with_capacity(raster_len);
    for y in 0..height_px {
        let row = &packed[y * row_bytes..(y + 1) * row_bytes];
        unpack_msb_row_bits(row, width_px, |bit| raster.push(bit ^ white_bit));
    }
    let context =
        jbig2enc_rust::Jbig2Context::with_config(jbig2enc_rust::Jbig2Config::text_lossless(), true);
    let encoded = match jbig2enc_rust::encode_single_image_with_config(
        &raster,
        width as u32,
        height as u32,
        context,
    ) {
        Ok(encoded) => encoded,
        Err(_) => return JPDFIUM_ERR_GENERIC,
    };
    let jbig2enc_rust::Jbig2EncodeResult {
        page_data,
        global_data,
    } = encoded;
    let Some((page_ptr, page_len_value)) = vec_to_c_buf(page_data) else {
        return JPDFIUM_ERR_ALLOC;
    };
    // SAFETY: out pointers were validated non-null by the wrapper.
    unsafe {
        *page_out = page_ptr;
        *page_len = page_len_value;
    }
    if let Some(globals) = global_data {
        let Some((globals_ptr, globals_len_value)) = vec_to_c_buf(globals) else {
            // SAFETY: page_ptr came from vec_to_c_buf and the partial outputs
            // belong to this function until we publish globals.
            unsafe {
                libc::free(page_ptr as *mut libc::c_void);
                *page_out = std::ptr::null_mut();
                *page_len = 0;
            }
            return JPDFIUM_ERR_ALLOC;
        };
        // SAFETY: out pointers were validated non-null by the wrapper.
        unsafe {
            *globals_out = globals_ptr;
            *globals_len = globals_len_value;
        }
    }
    JPDFIUM_OK
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ffi::jpdfium_rust_free;
    use std::ptr::NonNull;

    fn assert_jpeg(bytes: &[u8]) {
        assert!(bytes.len() > 4);
        assert_eq!(&bytes[..2], &[0xFF, 0xD8]);
        assert_eq!(&bytes[bytes.len() - 2..], &[0xFF, 0xD9]);
    }

    #[test]
    fn encode_jpeg_writes_gray_rgb_and_progressive() {
        let gray = [0x80u8; 8 * 8];
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_jpeg(
                gray.as_ptr(),
                gray.len() as i64,
                8,
                8,
                1,
                75,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let bytes = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
        unsafe { jpdfium_rust_free(out_ptr) };
        assert_jpeg(&bytes);

        let rgb = [0x40u8; 16 * 16 * 3];
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_jpeg_ex(
                rgb.as_ptr(),
                rgb.len() as i64,
                16,
                16,
                3,
                75,
                1,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let bytes = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
        unsafe { jpdfium_rust_free(out_ptr) };
        assert_jpeg(&bytes);

        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 5i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_jpeg(
                gray.as_ptr(),
                gray.len() as i64,
                8,
                8,
                2,
                75,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);
    }

    #[test]
    fn encode_cmyk_jpeg_encodes_and_rejects_short_input() {
        let cmyk = [64u8; 8 * 8 * 4];
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_cmyk_jpeg(
                cmyk.as_ptr(),
                cmyk.len() as i64,
                8,
                8,
                80,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let bytes = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
        unsafe { jpdfium_rust_free(out_ptr) };
        assert_jpeg(&bytes);
        assert!(bytes.windows(5).any(|w| w == b"Adobe"));

        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 3i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_cmyk_jpeg(cmyk.as_ptr(), 4, 8, 8, 80, &mut out_ptr, &mut out_len)
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_cmyk_jpeg(
                cmyk.as_ptr(),
                cmyk.len() as i64,
                8,
                8,
                80,
                std::ptr::null_mut(),
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }

    #[test]
    fn encode_ccitt_g4_encodes_and_rejects_bad_input() {
        let packed: Vec<u8> = (0..32)
            .map(|i| if i % 2 == 0 { 0xAA } else { 0x55 })
            .collect();
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_ccitt_g4(
                packed.as_ptr(),
                packed.len() as i64,
                16,
                16,
                0,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert!(!out_ptr.is_null());
        assert!(out_len > 0);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        unsafe { jpdfium_rust_free(out_ptr) };

        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 8i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_ccitt_g4(packed.as_ptr(), 1, 16, 16, 0, &mut out_ptr, &mut out_len)
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_ccitt_g4(
                packed.as_ptr(),
                packed.len() as i64,
                16,
                16,
                0,
                std::ptr::null_mut(),
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }

    #[test]
    fn encode_jbig2_rejects_bad_input_and_clears_outputs() {
        let mut page_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut page_len = 10i64;
        let mut globals_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut globals_len = 20i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_encode_jbig2(
                std::ptr::null(),
                0,
                8,
                8,
                0,
                &mut page_ptr,
                &mut page_len,
                &mut globals_ptr,
                &mut globals_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
        assert!(page_ptr.is_null());
        assert_eq!(page_len, 0);
        assert!(globals_ptr.is_null());
        assert_eq!(globals_len, 0);
    }

    /// Glyph-like 1-bit tile: 8x10 with one 1-pixel notch/gap difference from
    /// its neighbours, so near-identical symbols ('c'/'e', '0'/'O', '1'/'l')
    /// exercise the symbol dictionary's exact-match path.
    fn glyph(kind: usize) -> [[bool; 8]; 10] {
        let mut g = [[false; 8]; 10];
        // Hollow box body shared by every glyph.
        for row in g.iter_mut().take(9).skip(1) {
            row[1] = true;
            row[6] = true;
        }
        g[1][1..7].fill(true);
        g[8][1..7].fill(true);
        match kind {
            0 => g[5][2] = true, // 'e' crossbar
            1 => {
                g[5][2] = true;
                g[4][3] = true;
            } // differs by one pixel
            2 => g[2][4] = true, // '0' dot
            3 => {
                g[2][4] = true;
                g[6][4] = true; // 'O' second dot
            }
            4 => g[3][2] = true, // 'l' stem
            _ => {}
        }
        g
    }

    #[test]
    fn near_identical_glyphs_round_trip_bit_exact() {
        const W: usize = 60;
        const H: usize = 40;
        let row_bytes = W.div_ceil(8);
        let mut packed = vec![0u8; row_bytes * H];

        // Two rows of five glyphs each, all near-identical but distinct.
        for i in 0..10 {
            let g = glyph(i % 6);
            let ox = 2 + (i % 5) * 11;
            let oy = 3 + (i / 5) * 16;
            for (y, row) in g.iter().enumerate() {
                for (x, &black) in row.iter().enumerate() {
                    if black {
                        let px = ox + x;
                        let py = oy + y;
                        // A set bit means white in the PDF stream, so black is 0.
                        packed[py * row_bytes + px / 8] &= !(0x80 >> (px % 8));
                    } else {
                        let px = ox + x;
                        let py = oy + y;
                        packed[py * row_bytes + px / 8] |= 0x80 >> (px % 8);
                    }
                }
            }
        }

        let mut page_ptr: *mut u8 = std::ptr::null_mut();
        let mut page_len: i64 = 0;
        let mut globals_ptr: *mut u8 = std::ptr::null_mut();
        let mut globals_len: i64 = 0;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            encode_jbig2(
                packed.as_ptr(),
                packed.len() as i64,
                W as i32,
                H as i32,
                false,
                &mut page_ptr,
                &mut page_len,
                &mut globals_ptr,
                &mut globals_len,
            )
        };
        assert_eq!(rc, JPDFIUM_OK, "encode_jbig2 must succeed");
        assert!(!page_ptr.is_null() && page_len > 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let page = unsafe { slice::from_raw_parts(page_ptr, page_len as usize) }.to_vec();
        let globals = if globals_ptr.is_null() {
            None
        } else {
            // SAFETY: the test passes valid local buffers and pointers for the call.
            Some(unsafe { slice::from_raw_parts(globals_ptr, globals_len as usize) }.to_vec())
        };
        // SAFETY: the test passes valid local buffers and pointers for the call.
        unsafe {
            libc::free(page_ptr as *mut libc::c_void);
            if !globals_ptr.is_null() {
                libc::free(globals_ptr as *mut libc::c_void);
            }
        }

        let decoded = jbig2enc_rust::decode::decode_embedded(
            globals.as_deref(),
            &page,
            &jbig2enc_rust::decode::DecodeOptions::default(),
        )
        .expect("encoded JBIG2 must decode");
        assert_eq!(decoded.width() as usize, W);
        assert_eq!(decoded.height() as usize, H);

        let decoded_bytes = decoded.as_msb_bytes().to_vec();
        assert_eq!(decoded_bytes.len(), packed.len());
        for y in 0..H {
            for x in 0..W {
                // The PDF stream stores 1 = white; the decoder's bitmap stores
                // 1 = black, so the two are exact complements of each other.
                let a = (packed[y * row_bytes + x / 8] >> (7 - (x % 8))) & 1;
                let b = (decoded_bytes[y * row_bytes + x / 8] >> (7 - (x % 8))) & 1;
                assert_eq!(1 - a, b, "pixel mismatch at ({x},{y})");
            }
        }
    }
}
