// Helpers for restoring a remapped legacy 'kern' table after hb-subset.
//
// hb-subset (like skera) drops the legacy kern table, so fonts whose
// kerning lives only there lose every pair. The rebuild itself lives in
// Rust (jpdfium_rust_restore_legacy_kern) so the skera and hb-subset paths
// share one implementation; this header only collects the old->new glyph
// mapping from HarfBuzz and calls it. The includer must have included
// <hb.h> and <hb-subset.h> first. All helpers fail soft: on any error the
// plain subset bytes are returned unchanged.
#pragma once

#include <cstdint>
#include <string>
#include <utility>
#include <vector>

#include "jpdfium_rust.h"

namespace jpdfium_kern_restore {

inline std::vector<std::pair<uint32_t, uint32_t>> mappingFromFaces(hb_face_t* orig,
                                                                   hb_face_t* subset,
                                                                   bool retain_gids) {
    std::vector<std::pair<uint32_t, uint32_t>> mapping;
    if (!orig || !subset) return mapping;
    if (retain_gids) {
        unsigned n = hb_face_get_glyph_count(orig);
        mapping.reserve(n);
        for (unsigned gid = 0; gid < n; gid++) mapping.emplace_back(gid, gid);
        return mapping;
    }
    mapping.emplace_back(0, 0);
    hb_font_t* orig_font = hb_font_create(orig);
    hb_font_t* subset_font = hb_font_create(subset);
    hb_set_t* unicodes = hb_set_create();
    hb_face_collect_unicodes(orig, unicodes);
    hb_codepoint_t cp = HB_SET_VALUE_INVALID;
    while (hb_set_next(unicodes, &cp)) {
        hb_codepoint_t old_gid = 0;
        hb_codepoint_t new_gid = 0;
        if (hb_font_get_glyph(orig_font, cp, 0, &old_gid) &&
            hb_font_get_glyph(subset_font, cp, 0, &new_gid)) {
            mapping.emplace_back(old_gid, new_gid);
        }
    }
    hb_set_destroy(unicodes);
    hb_font_destroy(orig_font);
    hb_font_destroy(subset_font);
    return mapping;
}

inline std::string restore(const uint8_t* orig, size_t orig_len, std::string subset,
                           const std::vector<uint32_t>& old_gids,
                           const std::vector<uint32_t>& new_gids) {
    if (!orig || orig_len == 0 || subset.empty() || old_gids.size() != new_gids.size()) {
        return subset;
    }
    uint8_t* out = nullptr;
    int64_t out_len = 0;
    int32_t rc = jpdfium_rust_restore_legacy_kern(
        orig, static_cast<int64_t>(orig_len), reinterpret_cast<const uint8_t*>(subset.data()),
        static_cast<int64_t>(subset.size()), old_gids.data(), new_gids.data(),
        static_cast<int32_t>(old_gids.size()), &out, &out_len);
    if (rc != 0 || !out || out_len <= 0) {
        if (out) jpdfium_rust_free(out);
        return subset;
    }
    std::string restored(reinterpret_cast<const char*>(out), static_cast<size_t>(out_len));
    jpdfium_rust_free(out);
    return restored;
}

inline std::string restoreWithMapping(const uint8_t* orig, size_t orig_len, std::string subset,
                                      const std::vector<std::pair<uint32_t, uint32_t>>& mapping) {
    std::vector<uint32_t> old_gids;
    std::vector<uint32_t> new_gids;
    old_gids.reserve(mapping.size());
    new_gids.reserve(mapping.size());
    for (auto const& [old_gid, new_gid] : mapping) {
        old_gids.push_back(old_gid);
        new_gids.push_back(new_gid);
    }
    return restore(orig, orig_len, std::move(subset), old_gids, new_gids);
}

}  // namespace jpdfium_kern_restore
