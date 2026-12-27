//! Shared C ABI helpers and the trivial exported entry points.

use std::os::raw::c_char;

// Return codes matching jpdfium.h / jpdfium_rust.h.
pub(crate) const JPDFIUM_OK: i32 = 0;
pub(crate) const JPDFIUM_ERR_INVALID: i32 = -1;
pub(crate) const JPDFIUM_ERR_GENERIC: i32 = -1;
/// Native output allocation failed (matches jpdfium.h JPDFIUM_ERR_ALLOC).
pub(crate) const JPDFIUM_ERR_ALLOC: i32 = -12;
/// Native text/font operation failed (matches jpdfium.h JPDFIUM_ERR_NATIVE).
pub(crate) const JPDFIUM_ERR_NATIVE: i32 = -99;
pub(crate) const JPDFIUM_REPAIR_FIXED: i32 = 1;
pub(crate) const JPDFIUM_REPAIR_FAILED: i32 = -1;

/// Validate and clear the standard `(out_ptr, out_len)` output pair.
///
/// Returns `false` when either pointer is null (without writing through the
/// other one); otherwise resets the pair to `(null, 0)` so every early error
/// path leaves a safe result.
///
/// # Safety
///
/// When non-null, `out_ptr` and `out_len` must be valid pointers for writes.
pub(crate) unsafe fn clear_out_pair(out_ptr: *mut *mut u8, out_len: *mut i64) -> bool {
    if out_ptr.is_null() || out_len.is_null() {
        return false;
    }
    // SAFETY: both pointers were checked non-null and the caller guarantees
    // they are valid for writes.
    unsafe {
        *out_ptr = std::ptr::null_mut();
        *out_len = 0;
    }
    true
}

/// Borrow `len` bytes from a raw input pointer after validating that the
/// length is positive and the resulting slice fits (`<= isize::MAX` bytes).
///
/// # Safety
///
/// When non-null, `ptr` must be valid for reads of `len` bytes for `'a`.
pub(crate) unsafe fn checked_bytes<'a>(ptr: *const u8, len: i64) -> Option<&'a [u8]> {
    if ptr.is_null() || len <= 0 {
        return None;
    }
    let len = usize::try_from(len).ok()?;
    // SAFETY: forwarded caller guarantee; `checked_slice` validates `len`.
    unsafe { checked_slice(ptr, len) }
}

/// Borrow `len` elements from a raw input pointer after validating that the
/// allocation size fits in a Rust slice (`<= isize::MAX` bytes).
///
/// # Safety
///
/// When non-null, `ptr` must be valid for reads of `len` elements of `T` for
/// `'a`.
pub(crate) unsafe fn checked_slice<'a, T>(ptr: *const T, len: usize) -> Option<&'a [T]> {
    if ptr.is_null() {
        return None;
    }
    let bytes = len.checked_mul(std::mem::size_of::<T>())?;
    if bytes > isize::MAX as usize {
        return None;
    }
    // SAFETY: the pointer is non-null and the checked byte length is a valid
    // slice size; the caller guarantees the memory is valid for `len` items.
    Some(unsafe { std::slice::from_raw_parts(ptr, len) })
}

/// Mutable counterpart to [`checked_slice`].
///
/// # Safety
///
/// When non-null, `ptr` must be valid for writes of `len` elements of `T` for
/// `'a` and must not alias any other live reference.
pub(crate) unsafe fn checked_slice_mut<'a, T>(ptr: *mut T, len: usize) -> Option<&'a mut [T]> {
    if ptr.is_null() {
        return None;
    }
    let bytes = len.checked_mul(std::mem::size_of::<T>())?;
    if bytes > isize::MAX as usize {
        return None;
    }
    // SAFETY: the pointer is non-null and the checked byte length is a valid
    // slice size; the caller guarantees exclusive access for `len` items.
    Some(unsafe { std::slice::from_raw_parts_mut(ptr, len) })
}

/// Allocate a buffer with libc::malloc and copy `data` into it.
/// Returns null if malloc fails or data is empty.
///
/// # Safety
///
/// `data` is a valid slice; the returned pointer is owned by the caller and
/// must be released with libc::free / jpdfium_rust_free.
pub(crate) unsafe fn malloc_copy(data: &[u8]) -> *mut u8 {
    if data.is_empty() {
        return std::ptr::null_mut();
    }
    // SAFETY: libc::malloc accepts any positive size.
    let ptr = unsafe { libc::malloc(data.len()) } as *mut u8;
    if ptr.is_null() {
        return std::ptr::null_mut();
    }
    // SAFETY: malloc returned a buffer of `data.len()` bytes and the source
    // slice is readable for the same length, so they cannot overlap.
    unsafe {
        std::ptr::copy_nonoverlapping(data.as_ptr(), ptr, data.len());
    }
    ptr
}

/// Transfer ownership of a `Vec<u8>` to a C caller.
///
/// On Unix Rust's global allocator is libc malloc, so the caller can free the
/// buffer with `libc::free` / `jpdfium_rust_free` without an extra copy. On
/// Windows the Vec lives on std's allocator, so copy to a libc allocation.
/// Returns `None` when the buffer is empty or allocation fails.
pub(crate) fn vec_to_c_buf(bytes: Vec<u8>) -> Option<(*mut u8, i64)> {
    if bytes.is_empty() {
        return None;
    }
    #[cfg(not(windows))]
    {
        let mut bytes = bytes;
        let len = i64::try_from(bytes.len()).ok()?;
        let ptr = bytes.as_mut_ptr();
        std::mem::forget(bytes);
        Some((ptr, len))
    }
    #[cfg(windows)]
    {
        let len = i64::try_from(bytes.len()).ok()?;
        // SAFETY: `malloc_copy` copies the non-empty slice into a libc
        // allocation owned by the C caller.
        let ptr = unsafe { malloc_copy(&bytes) };
        if ptr.is_null() {
            return None;
        }
        Some((ptr, len))
    }
}

/// Publish a non-empty byte buffer through the standard out pair.
/// Returns `false` when the buffer is empty or allocation fails.
///
/// # Safety
///
/// `out_ptr` and `out_len` must be valid non-null pointers for writes.
pub(crate) unsafe fn store_bytes(bytes: Vec<u8>, out_ptr: *mut *mut u8, out_len: *mut i64) -> bool {
    match vec_to_c_buf(bytes) {
        Some((ptr, len)) => {
            // SAFETY: the caller guarantees both out pointers are valid for
            // writes and `ptr` is a live malloc-backed allocation.
            unsafe {
                *out_ptr = ptr;
                *out_len = len;
            }
            true
        }
        None => false,
    }
}

/// Copy `s` into a libc allocation with a trailing NUL.
pub(crate) fn malloc_cstring(s: &str) -> *mut c_char {
    let len = s.len();
    // SAFETY: libc::malloc accepts any positive size.
    let raw = unsafe { libc::malloc(len + 1) } as *mut u8;
    if raw.is_null() {
        return std::ptr::null_mut();
    }
    // SAFETY: malloc returned `len + 1` writable bytes; the source and
    // destination do not overlap and the trailing NUL is inside the allocation.
    unsafe {
        std::ptr::copy_nonoverlapping(s.as_ptr(), raw, len);
        *raw.add(len) = 0;
    }
    raw as *mut c_char
}

/// Whether the Rust-backed implementation answered (always 1 for this crate).
#[no_mangle]
pub extern "C" fn jpdfium_has_rust() -> i32 {
    1
}

/// Free a buffer previously allocated by any jpdfium_rust_* function.
///
/// Safe to call with a null pointer (no-op).
///
/// # Safety
///
/// `ptr` must be null or a pointer returned by a jpdfium_rust_* function.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_free(ptr: *mut u8) {
    if !ptr.is_null() {
        // SAFETY: non-null pointers returned by this crate's exports are
        // malloc-backed; the caller transfers ownership back here.
        unsafe {
            libc::free(ptr as *mut libc::c_void);
        }
    }
}
