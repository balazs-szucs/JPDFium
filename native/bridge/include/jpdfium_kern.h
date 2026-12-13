#pragma once

// Pruned legacy `kern` table retention for font subsetting.
//
// Both subsetters used by the bridge drop the legacy kern table: HarfBuzz
// lists it in its default drop tables (and has no kern subsetter), skera has
// no kern table handler and drops unhandled tables. GPOS kern survives in
// both, so GPOS-kerned fonts shape identically after subsetting, but a font
// whose only kerning data is the legacy table loses every kern pair between
// retained glyphs. PDF text positioning comes from the PDF /Widths and TJ
// adjustments, so no veraPDF rule fires; the loss shows up when the embedded
// subset is later shaped (editors, our own shaping pipeline) or read by a
// kern-table consumer such as FreeType.
//
// restorePrunedKern re-attaches the source font's format-0 kern pairs whose
// two glyphs both survive subsetting, remapped through the subsetter's
// old-to-new glyph mapping, as a freshly built kern table in the subset
// sfnt. Any parse failure, a non-format-0-only kern table, or no surviving
// pairs leaves the subset bytes untouched.

#include <algorithm>
#include <cstdint>
#include <cstring>
#include <map>
#include <string>
#include <utility>
#include <vector>

namespace jpdfium_font_kern {

inline uint16_t read16(const uint8_t* p) {
    return static_cast<uint16_t>((p[0] << 8) | p[1]);
}

inline uint32_t read32(const uint8_t* p) {
    return (static_cast<uint32_t>(p[0]) << 24) | (static_cast<uint32_t>(p[1]) << 16) |
           (static_cast<uint32_t>(p[2]) << 8) | p[3];
}

inline void put16(std::string& out, uint16_t value) {
    out.push_back(static_cast<char>(value >> 8));
    out.push_back(static_cast<char>(value & 0xFF));
}

inline void put32(std::string& out, uint32_t value) {
    out.push_back(static_cast<char>(value >> 24));
    out.push_back(static_cast<char>((value >> 16) & 0xFF));
    out.push_back(static_cast<char>((value >> 8) & 0xFF));
    out.push_back(static_cast<char>(value & 0xFF));
}

inline void set32(std::string& out, size_t at, uint32_t value) {
    out[at] = static_cast<char>(value >> 24);
    out[at + 1] = static_cast<char>((value >> 16) & 0xFF);
    out[at + 2] = static_cast<char>((value >> 8) & 0xFF);
    out[at + 3] = static_cast<char>(value & 0xFF);
}

/** Offset and length of one sfnt table in the first face, or empty on failure. */
inline bool findTable(const uint8_t* font, size_t size, const char tag[4], size_t& offset,
                      size_t& length) {
    if (size < 12) return false;
    size_t face = 0;
    if (std::memcmp(font, "ttcf", 4) == 0) {
        if (size < 16) return false;
        face = read32(font + 12);
        if (face + 12 > size) return false;
    }
    size_t count = read16(font + face + 4);
    for (size_t i = 0; i < count; i++) {
        size_t record = face + 12 + 16 * i;
        if (record + 16 > size) return false;
        if (std::memcmp(font + record, tag, 4) == 0) {
            offset = read32(font + record + 8);
            length = read32(font + record + 12);
            return offset <= size && length <= size - offset;
        }
    }
    return false;
}

inline uint32_t tableChecksum(const uint8_t* data, size_t length, bool zeroHeadAdjustment) {
    uint32_t sum = 0;
    size_t words = (length + 3) / 4;
    for (size_t i = 0; i < words; i++) {
        uint32_t word = 0;
        for (size_t b = 0; b < 4; b++) {
            size_t at = i * 4 + b;
            uint8_t byte = at < length ? data[at] : 0;
            if (zeroHeadAdjustment && at >= 8 && at < 12) byte = 0;
            word = (word << 8) | byte;
        }
        sum += word;
    }
    return sum;
}

struct KernSubtable {
    uint16_t coverage = 0;
    std::vector<std::pair<std::pair<uint32_t, uint32_t>, int16_t>> pairs;
};

/** Parse format-0 kern subtables, remapping and pruning pairs by oldToNew. */
inline bool prunedKern(const uint8_t* source, size_t sourceSize,
                       const std::map<uint32_t, uint32_t>& oldToNew,
                       std::vector<KernSubtable>& subtables) {
    size_t offset = 0, length = 0;
    if (!findTable(source, sourceSize, "kern", offset, length) || length < 4) return false;
    const uint8_t* kern = source + offset;
    if (read16(kern) != 0) return false;
    size_t count = read16(kern + 2);
    size_t at = 4;
    for (size_t s = 0; s < count; s++) {
        if (at + 6 > length) return false;
        size_t subLength = read16(kern + at + 2);
        if (subLength < 6 || subLength > length - at) return false;
        uint16_t coverage = read16(kern + at + 4);
        // The subtable format lives in the coverage high byte; only the
        // pair-list format (0) is rebuilt. Class/coverage formats keep
        // their old behaviour (dropped with the table).
        if ((coverage >> 8) == 0) {
            if (subLength < 14) return false;
            size_t nPairs = read16(kern + at + 6);
            if (14 + 6 * nPairs > subLength) return false;
            KernSubtable subtable;
            subtable.coverage = coverage;
            for (size_t i = 0; i < nPairs; i++) {
                const uint8_t* pair = kern + at + 14 + 6 * i;
                auto left = oldToNew.find(read16(pair));
                auto right = oldToNew.find(read16(pair + 2));
                if (left == oldToNew.end() || right == oldToNew.end()) continue;
                int16_t value = static_cast<int16_t>(read16(pair + 4));
                if (value != 0)
                    subtable.pairs.emplace_back(std::make_pair(left->second, right->second), value);
            }
            std::sort(subtable.pairs.begin(), subtable.pairs.end(),
                      [](auto const& a, auto const& b) { return a.first < b.first; });
            subtable.pairs.erase(
                std::unique(subtable.pairs.begin(), subtable.pairs.end(),
                            [](auto const& a, auto const& b) { return a.first == b.first; }),
                subtable.pairs.end());
            if (!subtable.pairs.empty()) subtables.push_back(std::move(subtable));
        }
        at += subLength;
    }
    return !subtables.empty();
}

inline std::string buildKernTable(const std::vector<KernSubtable>& subtables) {
    std::string out;
    put16(out, 0);
    put16(out, static_cast<uint16_t>(subtables.size()));
    for (auto const& subtable : subtables) {
        size_t nPairs = subtable.pairs.size();
        uint16_t searchRange = 0;
        uint16_t entrySelector = 0;
        for (size_t p = nPairs; p > 1; p >>= 1) {
            searchRange <<= 1;
            entrySelector++;
        }
        searchRange = static_cast<uint16_t>(6 * (nPairs ? (1u << entrySelector) : 0));
        put16(out, 0);
        put16(out, static_cast<uint16_t>(14 + 6 * nPairs));
        put16(out, subtable.coverage);
        put16(out, static_cast<uint16_t>(nPairs));
        put16(out, searchRange);
        put16(out, entrySelector);
        put16(out, static_cast<uint16_t>(6 * nPairs - searchRange));
        for (auto const& [pair, value] : subtable.pairs) {
            put16(out, static_cast<uint16_t>(pair.first));
            put16(out, static_cast<uint16_t>(pair.second));
            put16(out, static_cast<uint16_t>(value));
        }
    }
    return out;
}

/**
 * Return {@code subset} with a pruned legacy kern table added when the source
 * font has surviving format-0 pairs, else {@code subset} unchanged.
 */
inline std::string restorePrunedKern(const uint8_t* source, size_t sourceSize,
                                     const std::string& subset,
                                     const std::map<uint32_t, uint32_t>& oldToNew) {
    if (subset.size() < 12 || std::memcmp(subset.data(), "ttcf", 4) == 0) return subset;
    std::vector<KernSubtable> subtables;
    if (!prunedKern(source, sourceSize, oldToNew, subtables)) return subset;

    const uint8_t* font = reinterpret_cast<const uint8_t*>(subset.data());
    size_t count = read16(font + 4);
    std::vector<std::pair<uint32_t, std::string>> tables;
    tables.reserve(count + 1);
    for (size_t i = 0; i < count; i++) {
        size_t record = 12 + 16 * i;
        if (record + 16 > subset.size()) return subset;
        uint32_t tag = read32(font + record);
        if (tag == 0x6B65726E) return subset;  // a kern table is already present
        size_t offset = read32(font + record + 8);
        size_t length = read32(font + record + 12);
        if (offset > subset.size() || length > subset.size() - offset) return subset;
        tables.emplace_back(tag, subset.substr(offset, length));
    }
    tables.emplace_back(0x6B65726E, buildKernTable(subtables));
    std::sort(tables.begin(), tables.end(),
              [](auto const& a, auto const& b) { return a.first < b.first; });

    uint32_t version = read32(font);
    size_t numTables = tables.size();
    uint32_t searchRange = 0;
    uint32_t entrySelector = 0;
    for (size_t p = numTables; p > 1; p >>= 1) {
        searchRange <<= 1;
        entrySelector++;
    }
    searchRange = 16 * (numTables ? (1u << entrySelector) : 0);

    std::string out;
    put32(out, version);
    put16(out, static_cast<uint16_t>(numTables));
    put16(out, static_cast<uint16_t>(searchRange));
    put16(out, static_cast<uint16_t>(entrySelector));
    put16(out, static_cast<uint16_t>(16 * numTables - searchRange));
    size_t directory = out.size();
    out.append(16 * numTables, '\0');

    size_t headOffset = 0;
    for (size_t i = 0; i < numTables; i++) {
        auto const& [tag, data] = tables[i];
        while (out.size() % 4 != 0) out.push_back('\0');
        size_t offset = out.size();
        bool head = tag == 0x68656164;
        if (head) headOffset = offset;
        set32(out, directory + 16 * i, tag);
        set32(out, directory + 16 * i + 4,
              tableChecksum(reinterpret_cast<const uint8_t*>(data.data()), data.size(), head));
        set32(out, directory + 16 * i + 8, static_cast<uint32_t>(offset));
        set32(out, directory + 16 * i + 12, static_cast<uint32_t>(data.size()));
        out.append(data);
    }
    if (headOffset == 0) return subset;
    while (out.size() % 4 != 0) out.push_back('\0');
    uint32_t adjustment =
        0xB1B0AFBA - tableChecksum(reinterpret_cast<const uint8_t*>(out.data()), out.size(), false);
    set32(out, headOffset + 8, adjustment);
    return out;
}

}  // namespace jpdfium_font_kern
