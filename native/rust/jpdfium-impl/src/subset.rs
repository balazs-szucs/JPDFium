//! Font subsetting via skera for PDF embedding and qpdf font stripping.

use read_fonts::collections::IntSet;
use read_fonts::types::{GlyphId, NameId, Tag};
use skera::{subset_font, Plan, SubsetFlags, DEFAULT_LAYOUT_FEATURES};

use crate::ffi::{
    checked_bytes, checked_slice, clear_out_pair, store_bytes, JPDFIUM_ERR_ALLOC,
    JPDFIUM_ERR_GENERIC, JPDFIUM_ERR_INVALID, JPDFIUM_ERR_NATIVE, JPDFIUM_OK,
};

fn subset_font_bytes(
    data: &[u8],
    glyphs: &[u32],
    unicodes: &[u32],
    flags: SubsetFlags,
) -> Option<Vec<u8>> {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        subset_font_bytes_inner(data, glyphs, unicodes, flags)
    }))
    .ok()
    .flatten()
}

fn subset_font_bytes_inner(
    data: &[u8],
    glyphs: &[u32],
    unicodes: &[u32],
    flags: SubsetFlags,
) -> Option<Vec<u8>> {
    let font = read_fonts::FontRef::from_index(data, 0).ok()?;
    let mut glyph_set = IntSet::<GlyphId>::empty();
    for &g in glyphs {
        glyph_set.insert(GlyphId::new(g));
    }
    let mut unicode_set = IntSet::<u32>::empty();
    for &u in unicodes {
        unicode_set.insert(u);
    }
    let mut features = IntSet::<Tag>::empty();
    features.extend_unsorted(DEFAULT_LAYOUT_FEATURES.iter().copied());
    // skera copies DSIG as a no-subset table, but subsetting changes the
    // glyph set and invalidates a signed program. HarfBuzz drops it by default.
    let mut drop_tables = IntSet::<Tag>::empty();
    drop_tables.insert(Tag::new(b"DSIG"));
    // Match hb-subset's default name retention: IDs 0-6 in the Windows
    // English record. Keeping every localized name (IntSet::all()) bloats
    // CJK font subsets by tens of KB with no PDF-embedding benefit.
    let mut name_ids = IntSet::<NameId>::empty();
    name_ids.insert_range(NameId::from(0)..=NameId::from(6));
    let mut name_languages = IntSet::<u16>::empty();
    name_languages.insert(0x0409);
    let plan = Plan::new(
        &glyph_set,
        &unicode_set,
        &font,
        flags,
        &drop_tables,
        &IntSet::<Tag>::all(),
        &features,
        &name_ids,
        &name_languages,
    );
    subset_font(&font, &plan).ok()
}

/// Publish a subset result, mapping missing/empty output to a native error.
///
/// # Safety
///
/// `out_ptr` and `out_len` must be valid non-null pointers for writes.
unsafe fn write_subset(subset: Option<Vec<u8>>, out_ptr: *mut *mut u8, out_len: *mut i64) -> i32 {
    let Some(bytes) = subset else {
        return JPDFIUM_ERR_NATIVE;
    };
    if bytes.is_empty() {
        return JPDFIUM_ERR_NATIVE;
    }
    // SAFETY: out_ptr and out_len were validated non-null by the wrapper.
    if unsafe { store_bytes(bytes, out_ptr, out_len) } {
        JPDFIUM_OK
    } else {
        JPDFIUM_ERR_ALLOC
    }
}

/// Subset a font to the given Unicode codepoints, keeping GIDs when requested.
///
/// # Safety
///
/// `font_data` and `codepoints` must be readable for their stated lengths;
/// `out_ptr` and `out_len` must be writable. On success `*out_ptr` points to
/// a malloc-backed allocation freed with `jpdfium_rust_free`.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_font_subset(
    font_data: *const u8,
    font_len: i64,
    codepoints: *const u32,
    count: i32,
    retain_gids: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the input/output pointer contract checked
        // inside `font_subset`.
        unsafe {
            font_subset(
                font_data,
                font_len,
                codepoints,
                count,
                retain_gids,
                out_ptr,
                out_len,
            )
        }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

/// Subsetting body for [`jpdfium_rust_font_subset`].
///
/// # Safety
///
/// Same contract as [`jpdfium_rust_font_subset`], with `out_ptr`/`out_len`
/// already validated non-null.
unsafe fn font_subset(
    font_data: *const u8,
    font_len: i64,
    codepoints: *const u32,
    count: i32,
    retain_gids: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    if font_data.is_null() || font_len <= 0 || codepoints.is_null() || count <= 0 {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: the caller guarantees both input buffers are readable for their
    // stated lengths; the helpers reject oversized lengths.
    let Some(data) = (unsafe { checked_bytes(font_data, font_len) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    // SAFETY: `codepoints` is non-null and readable for `count` entries.
    let Some(cps) = (unsafe { checked_slice(codepoints, count as usize) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    let mut flags = SubsetFlags::SUBSET_FLAGS_DEFAULT;
    if retain_gids != 0 {
        flags |= SubsetFlags::SUBSET_FLAGS_RETAIN_GIDS;
    }
    let subset = subset_font_bytes(data, &[], cps, flags);
    // SAFETY: out_ptr and out_len were validated non-null by the wrapper.
    unsafe { write_subset(subset, out_ptr, out_len) }
}

/// Subset a font to an explicit glyph set plus its Unicode mappings. Used by
/// the qpdf font stripper, which must keep GIDs and glyph names stable.
///
/// # Safety
///
/// The input arrays must be readable for their stated lengths; `out_ptr` and
/// `out_len` must be writable. On success `*out_ptr` points to a malloc-backed
/// allocation freed with `jpdfium_rust_free`.
#[no_mangle]
#[allow(clippy::too_many_arguments)]
pub unsafe extern "C" fn jpdfium_rust_font_subset_glyphs(
    font_data: *const u8,
    font_len: i64,
    glyphs: *const u32,
    glyph_count: i32,
    unicodes: *const u32,
    unicode_count: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    // SAFETY: the caller guarantees both out pointers are valid when non-null.
    if !unsafe { clear_out_pair(out_ptr, out_len) } {
        return JPDFIUM_ERR_INVALID;
    }

    // Contain a panic so it cannot unwind across the C ABI boundary.
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the input/output pointer contract checked
        // inside `font_subset_glyphs`.
        unsafe {
            font_subset_glyphs(
                font_data,
                font_len,
                glyphs,
                glyph_count,
                unicodes,
                unicode_count,
                out_ptr,
                out_len,
            )
        }
    }))
    .unwrap_or(JPDFIUM_ERR_GENERIC)
}

/// Subsetting body for [`jpdfium_rust_font_subset_glyphs`].
///
/// # Safety
///
/// Same contract as [`jpdfium_rust_font_subset_glyphs`], with
/// `out_ptr`/`out_len` already validated non-null.
#[allow(clippy::too_many_arguments)]
unsafe fn font_subset_glyphs(
    font_data: *const u8,
    font_len: i64,
    glyphs: *const u32,
    glyph_count: i32,
    unicodes: *const u32,
    unicode_count: i32,
    out_ptr: *mut *mut u8,
    out_len: *mut i64,
) -> i32 {
    if font_data.is_null()
        || font_len <= 0
        || glyphs.is_null()
        || glyph_count <= 0
        || (unicode_count > 0 && unicodes.is_null())
    {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: the caller guarantees both input buffers are readable for their
    // stated lengths; the helpers reject oversized lengths.
    let Some(data) = (unsafe { checked_bytes(font_data, font_len) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    // SAFETY: `glyphs` is non-null and readable for `glyph_count` entries.
    let Some(gids) = (unsafe { checked_slice(glyphs, glyph_count as usize) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    let ucs: &[u32] = if unicode_count > 0 {
        // SAFETY: `unicodes` is non-null and readable for `unicode_count`
        // entries when `unicode_count > 0`.
        let Some(ucs) = (unsafe { checked_slice(unicodes, unicode_count as usize) }) else {
            return JPDFIUM_ERR_INVALID;
        };
        ucs
    } else {
        &[]
    };
    let flags = SubsetFlags::SUBSET_FLAGS_RETAIN_GIDS
        | SubsetFlags::SUBSET_FLAGS_GLYPH_NAMES
        | SubsetFlags::SUBSET_FLAGS_NOTDEF_OUTLINE;
    let subset = subset_font_bytes(data, gids, ucs, flags);
    // SAFETY: out_ptr and out_len were validated non-null by the wrapper.
    unsafe { write_subset(subset, out_ptr, out_len) }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::ffi::jpdfium_rust_free;
    use std::ptr::NonNull;

    const DEJAVU_SERIF: &[u8] =
        include_bytes!("../../../../jpdfium/src/test/resources/fonts/DejaVuSerif.ttf");

    fn assert_sfnt(bytes: &[u8]) {
        assert!(!bytes.is_empty());
        assert!(read_fonts::FontRef::from_index(bytes, 0).is_ok());
    }

    #[test]
    fn font_subset_rejects_bad_input_and_clears_outputs() {
        let codes = [0x41u32];
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 13i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_font_subset(
                std::ptr::null(),
                0,
                codes.as_ptr(),
                codes.len() as i32,
                0,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        let garbage = b"not a font";
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 5i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_font_subset(
                garbage.as_ptr(),
                garbage.len() as i64,
                codes.as_ptr(),
                codes.len() as i32,
                0,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_NATIVE);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_font_subset(
                DEJAVU_SERIF.as_ptr(),
                DEJAVU_SERIF.len() as i64,
                codes.as_ptr(),
                codes.len() as i32,
                0,
                std::ptr::null_mut(),
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
    }

    #[test]
    fn font_subset_round_trips_a_real_font() {
        let codes = [0x41u32, 0x42, 0x69];
        for retain_gids in [0, 1] {
            let mut out_ptr: *mut u8 = std::ptr::null_mut();
            let mut out_len = 0i64;
            // SAFETY: the test passes valid local buffers and pointers for the call.
            let rc = unsafe {
                jpdfium_rust_font_subset(
                    DEJAVU_SERIF.as_ptr(),
                    DEJAVU_SERIF.len() as i64,
                    codes.as_ptr(),
                    codes.len() as i32,
                    retain_gids,
                    &mut out_ptr,
                    &mut out_len,
                )
            };
            assert_eq!(rc, JPDFIUM_OK);
            assert!(!out_ptr.is_null());
            assert!(out_len > 0);
            // SAFETY: the test passes valid local buffers and pointers for the call.
            let bytes = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
            unsafe { jpdfium_rust_free(out_ptr) };
            assert_sfnt(&bytes);
        }
    }

    #[test]
    fn font_subset_glyphs_rejects_bad_input_and_round_trips() {
        let glyphs = [1u32, 2];
        let unicodes = [0x41u32, 0x42];
        let mut out_ptr = NonNull::<u8>::dangling().as_ptr();
        let mut out_len = 9i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_font_subset_glyphs(
                DEJAVU_SERIF.as_ptr(),
                DEJAVU_SERIF.len() as i64,
                glyphs.as_ptr(),
                glyphs.len() as i32,
                std::ptr::null(),
                1,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_ERR_INVALID);
        assert!(out_ptr.is_null());
        assert_eq!(out_len, 0);

        let mut out_ptr: *mut u8 = std::ptr::null_mut();
        let mut out_len = 0i64;
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let rc = unsafe {
            jpdfium_rust_font_subset_glyphs(
                DEJAVU_SERIF.as_ptr(),
                DEJAVU_SERIF.len() as i64,
                glyphs.as_ptr(),
                glyphs.len() as i32,
                unicodes.as_ptr(),
                unicodes.len() as i32,
                &mut out_ptr,
                &mut out_len,
            )
        };
        assert_eq!(rc, JPDFIUM_OK);
        assert!(!out_ptr.is_null());
        assert!(out_len > 0);
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let bytes = unsafe { std::slice::from_raw_parts(out_ptr, out_len as usize) }.to_vec();
        unsafe { jpdfium_rust_free(out_ptr) };
        assert_sfnt(&bytes);
    }
}
