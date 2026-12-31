// jpdfium_cmap_tounicode.cpp - Bounded ToUnicode CMap parsing and rebuilding.
#include "jpdfium_cmap_tounicode.h"

#include <algorithm>
#include <qpdf/Buffer.hh>
#include <qpdf/BufferInputSource.hh>
#include <qpdf/QPDFTokenizer.hh>
#include <sstream>
#include <utility>

namespace jpdfium_cmap {
namespace {

bool parseRange(const std::string& loBytes, const std::string& hiBytes, std::uint32_t& lo,
                std::uint32_t& hi) {
    if (loBytes.empty() || loBytes.size() != hiBytes.size()) return false;
    if (!parseCode(loBytes, kMaxCodeBytes, lo) || !parseCode(hiBytes, kMaxCodeBytes, hi)) {
        return false;
    }
    return lo <= hi;
}

bool fitsEntryBudget(const std::vector<Entry>& out, const Limits& limits, std::uint64_t count) {
    if (count > limits.maxEntries) return false;
    return out.size() <= limits.maxEntries - static_cast<size_t>(count);
}

}  // namespace

bool parseCode(const std::string& bytes, size_t maxBytes, std::uint32_t& out) {
    if (bytes.empty() || bytes.size() > maxBytes) return false;
    std::uint32_t v = 0;
    for (unsigned char c : bytes) v = (v << 8) | c;
    out = v;
    return true;
}

void incrementBigEndian(std::string& bytes) {
    for (size_t i = bytes.size(); i-- > 0;) {
        unsigned char c = static_cast<unsigned char>(bytes[i]);
        if (c != 0xFF) {
            bytes[i] = static_cast<char>(c + 1);
            return;
        }
        bytes[i] = '\0';
    }
}

AddResult appendBfChar(std::vector<Entry>& out, const Limits& limits, const std::string& codeBytes,
                       const std::string& utf16be) {
    std::uint32_t code = 0;
    if (!parseCode(codeBytes, kMaxCodeBytes, code)) return AddResult::Unsupported;
    if (out.size() >= limits.maxEntries) return AddResult::EntryLimitExceeded;
    out.push_back(Entry{static_cast<int>(code), static_cast<int>(codeBytes.size()), utf16be});
    return AddResult::Ok;
}

AddResult appendBfRangeConsecutive(std::vector<Entry>& out, const Limits& limits,
                                   const std::string& loBytes, const std::string& hiBytes,
                                   const std::string& destination) {
    std::uint32_t lo = 0;
    std::uint32_t hi = 0;
    if (!parseRange(loBytes, hiBytes, lo, hi)) return AddResult::Unsupported;
    if (destination.empty() || destination.size() > limits.maxDestinationBytes) {
        return AddResult::Unsupported;
    }
    const std::uint64_t count = static_cast<std::uint64_t>(hi) - lo + 1;
    if (!fitsEntryBudget(out, limits, count)) return AddResult::EntryLimitExceeded;
    std::string ub = destination;
    for (std::uint64_t i = 0; i < count; ++i) {
        out.push_back(Entry{static_cast<int>(static_cast<std::uint32_t>(lo + i)),
                            static_cast<int>(loBytes.size()), ub});
        if (i + 1 < count) incrementBigEndian(ub);
    }
    return AddResult::Ok;
}

AddResult appendBfRangeList(std::vector<Entry>& out, const Limits& limits,
                            const std::string& loBytes, const std::string& hiBytes,
                            std::span<const std::string> destinations) {
    std::uint32_t lo = 0;
    std::uint32_t hi = 0;
    if (!parseRange(loBytes, hiBytes, lo, hi)) return AddResult::Unsupported;
    const std::uint64_t count = static_cast<std::uint64_t>(hi) - lo + 1;
    if (destinations.size() < count) return AddResult::Unsupported;
    if (!fitsEntryBudget(out, limits, count)) return AddResult::EntryLimitExceeded;
    for (std::uint64_t i = 0; i < count; ++i) {
        const std::string& dest = destinations[static_cast<size_t>(i)];
        if (dest.empty() || dest.size() > limits.maxDestinationBytes) {
            return AddResult::Unsupported;
        }
    }
    for (std::uint64_t i = 0; i < count; ++i) {
        out.push_back(Entry{static_cast<int>(static_cast<std::uint32_t>(lo + i)),
                            static_cast<int>(loBytes.size()),
                            destinations[static_cast<size_t>(i)]});
    }
    return AddResult::Ok;
}

ParseResult parseToUnicode(const std::shared_ptr<Buffer>& buf, std::vector<Entry>& out,
                           Limits limits) {
    if (!buf) return ParseResult::Empty;
    const unsigned char* data = buf->getBuffer();
    const size_t dataSize = buf->getSize();
    QPDFTokenizer tok;
    // Reuse the already-decoded stream buffer rather than copying it.
    auto is = std::make_shared<BufferInputSource>("tounicode", buf.get(), false);

    // Line-number index: bfchar/bfrange entries are one per LINE, so an entry
    // is flushed when the token stream crosses a newline.
    std::vector<size_t> lineStarts;
    lineStarts.push_back(0);
    for (size_t i = 0; i < dataSize; i++)
        if (data[i] == '\n') lineStarts.push_back(i + 1);
    auto lineOf = [&](qpdf_offset_t pos) -> size_t {
        auto it = std::upper_bound(lineStarts.begin(), lineStarts.end(), static_cast<size_t>(pos));
        return static_cast<size_t>(it - lineStarts.begin()) - 1;
    };

    enum class CmapSection : std::uint8_t { None, BfChar, BfRange };
    CmapSection section = CmapSection::None;
    std::vector<std::string> pendingHex;
    size_t pendingLine = 0;
    bool havePending = false;
    ParseResult failure = ParseResult::Empty;

    auto resultOf = [](AddResult r) -> ParseResult {
        if (r == AddResult::EntryLimitExceeded) return ParseResult::EntryLimitExceeded;
        if (r == AddResult::Unsupported) return ParseResult::Unsupported;
        return ParseResult::Ok;
    };
    auto isFailure = [](ParseResult r) {
        return r == ParseResult::EntryLimitExceeded || r == ParseResult::Unsupported;
    };

    auto flushBfChar = [&]() -> ParseResult {
        if (pendingHex.empty()) return ParseResult::Empty;
        ParseResult result =
            pendingHex.size() < 2
                ? ParseResult::Unsupported
                : resultOf(appendBfChar(out, limits, pendingHex[0], pendingHex[1]));
        pendingHex.clear();
        havePending = false;
        return result;
    };
    auto flushBfRange = [&]() -> ParseResult {
        if (pendingHex.empty()) return ParseResult::Empty;
        ParseResult result;
        if (pendingHex.size() < 3) {
            result = ParseResult::Unsupported;
        } else if (pendingHex.size() == 3) {
            result = resultOf(
                appendBfRangeConsecutive(out, limits, pendingHex[0], pendingHex[1], pendingHex[2]));
        } else {
            result =
                resultOf(appendBfRangeList(out, limits, pendingHex[0], pendingHex[1],
                                           std::span<const std::string>(pendingHex).subspan(2)));
        }
        pendingHex.clear();
        havePending = false;
        return result;
    };

    while (failure == ParseResult::Empty) {
        QPDFTokenizer::Token t = tok.readToken(is, "tounicode", true);
        QPDFTokenizer::token_type_e tt = t.getType();
        if (tt == QPDFTokenizer::tt_eof || tt == QPDFTokenizer::tt_bad) break;
        if (tt == QPDFTokenizer::tt_space || tt == QPDFTokenizer::tt_comment) continue;
        // InputSource::getLastOffset() points at the beginning of the last
        // token read (QPDFTokenizer::readToken contract).
        size_t line = lineOf(is->getLastOffset());
        // A newline inside an entry group terminates the current entry.
        if (havePending && line != pendingLine) {
            ParseResult result = ParseResult::Empty;
            if (section == CmapSection::BfChar)
                result = flushBfChar();
            else if (section == CmapSection::BfRange)
                result = flushBfRange();
            if (isFailure(result)) {
                failure = result;
                break;
            }
        }
        if (tt == QPDFTokenizer::tt_word) {
            const std::string& w = t.getValue();
            if (w == "beginbfchar") {
                ParseResult result = flushBfRange();
                if (isFailure(result)) {
                    failure = result;
                    break;
                }
                section = CmapSection::BfChar;
            } else if (w == "beginbfrange") {
                ParseResult result = flushBfChar();
                if (isFailure(result)) {
                    failure = result;
                    break;
                }
                section = CmapSection::BfRange;
            } else if (w == "endbfchar") {
                ParseResult result = flushBfChar();
                if (isFailure(result)) {
                    failure = result;
                    break;
                }
                section = CmapSection::None;
            } else if (w == "endbfrange") {
                ParseResult result = flushBfRange();
                if (isFailure(result)) {
                    failure = result;
                    break;
                }
                section = CmapSection::None;
            } else if (w.starts_with("begin")) {
                // unrelated section: flush pending entries and ignore it
                ParseResult result = flushBfChar();
                if (isFailure(result)) {
                    failure = result;
                    break;
                }
                result = flushBfRange();
                if (isFailure(result)) {
                    failure = result;
                    break;
                }
                section = CmapSection::None;
            }
        } else if (tt == QPDFTokenizer::tt_string) {
            if (section != CmapSection::None) {
                pendingHex.push_back(t.getValue());
                pendingLine = line;
                havePending = true;
            }
        }
    }
    if (failure == ParseResult::Empty) {
        ParseResult result = ParseResult::Empty;
        if (section == CmapSection::BfChar)
            result = flushBfChar();
        else if (section == CmapSection::BfRange)
            result = flushBfRange();
        if (isFailure(result)) failure = result;
    }
    if (failure != ParseResult::Empty) {
        out.clear();
        return failure;
    }
    return out.empty() ? ParseResult::Empty : ParseResult::Ok;
}

std::string rebuildCmap(const std::vector<Entry>& entries, const std::set<int>& used) {
    std::vector<const Entry*> kept;
    for (const auto& e : entries)
        if (used.count(e.code)) kept.push_back(&e);
    // NOLINTNEXTLINE(bugprone-nondeterministic-pointer-iteration-order)
    std::sort(kept.begin(), kept.end(), [](const Entry* a, const Entry* b) {
        if (a->codeBytes != b->codeBytes) return a->codeBytes < b->codeBytes;
        if (a->code != b->code) return a->code < b->code;
        return a->utf16be < b->utf16be;
    });
    std::ostringstream os;
    os << "/CIDInit /ProcSet findresource begin\n12 dict begin\nbegincmap\n"
          "/CIDSystemInfo << /Registry (JPDFium) /Ordering (Redact) /Supplement 0 >> def\n"
          "/CMapName /JPDFium-Redact def\n/CMapType 2 def\n";
    static const char* hexd = "0123456789ABCDEF";
    os << kept.size() << " beginbfchar\n";
    for (const auto* e : kept) {
        os << '<';
        int width = e->codeBytes >= 1 && e->codeBytes <= 4 ? e->codeBytes : 2;
        std::uint32_t raw = static_cast<std::uint32_t>(e->code);
        for (int b = width - 1; b >= 0; b--) {
            unsigned byteVal = (raw >> (8 * b)) & 0xFFu;
            os << hexd[byteVal >> 4] << hexd[byteVal & 0xF];
        }
        os << "> <";
        for (unsigned char c : e->utf16be) os << hexd[(c >> 4) & 0xF] << hexd[c & 0xF];
        os << ">\n";
    }
    os << "endbfchar\nendcmap\nCMapName currentdict /CMap defineresource pop\nend\nend\n";
    return os.str();
}

}  // namespace jpdfium_cmap
