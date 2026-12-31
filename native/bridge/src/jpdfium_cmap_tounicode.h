// jpdfium_cmap_tounicode.h - Bounded ToUnicode CMap parsing and rebuilding.
#ifndef JPDFIUM_CMAP_TOUNICODE_H
#define JPDFIUM_CMAP_TOUNICODE_H

#include <cstddef>
#include <cstdint>
#include <memory>
#include <set>
#include <span>
#include <string>
#include <vector>

class Buffer;

namespace jpdfium_cmap {

struct Entry {
    int code = -1;
    int codeBytes = 1;
    std::string utf16be;  // destination UTF-16BE bytes (width preserved)
};

// A ToUnicode source code is at most 4 bytes (ISO 32000-2, 9.10.3). Cap the
// expanded table too so a malformed bfrange cannot force unbounded work.
constexpr size_t kMaxCodeBytes = 4;
constexpr size_t kMaxEntries = 1u << 20;
// Consecutive bfrange expansions duplicate the starting destination for every
// source code; bound its width so a tiny range cannot multiply into a huge
// allocation. Sixteen bytes covers supplementary characters and multi-unit
// ligature mappings.
constexpr size_t kMaxDestinationBytes = 16;

struct Limits {
    size_t maxEntries = kMaxEntries;
    size_t maxDestinationBytes = kMaxDestinationBytes;
};

enum class AddResult : std::uint8_t { Ok, Unsupported, EntryLimitExceeded };

enum class ParseResult : std::uint8_t { Empty, Ok, Unsupported, EntryLimitExceeded };

// Parse a 1..maxBytes big-endian unsigned integer without signed shifts or
// overflow. Rejects empty and overlong byte strings.
bool parseCode(const std::string& bytes, size_t maxBytes, std::uint32_t& out);

// Increment a big-endian byte string as an integer, preserving its width.
void incrementBigEndian(std::string& bytes);

AddResult appendBfChar(std::vector<Entry>& out, const Limits& limits, const std::string& codeBytes,
                       const std::string& utf16be);

AddResult appendBfRangeConsecutive(std::vector<Entry>& out, const Limits& limits,
                                   const std::string& loBytes, const std::string& hiBytes,
                                   const std::string& destination);

AddResult appendBfRangeList(std::vector<Entry>& out, const Limits& limits,
                            const std::string& loBytes, const std::string& hiBytes,
                            std::span<const std::string> destinations);

ParseResult parseToUnicode(const std::shared_ptr<Buffer>& buf, std::vector<Entry>& out,
                           Limits limits = {});

// Rebuild a ToUnicode CMap keeping only entries whose charcode is in |used|.
std::string rebuildCmap(const std::vector<Entry>& entries, const std::set<int>& used);

}  // namespace jpdfium_cmap

#endif  // JPDFIUM_CMAP_TOUNICODE_H
