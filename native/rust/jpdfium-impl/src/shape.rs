//! Harfrust text shaping, cluster mapping, and per-font shaping sessions.

use std::cell::RefCell;
use std::ffi::{c_void, CStr};
use std::fmt::Write as _;
use std::mem::ManuallyDrop;
use std::os::raw::c_char;
use std::slice;

use harfrust::{
    Buffer as HarfBuffer, Font as HarfFont, Language, ShapeOptions, ShapePlan,
    ShaperFont as HarfShaperFont,
};
use read_fonts::TableProvider;

use crate::ffi::{
    checked_bytes, checked_slice, checked_slice_mut, malloc_cstring, JPDFIUM_ERR_ALLOC,
    JPDFIUM_ERR_INVALID, JPDFIUM_ERR_NATIVE, JPDFIUM_OK,
};

/// Glyph-count above which a thread-local shaping buffer is dropped
/// instead of retained: one huge run must not pin its allocations for
/// the thread's lifetime. Ordinary runs keep reusing the buffer.
const MAX_RETAINED_SHAPED_GLYPHS: usize = 8192;

thread_local! {
    /// Reused shaping buffer. `Buffer::clear` keeps the glyph and position
    /// vectors' capacity, so repeated runs do not reallocate them. Borrowed
    /// with `try_borrow_mut`: a re-entrant shape on this thread fails with
    /// an error code instead of panicking across the C ABI.
    static SHAPE_BUFFER: RefCell<HarfBuffer> = RefCell::new(HarfBuffer::new());
}

/// Parse a font once and reject faces with no glyphs (malformed/empty maxp).
fn validated_font(data: &'static [u8]) -> Option<HarfFont> {
    let font = HarfFont::new(data, 0)?;
    let glyphs = read_fonts::FontRef::from_index(data, 0)
        .ok()?
        .maxp()
        .ok()?
        .num_glyphs();
    if glyphs == 0 {
        return None;
    }
    Some(font)
}

fn reset_large_buffer(buffer: &mut HarfBuffer) {
    if buffer.glyph_infos().len() > MAX_RETAINED_SHAPED_GLYPHS {
        *buffer = HarfBuffer::new();
    }
}

/// Run `f` with exclusive access to the thread-local shaping buffer,
/// containing a re-entrant borrow and releasing oversized retained buffers.
fn with_shape_buffer<R>(f: impl FnOnce(&mut HarfBuffer) -> Result<R, i32>) -> Result<R, i32> {
    SHAPE_BUFFER.with(|cell| {
        let Ok(mut buffer) = cell.try_borrow_mut() else {
            return Err(JPDFIUM_ERR_NATIVE);
        };
        let result = f(&mut buffer);
        reset_large_buffer(&mut buffer);
        result
    })
}

/// Configure the buffer for a UTF-32 cluster run with LTR direction and
/// monotone-grapheme clusters. Shared by the stateless and session paths.
fn prepare_cluster_buffer(buffer: &mut HarfBuffer, cps: &[u32]) {
    buffer.clear();
    buffer.set_direction(harfrust::Direction::LeftToRight);
    buffer.set_cluster_level(harfrust::ClusterLevel::MonotoneGraphemes);
    buffer.push_codepoints(cps);
}

/// Match HarfBuzz's process-locale default instead of leaving the language
/// unset. harfrust's guess_segment_properties currently has a language TODO,
/// so a TRK-specific locl substitution would otherwise pick the default branch.
fn language_from_locale_values(
    lc_all: Option<&str>,
    lc_ctype: Option<&str>,
    lang: Option<&str>,
) -> Option<Language> {
    for value in [lc_all, lc_ctype, lang].into_iter().flatten() {
        let tag = value.split(['.', '@']).next().unwrap_or("");
        if tag.is_empty() {
            continue;
        }
        // An explicit C/POSIX override means "no language systems"; do not
        // fall through to a later locale variable, matching HarfBuzz.
        if tag == "C" || tag == "POSIX" {
            return None;
        }
        if let Some(language) = Language::new(tag.replace('_', "-")) {
            return Some(language);
        }
    }
    None
}

fn shaping_language() -> Option<Language> {
    static CACHED_LANG: std::sync::OnceLock<Option<Language>> = std::sync::OnceLock::new();
    CACHED_LANG
        .get_or_init(|| {
            let lc_all = std::env::var("LC_ALL").ok();
            let lc_ctype = std::env::var("LC_CTYPE").ok();
            let lang = std::env::var("LANG").ok();
            language_from_locale_values(lc_all.as_deref(), lc_ctype.as_deref(), lang.as_deref())
        })
        .clone()
}

/// Reject a shape result that failed or silently dropped glyphs because the
/// buffer ran out of room. `harfrust::shape` returns `Ok` for the latter and
/// only reports it through [`HarfBuffer::allocation_successful`].
fn checked_shape(result: Result<(), harfrust::ShapeError>, buffer: &HarfBuffer) -> Result<(), i32> {
    if result.is_err() || !buffer.allocation_successful() {
        return Err(JPDFIUM_ERR_NATIVE);
    }
    Ok(())
}

/// Shape one UTF-8 run with harfrust using the thread-local scratch buffer.
///
/// # Safety
///
/// `font_data` must point to `font_len` readable bytes and `utf8_text` must be
/// a NUL-terminated string, both valid for the duration of the call.
unsafe fn with_shaped_utf8<R>(
    font_data: *const u8,
    font_len: i64,
    utf8_text: *const c_char,
    font_size: f32,
    use_buffer: impl FnOnce(&HarfBuffer) -> R,
) -> Result<R, i32> {
    if font_data.is_null() || font_len <= 0 || utf8_text.is_null() || !font_size.is_finite() {
        return Err(JPDFIUM_ERR_INVALID);
    }
    let scaled = font_size as f64 * 64.0;
    if font_size <= 0.0 || scaled > i32::MAX as f64 {
        return Err(JPDFIUM_ERR_INVALID);
    }

    // SAFETY: the caller guarantees `font_data` is readable for `font_len`
    // bytes for this call. The font object is dropped before returning, so
    // erasing the slice lifetime here never exposes the bytes past the call.
    let Some(data): Option<&'static [u8]> = (unsafe { checked_bytes(font_data, font_len) }) else {
        return Err(JPDFIUM_ERR_INVALID);
    };
    let Some(font) = validated_font(data) else {
        return Err(JPDFIUM_ERR_INVALID);
    };
    let mut shaper = HarfShaperFont::new(&font);
    shaper.set_scale(scaled as i32);

    // SAFETY: the caller guarantees `utf8_text` is NUL-terminated.
    let text = unsafe { CStr::from_ptr(utf8_text) }.to_bytes();
    let text = String::from_utf8_lossy(text);
    with_shape_buffer(|buffer| {
        buffer.clear();
        buffer.push_str(text.as_ref());
        buffer.set_language(shaping_language());
        buffer.guess_segment_properties();
        let shape_result = harfrust::shape(&shaper, buffer, ShapeOptions::default());
        checked_shape(shape_result, buffer)?;
        Ok(use_buffer(buffer))
    })
}

/// Shape a UTF-8 run and return the JSON glyph array consumed by the bridge.
/// One buffer is one run; mixed direction or script must be split by the
/// caller.
///
/// # Safety
///
/// The pointers must satisfy the `with_shaped_utf8` pointer contract.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_text_shape(
    font_data: *const u8,
    font_len: i64,
    utf8_text: *const c_char,
    font_size: f32,
) -> *mut c_char {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the pointer contract checked inside
        // `with_shaped_utf8`.
        match unsafe {
            with_shaped_utf8(font_data, font_len, utf8_text, font_size, |buffer| {
                let infos = buffer.glyph_infos();
                let positions = buffer.glyph_positions();
                // One preallocated string avoids a temporary allocation per
                // glyph; this was ~15-20% of the Latin shaping call.
                let mut json = String::with_capacity(infos.len() * 64 + 2);
                json.push('[');
                for (i, (info, pos)) in infos.iter().zip(positions).enumerate() {
                    if i > 0 {
                        json.push(',');
                    }
                    let _ = write!(
                        json,
                        "{{\"g\":{},\"ax\":{},\"ay\":{},\"dx\":{},\"dy\":{},\"cluster\":{}}}",
                        info.glyph_id,
                        pos.x_advance,
                        pos.y_advance,
                        pos.x_offset,
                        pos.y_offset,
                        info.cluster
                    );
                }
                json.push(']');
                malloc_cstring(&json)
            })
        } {
            Ok(ptr) => ptr,
            Err(_) => std::ptr::null_mut(),
        }
    }));
    result.unwrap_or(std::ptr::null_mut())
}

/// One glyph in the packed ABI. The layout matches `jpdfium_shaped_glyph` in
/// `jpdfium_rust.h`; advances and offsets are 26.6 fixed point.
#[repr(C)]
pub struct JpdfiumShapedGlyph {
    pub glyph: i32,
    pub cluster: i32,
    pub ax: i32,
    pub ay: i32,
    pub dx: i32,
    pub dy: i32,
}

/// Packed variant of [`jpdfium_rust_text_shape`]. `*out` receives a libc
/// allocation freed with `jpdfium_rust_free`; `*count` receives the glyph
/// count. Both are cleared on entry, so error paths leave a safe result.
///
/// # Safety
///
/// The font/text pointers must satisfy the `with_shaped_utf8` pointer
/// contract; `out` and `count` must be writable.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_text_shape_packed(
    font_data: *const u8,
    font_len: i64,
    utf8_text: *const c_char,
    font_size: f32,
    out: *mut *mut JpdfiumShapedGlyph,
    count: *mut i32,
) -> i32 {
    if out.is_null() || count.is_null() {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: both pointers were checked non-null and the caller guarantees
    // they are valid for writes.
    unsafe {
        *out = std::ptr::null_mut();
        *count = 0;
    }

    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the pointer contract checked inside
        // `with_shaped_utf8`; `out` and `count` were validated non-null above.
        match unsafe {
            with_shaped_utf8(font_data, font_len, utf8_text, font_size, |buffer| {
                pack_shaped_glyphs(buffer, out, count)
            })
        } {
            Ok(code) => code,
            Err(code) => code,
        }
    }));
    result.unwrap_or(JPDFIUM_ERR_INVALID)
}

/// Copy a shaped buffer into a libc allocation for the packed FFI.
///
/// # Safety
///
/// `out` and `count` must be writable for one pointer/int respectively.
unsafe fn pack_shaped_glyphs(
    buffer: &HarfBuffer,
    out: *mut *mut JpdfiumShapedGlyph,
    count: *mut i32,
) -> i32 {
    let infos = buffer.glyph_infos();
    let positions = buffer.glyph_positions();
    let Ok(glyph_count) = i32::try_from(infos.len()) else {
        return JPDFIUM_ERR_INVALID;
    };
    if glyph_count == 0 {
        return JPDFIUM_OK;
    }
    let Some(bytes) = (glyph_count as usize).checked_mul(std::mem::size_of::<JpdfiumShapedGlyph>())
    else {
        return JPDFIUM_ERR_ALLOC;
    };
    // SAFETY: malloc returns uninitialized storage for `glyph_count` records.
    // Every record is written before the pointer is exposed.
    let ptr = unsafe { libc::malloc(bytes) } as *mut JpdfiumShapedGlyph;
    if ptr.is_null() {
        return JPDFIUM_ERR_ALLOC;
    }
    for (i, (info, pos)) in infos.iter().zip(positions).enumerate() {
        // SAFETY: `i` is within the allocation of `glyph_count` records.
        unsafe {
            ptr.add(i).write(JpdfiumShapedGlyph {
                glyph: info.glyph_id as i32,
                cluster: info.cluster as i32,
                ax: pos.x_advance,
                ay: pos.y_advance,
                dx: pos.x_offset,
                dy: pos.y_offset,
            });
        }
    }
    // SAFETY: `out` and `count` are valid writable pointers per the contract.
    unsafe {
        *out = ptr;
        *count = glyph_count;
    }
    JPDFIUM_OK
}

/// Shape a run of UTF-32 code points with LTR direction and monotone-grapheme
/// clusters, then fill `out[p]` with the first codepoint of the cluster that
/// contains position `p`. Returns the number of positions, or a negative error.
///
/// # Safety
///
/// `font_data` and `codepoints` must be readable for their stated lengths and
/// `out` must be writable for `cap` entries.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_shape_clusters(
    font_data: *const u8,
    font_len: i64,
    codepoints: *const u32,
    count: i32,
    out: *mut i32,
    cap: i32,
) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the input/output pointer contract checked
        // again inside `shape_clusters`.
        unsafe { shape_clusters(font_data, font_len, codepoints, count, out, cap) }
    }))
    .unwrap_or(JPDFIUM_ERR_INVALID)
}

/// Stateless cluster-mapping body for [`jpdfium_rust_shape_clusters`].
///
/// # Safety
///
/// Same contract as [`jpdfium_rust_shape_clusters`].
unsafe fn shape_clusters(
    font_data: *const u8,
    font_len: i64,
    codepoints: *const u32,
    count: i32,
    out: *mut i32,
    cap: i32,
) -> i32 {
    if font_data.is_null()
        || font_len <= 0
        || codepoints.is_null()
        || count <= 0
        || out.is_null()
        || cap < count
    {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: the caller guarantees both input buffers are readable for their
    // stated lengths for this call. The font object is dropped before
    // returning, so erasing the slice lifetime never outlives the call.
    let Some(data): Option<&'static [u8]> = (unsafe { checked_bytes(font_data, font_len) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    // SAFETY: `codepoints` is non-null and readable for `count` entries.
    let Some(cps) = (unsafe { checked_slice(codepoints, count as usize) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    let Some(font) = validated_font(data) else {
        return JPDFIUM_ERR_INVALID;
    };
    let shaper = HarfShaperFont::new(&font);

    let result = with_shape_buffer(|buffer| {
        prepare_cluster_buffer(buffer, cps);
        buffer.set_language(shaping_language());
        let shape_result = harfrust::shape(&shaper, buffer, ShapeOptions::default());
        checked_shape(shape_result, buffer)?;
        // SAFETY: `out` is non-null and `cap >= count`; the helper validates
        // the slice size before creating the writable slice.
        let Some(slots) = (unsafe { checked_slice_mut(out, count as usize) }) else {
            return Err(JPDFIUM_ERR_INVALID);
        };
        fill_cluster_starts(cps.len(), buffer.glyph_infos(), slots);
        Ok(count)
    });
    match result {
        Ok(count) => count,
        Err(code) => code,
    }
}

/// Reset `slots` to identity and then extend each glyph's cluster over the
/// codepoint positions it covers. Shared by the stateless and session paths.
fn fill_cluster_starts(cps_len: usize, infos: &[harfrust::GlyphInfo], slots: &mut [i32]) {
    for (i, slot) in slots.iter_mut().enumerate() {
        *slot = i as i32;
    }
    for (g, info) in infos.iter().enumerate() {
        let cluster = info.cluster as usize;
        let next = if let Some(next) = infos.get(g + 1) {
            next.cluster as usize
        } else {
            cps_len
        };
        if cluster >= cps_len {
            continue;
        }
        for slot in slots.iter_mut().take(next.min(cps_len)).skip(cluster) {
            *slot = cluster as i32;
        }
    }
}

/// Cached shaping state for one font.
///
/// `ShapePlan` and `ShaperFont` borrow the boxed font, so they are dropped
/// before it. The session borrows the caller's font bytes; see
/// [`jpdfium_rust_shape_session_create`].
struct ShapeSession {
    buffer: ManuallyDrop<HarfBuffer>,
    plan: ManuallyDrop<ShapePlan>,
    shaper: ManuallyDrop<HarfShaperFont<'static, 'static>>,
    font: ManuallyDrop<Box<HarfFont>>,
}

impl Drop for ShapeSession {
    fn drop(&mut self) {
        // SAFETY: every field is initialized by `create`. The buffer is
        // independent; plan and shaper borrow the font and must drop first.
        unsafe {
            ManuallyDrop::drop(&mut self.buffer);
            ManuallyDrop::drop(&mut self.plan);
            ManuallyDrop::drop(&mut self.shaper);
            ManuallyDrop::drop(&mut self.font);
        }
    }
}

/// Parse a font once and cache its LTR shaping plan. Returns null for an
/// unparseable or empty-glyph font. Destroy with
/// [`jpdfium_rust_shape_session_destroy`].
///
/// # Safety
///
/// `font_data` must point to `font_len` readable bytes that stay alive and
/// unchanged until the returned session is destroyed.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_shape_session_create(
    font_data: *const u8,
    font_len: i64,
) -> *mut c_void {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the font pointer contract checked again
        // inside `shape_session_create`.
        unsafe { shape_session_create(font_data, font_len) }
    }));
    result.unwrap_or(std::ptr::null_mut())
}

/// Session-construction body for [`jpdfium_rust_shape_session_create`].
///
/// # Safety
///
/// Same contract as [`jpdfium_rust_shape_session_create`].
unsafe fn shape_session_create(font_data: *const u8, font_len: i64) -> *mut c_void {
    if font_data.is_null() || font_len <= 0 {
        return std::ptr::null_mut();
    }
    let Some(len) = usize::try_from(font_len).ok() else {
        return std::ptr::null_mut();
    };
    if len > isize::MAX as usize {
        return std::ptr::null_mut();
    }
    // SAFETY: the caller guarantees the bytes stay alive and unchanged for
    // the lifetime of the session, and `len` is a valid slice size.
    let data: &'static [u8] = unsafe { slice::from_raw_parts(font_data, len) };
    let Some(font) = validated_font(data) else {
        return std::ptr::null_mut();
    };
    let font = Box::new(font);
    // SAFETY: `font` is boxed, so the reference targets an allocation that
    // stays fixed until the session is destroyed.
    let font_ref: &'static HarfFont = unsafe { &*(font.as_ref() as *const HarfFont) };
    let shaper = HarfShaperFont::new(font_ref);
    let language = shaping_language();
    let plan = ShapePlan::new(
        font_ref,
        harfrust::Direction::LeftToRight,
        None,
        language.as_ref(),
        &[],
    );
    let session = Box::new(ShapeSession {
        buffer: ManuallyDrop::new(HarfBuffer::new()),
        plan: ManuallyDrop::new(plan),
        shaper: ManuallyDrop::new(shaper),
        font: ManuallyDrop::new(font),
    });
    Box::into_raw(session) as *mut c_void
}

/// Shape codepoints through a cached session. Same LTR/monotone-grapheme
/// contract and output as [`jpdfium_rust_shape_clusters`].
///
/// # Safety
///
/// `session` must be a live pointer from [`jpdfium_rust_shape_session_create`];
/// `codepoints` must be readable for `count` entries and `out` writable for
/// `count` entries.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_shape_session_clusters(
    session: *mut c_void,
    codepoints: *const u32,
    count: i32,
    out: *mut i32,
    cap: i32,
) -> i32 {
    std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller upholds the session and pointer contract checked
        // again inside `shape_session_clusters`.
        unsafe { shape_session_clusters(session, codepoints, count, out, cap) }
    }))
    .unwrap_or(JPDFIUM_ERR_INVALID)
}

/// Session cluster-mapping body for [`jpdfium_rust_shape_session_clusters`].
///
/// # Safety
///
/// Same contract as [`jpdfium_rust_shape_session_clusters`].
unsafe fn shape_session_clusters(
    session: *mut c_void,
    codepoints: *const u32,
    count: i32,
    out: *mut i32,
    cap: i32,
) -> i32 {
    if session.is_null() || codepoints.is_null() || count <= 0 || out.is_null() || cap < count {
        return JPDFIUM_ERR_INVALID;
    }
    // SAFETY: the caller passes a live session created by this module.
    let session = unsafe { &mut *(session as *mut ShapeSession) };
    // SAFETY: `codepoints` is readable for `count` entries per the caller.
    let Some(cps) = (unsafe { checked_slice(codepoints, count as usize) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    prepare_cluster_buffer(&mut session.buffer, cps);
    let shape_result = harfrust::shape(
        &session.shaper,
        &mut session.buffer,
        ShapeOptions::new().plan(Some(&session.plan)),
    );
    if checked_shape(shape_result, &session.buffer).is_err() {
        return JPDFIUM_ERR_NATIVE;
    }
    // SAFETY: `out` is non-null and `cap >= count`; the helper validates the
    // slice size before creating the writable slice.
    let Some(slots) = (unsafe { checked_slice_mut(out, count as usize) }) else {
        return JPDFIUM_ERR_INVALID;
    };
    fill_cluster_starts(cps.len(), session.buffer.glyph_infos(), slots);
    count
}

/// Destroy a session and release its plan, shaper, font and buffer.
///
/// # Safety
///
/// `session` must be null or a live pointer returned by
/// [`jpdfium_rust_shape_session_create`] that has not already been destroyed.
#[no_mangle]
pub unsafe extern "C" fn jpdfium_rust_shape_session_destroy(session: *mut c_void) {
    if session.is_null() {
        return;
    }
    // Contain a panic so it cannot unwind across the C ABI boundary.
    let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        // SAFETY: the caller transfers ownership of the session back to Rust.
        drop(unsafe { Box::from_raw(session as *mut ShapeSession) });
    }));
}

#[cfg(test)]
mod language_tests {
    use super::language_from_locale_values;

    #[test]
    fn explicit_c_locale_does_not_fall_through() {
        assert!(language_from_locale_values(Some("C"), Some("tr_TR.UTF-8"), None).is_none());
        assert!(language_from_locale_values(Some("POSIX"), Some("tr_TR.UTF-8"), None).is_none());
    }

    #[test]
    fn turkish_locale_is_preserved() {
        let language = language_from_locale_values(Some("tr_TR.UTF-8"), None, None)
            .expect("Turkish locale should be accepted");
        assert_eq!("tr-tr", language.as_str());
    }
}

#[cfg(test)]
mod shaping_tests {
    use super::{
        checked_shape, jpdfium_rust_shape_session_create, jpdfium_rust_shape_session_destroy,
        JPDFIUM_ERR_NATIVE,
    };
    use harfrust::{Buffer as HarfBuffer, ShapeError};

    #[test]
    fn failed_shape_or_allocation_is_not_success() {
        assert_eq!(checked_shape(Ok(()), &HarfBuffer::new()), Ok(()));
        assert_eq!(
            checked_shape(Err(ShapeError::DirectionUnset), &HarfBuffer::new()),
            Err(JPDFIUM_ERR_NATIVE)
        );

        // Reserving past the default maximum length fails without allocating,
        // leaving the same `allocation_successful() == false` state that a
        // GSUB expansion overrun produces after `shape` returns `Ok`.
        let mut buffer = HarfBuffer::new();
        assert!(!buffer.reserve(usize::MAX));
        assert_eq!(
            checked_shape(Ok(()), &buffer),
            Err(JPDFIUM_ERR_NATIVE),
            "partial glyph output must not be published"
        );
    }

    #[test]
    fn shape_session_create_rejects_invalid_font() {
        let bad = b"not a font";
        // SAFETY: the test passes valid local buffers and pointers for the call.
        let session = unsafe { jpdfium_rust_shape_session_create(bad.as_ptr(), bad.len() as i64) };
        assert!(session.is_null());
        unsafe { jpdfium_rust_shape_session_destroy(std::ptr::null_mut()) };
    }
}
