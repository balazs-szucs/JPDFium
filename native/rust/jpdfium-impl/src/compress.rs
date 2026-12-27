//! PDF stream compression and PNG optimisation.

use flate2::read::ZlibDecoder;
use lopdf::Document;
use std::io::{Cursor, Read};
use zopfli::{compress as zopfli_compress, Format, Options};

use crate::ffi::{
    checked_bytes, clear_out_pair, store_bytes, JPDFIUM_ERR_ALLOC, JPDFIUM_ERR_GENERIC,
    JPDFIUM_ERR_INVALID, JPDFIUM_OK,
};

/// Decompress ZLib (FlateDecode) bytes using flate2.
/// Returns the raw content, or None on failure.
fn flate2_decompress_zlib(data: &[u8]) -> Option<Vec<u8>> {
    let mut decoder = ZlibDecoder::new(data);
    let mut output = Vec::new();
    decoder.read_to_end(&mut output).ok()?;
    Some(output)
}

/// Compress `input` with zopfli using ZLib format (matches PDF FlateDecode).
/// Returns None if compression fails or produces output no smaller than `input`.
fn zopfli_compress_zlib(input: &[u8], iterations: u32) -> Option<Vec<u8>> {
    if input.is_empty() {
        return None;
    }
    let iters = std::num::NonZeroU64::new(iterations.max(1) as u64)
        .unwrap_or(std::num::NonZeroU64::new(15).unwrap());
    let options = Options {
        iteration_count: iters,
        ..Options::default()
    };
    let mut output: Vec<u8> = Vec::new();
    match zopfli_compress(options, Format::Zlib, input, &mut output) {
        Ok(()) if output.len() < input.len() => Some(output),
        _ => None,
    }
}

/// True only when `/Filter` names a single FlateDecode layer (`/FlateDecode`
/// or `/Fl`, directly or as a 1-element array). Multi-stage filter chains
/// (e.g. `[/FlateDecode /DCTDecode]`) must not have their filter overwritten
/// with a single `/FlateDecode` entry by the flate2 fallback.
fn stream_is_single_flate(dict: &lopdf::Dictionary) -> bool {
    match dict.get(b"Filter") {
        Ok(lopdf::Object::Name(name)) => name == b"FlateDecode" || name == b"Fl",
        Ok(lopdf::Object::Array(items)) if items.len() == 1 => {
            matches!(&items[0], lopdf::Object::Name(name) if name == b"FlateDecode" || name == b"Fl")
        }
        _ => false,
    }
}

fn compress_pdf_impl(input: &[u8], iterations: u32) -> Result<Vec<u8>, Box<dyn std::error::Error>> {
    let mut doc = Document::load_from(Cursor::new(input))?;
    // lopdf loads some documents (e.g. encrypted ones it cannot decode) as
    // an empty object set whose trailer still points at missing objects.
    // Saving that shell succeeds but produces a file no reader can open,
    // so refuse here instead of emitting it as a successful compression.
    doc.catalog()?;

    // lopdf's decompress() uses flate2 internally for all FlateDecode streams.
    doc.decompress();

    for obj in doc.objects.values_mut() {
        if let lopdf::Object::Stream(ref mut stream) = obj {
            if stream.content.is_empty() || !stream.allows_compression {
                continue;
            }

            // After doc.decompress(), streams that were successfully decoded
            // no longer have a Filter entry. Streams that lopdf could NOT
            // decode still have Filter set.
            let still_filtered = stream.dict.get(b"Filter").is_ok();

            if still_filtered {
                if !stream_is_single_flate(&stream.dict) {
                    continue; // Never collapse multi-filter chains or non-Flate streams.
                }
                // lopdf left this stream compressed - try flate2 as a fallback.
                let Some(raw) = flate2_decompress_zlib(&stream.content) else {
                    continue; // Cannot decode; leave stream untouched.
                };
                // Re-compress with zopfli. Only replace if we actually produce
                // smaller output (zopfli_compress_zlib returns None otherwise).
                if let Some(compressed) = zopfli_compress_zlib(&raw, iterations) {
                    stream.content = compressed;
                    // Ensure the Filter entry is set correctly (flate2-decoded
                    // streams had their Filter removed by doc.decompress()).
                    stream
                        .dict
                        .set("Filter", lopdf::Object::Name(b"FlateDecode".to_vec()));
                }
                // Otherwise leave the original stream bytes, /Filter, and /DecodeParms untouched.
            } else if let Some(compressed) = zopfli_compress_zlib(&stream.content, iterations) {
                // Borrow the uncompressed content directly; only move a new
                // buffer in when zopfli actually shrinks it.
                stream.content = compressed;
                stream
                    .dict
                    .set("Filter", lopdf::Object::Name(b"FlateDecode".to_vec()));
            }
        }
    }

    let mut output = Vec::new();
    output
        .try_reserve(input.len())
        .map_err(|e| format!("output allocation failed: {e}"))?;
    doc.save_to(&mut Cursor::new(&mut output))?;
    Ok(output)
}

/// Compress a PDF using lopdf + zopfli for superior FlateDecode streams.
///
/// Pipeline:
///   1. Load PDF with lopdf (tolerant parser).
///   2. `doc.decompress()` - strips all Filter entries, exposing raw content.
///      Streams lopdf could not decompress are retried with flate2 directly.
///   3. Re-compress each decompressed stream with zopfli (ZLib format).
///   4. `doc.save_to()` - write corrected output.
///
/// # Safety
/// `input` must point to `input_len` valid bytes. When non-null, `out_ptr` and
/// `out_len` must be valid writable pointers.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_compress_pdf(
    input: *const u8,
    input_len: i64,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
    zopfli_iters: i32,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller guarantees `input` is readable for `input_len`
        // bytes; the helper rejects null, non-positive, and oversized lengths.
        let Some(input_slice) = (unsafe { checked_bytes(input, input_len) }) else {
            return JPDFIUM_ERR_GENERIC;
        };
        let iterations = zopfli_iters.max(1) as u32;

        match compress_pdf_impl(input_slice, iterations) {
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

/// Optimise a standalone PNG byte stream using oxipng (lossless).
///
/// Useful for PNG images extracted from a PDF (e.g. via jpdfium_render_page or
/// image-object extraction) before re-embedding. oxipng removes superfluous
/// metadata, optimises filter selection, and re-deflates with zopfli for the
/// smallest possible lossless PNG.
///
/// Returns 0 and fills out_ptr/out_len only if the optimised output is
/// strictly smaller than the input.  Returns -1 if no improvement was found or
/// if the input is not a valid PNG.
///
/// # Safety
/// `input` must point to `input_len` valid bytes. When non-null, `out_ptr` and
/// `out_len` must be valid writable pointers.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_compress_png(
    input: *const u8,
    input_len: i64,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
    level: i32,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller guarantees `input` is readable for `input_len`
        // bytes; the helper rejects null, non-positive, and oversized lengths.
        let Some(input_slice) = (unsafe { checked_bytes(input, input_len) }) else {
            return JPDFIUM_ERR_GENERIC;
        };
        let preset = level.clamp(0, 6) as u8;

        let options = oxipng::Options::from_preset(preset);
        match oxipng::optimize_from_memory(input_slice, &options) {
            Ok(optimized) if optimized.len() < input_slice.len() => {
                // SAFETY: out_ptr and out_len were validated and cleared above.
                if unsafe { store_bytes(optimized, out_ptr, out_len) } {
                    JPDFIUM_OK
                } else {
                    JPDFIUM_ERR_ALLOC
                }
            }
            Ok(_) => JPDFIUM_ERR_GENERIC,  // already optimal
            Err(_) => JPDFIUM_ERR_GENERIC, // not a valid PNG
        }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ffi::jpdfium_rust_free;
    use crate::test_support::minimal_pdf;
    use flate2::write::ZlibEncoder;
    use flate2::Compression;
    use lopdf::{Dictionary, Object};
    use std::io::Write as _;
    use std::ptr::NonNull;

    #[test]
    fn single_flate_filter_guard_rejects_multi_stage_chains() {
        let mut single = Dictionary::new();
        single.set("Filter", Object::Name(b"FlateDecode".to_vec()));
        assert!(stream_is_single_flate(&single));

        let mut single_abbrev = Dictionary::new();
        single_abbrev.set("Filter", Object::Name(b"Fl".to_vec()));
        assert!(stream_is_single_flate(&single_abbrev));

        let mut single_array = Dictionary::new();
        single_array.set(
            "Filter",
            Object::Array(vec![Object::Name(b"FlateDecode".to_vec())]),
        );
        assert!(stream_is_single_flate(&single_array));

        let mut multi_chain = Dictionary::new();
        multi_chain.set(
            "Filter",
            Object::Array(vec![
                Object::Name(b"FlateDecode".to_vec()),
                Object::Name(b"DCTDecode".to_vec()),
            ]),
        );
        assert!(!stream_is_single_flate(&multi_chain));

        let mut non_flate = Dictionary::new();
        non_flate.set("Filter", Object::Name(b"DCTDecode".to_vec()));
        assert!(!stream_is_single_flate(&non_flate));
    }

    #[test]
    fn compress_pdf_rejects_bad_input_and_clears_outputs() {
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 42i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_compress_pdf(std::ptr::null(), 0, &mut out_ptr, &mut out_len, 1)
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        let garbage = b"not a pdf";
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 7i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_compress_pdf(
                garbage.as_ptr(),
                garbage.len() as i64,
                &mut out_ptr,
                &mut out_len,
                1,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_GENERIC);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_compress_pdf(
                garbage.as_ptr(),
                garbage.len() as i64,
                std::ptr::null_mut(),
                &mut out_len,
                1,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }

    #[test]
    fn compress_pdf_round_trips_a_valid_pdf() {
        let pdf = minimal_pdf();
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_compress_pdf(
                pdf.as_ptr(),
                pdf.len() as i64,
                &mut out_ptr,
                &mut out_len,
                1,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert!(!out_ptr.is_null());
        assert!(out_len > 0);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let compressed = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
        unsafe { jpdfium_rust_free(out_ptr) };
        assert!(Document::load_from(Cursor::new(&compressed)).is_ok());
    }

    fn crc32(bytes: &[u8]) -> u32 {
        let mut crc = 0xFFFF_FFFFu32;
        for &byte in bytes {
            crc ^= byte as u32;
            for _ in 0..8 {
                crc = if crc & 1 != 0 {
                    (crc >> 1) ^ 0xEDB8_8320
                } else {
                    crc >> 1
                };
            }
        }
        !crc
    }

    fn png_chunk(kind: &[u8; 4], data: &[u8]) -> Vec<u8> {
        let mut chunk = Vec::with_capacity(12 + data.len());
        chunk.extend_from_slice(&(data.len() as u32).to_be_bytes());
        chunk.extend_from_slice(kind);
        chunk.extend_from_slice(data);
        let mut crc_input = Vec::with_capacity(4 + data.len());
        crc_input.extend_from_slice(kind);
        crc_input.extend_from_slice(data);
        chunk.extend_from_slice(&crc32(&crc_input).to_be_bytes());
        chunk
    }

    /// Build a valid grayscale PNG whose IDAT is stored uncompressed, so
    /// oxipng always has room to shrink it.
    fn test_png(width: u32, height: u32) -> Vec<u8> {
        let mut raw = Vec::with_capacity((1 + width as usize) * height as usize);
        for y in 0..height {
            raw.push(0);
            for x in 0..width {
                raw.push(((x * 7 + y * 13) & 0xFF) as u8);
            }
        }
        let mut encoder = ZlibEncoder::new(Vec::new(), Compression::none());
        encoder.write_all(&raw).expect("write raw scanlines");
        let idat = encoder.finish().expect("finish zlib stream");

        let mut ihdr = Vec::with_capacity(13);
        ihdr.extend_from_slice(&width.to_be_bytes());
        ihdr.extend_from_slice(&height.to_be_bytes());
        ihdr.extend_from_slice(&[8, 0, 0, 0, 0]);

        let mut png = Vec::new();
        png.extend_from_slice(&[137, 80, 78, 71, 13, 10, 26, 10]);
        png.extend_from_slice(&png_chunk(b"IHDR", &ihdr));
        png.extend_from_slice(&png_chunk(b"IDAT", &idat));
        png.extend_from_slice(&png_chunk(b"IEND", &[]));
        png
    }

    #[test]
    fn compress_png_optimises_valid_png_and_clears_on_error() {
        let png = test_png(32, 32);
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_compress_png(
                png.as_ptr(),
                png.len() as i64,
                &mut out_ptr,
                &mut out_len,
                1,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert!(!out_ptr.is_null());
        assert!(out_len > 0 && (out_len as usize) < png.len());
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let optimized = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
        unsafe { jpdfium_rust_free(out_ptr) };
        assert_eq!(&optimized[..8], &png[..8]);

        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 11i64;
        let garbage = b"not a png";
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_compress_png(
                garbage.as_ptr(),
                garbage.len() as i64,
                &mut out_ptr,
                &mut out_len,
                1,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_GENERIC);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_compress_png(
                png.as_ptr(),
                png.len() as i64,
                std::ptr::null_mut(),
                &mut out_len,
                1,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }
}
