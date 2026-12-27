//! Tolerant PDF XRef rebuild / repair.

use lopdf::Document;
use std::io::Cursor;

use crate::ffi::{
    checked_bytes, clear_out_pair, store_bytes, JPDFIUM_REPAIR_FAILED, JPDFIUM_REPAIR_FIXED,
};

fn repair_lopdf_impl(input: &[u8]) -> Result<Vec<u8>, Box<dyn std::error::Error>> {
    // lopdf's tolerant XRef parser handles many corruptions.
    // Immediately saving rebuilds the XRef table correctly from object offsets.
    let mut doc = Document::load_from(Cursor::new(input))?;
    // See compress_pdf_impl: never save an empty shell whose trailer
    // references missing objects and report it as a successful repair.
    doc.catalog()?;
    let mut output = Vec::new();
    output
        .try_reserve(input.len())
        .map_err(|e| format!("output allocation failed: {e}"))?;
    doc.save_to(&mut Cursor::new(&mut output))?;
    Ok(output)
}

/// Repair a PDF using lopdf's tolerant XRef parser.
///
/// lopdf's parser tolerates broken cross-reference tables and can often load
/// PDFs that PDFium and qpdf reject. Saving immediately after loading rebuilds
/// the XRef table from scratch, producing a structurally valid PDF.
///
/// # Safety
/// `input` must point to `input_len` valid bytes. When non-null, `out_ptr` and
/// `out_len` must be valid writable pointers.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_repair_lopdf(
    input: *const u8,
    input_len: i64,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_REPAIR_FAILED;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller guarantees `input` is readable for `input_len`
        // bytes; the helper rejects null, non-positive, and oversized lengths.
        let Some(input_slice) = (unsafe { checked_bytes(input, input_len) }) else {
            return JPDFIUM_REPAIR_FAILED;
        };

        match repair_lopdf_impl(input_slice) {
            Ok(bytes) => {
                // SAFETY: out_ptr and out_len were validated and cleared above.
                if unsafe { store_bytes(bytes, out_ptr, out_len) } {
                    JPDFIUM_REPAIR_FIXED
                } else {
                    JPDFIUM_REPAIR_FAILED
                }
            }
            Err(_) => JPDFIUM_REPAIR_FAILED,
        }
    }))
    .unwrap_or(JPDFIUM_REPAIR_FAILED)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ffi::jpdfium_rust_free;
    use crate::test_support::minimal_pdf;
    use std::ptr::NonNull;

    #[test]
    fn repair_lopdf_handles_bad_input_and_clears_outputs() {
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 17i64;
        let rc =
            // SAFETY: the test passes valid local buffers and pointers for the call.
            unsafe { jpdfium_rust_repair_lopdf(std::ptr::null(), 0, &mut out_ptr, &mut out_len) };
        assert_eq!(rc, JPDFIUM_REPAIR_FAILED);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        let garbage = b"broken";
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 9i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_repair_lopdf(
                garbage.as_ptr(),
                garbage.len() as i64,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_REPAIR_FAILED);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_repair_lopdf(
                garbage.as_ptr(),
                garbage.len() as i64,
                std::ptr::null_mut(),
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_REPAIR_FAILED);
    }

    #[test]
    fn repair_lopdf_rewrites_a_valid_pdf() {
        let pdf = minimal_pdf();
        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_repair_lopdf(pdf.as_ptr(), pdf.len() as i64, &mut out_ptr, &mut out_len)
        };
        assert_eq!(rc, JPDFIUM_REPAIR_FIXED);
        assert!(!out_ptr.is_null());
        assert!(out_len > 0);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let repaired = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
        unsafe { jpdfium_rust_free(out_ptr) };
        assert!(Document::load_from(Cursor::new(&repaired)).is_ok());
    }
}
