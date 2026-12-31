// cmap_tounicode_test - unit tests for bounded ToUnicode CMap parsing/rebuilding.

#include <cstdio>
#include <cstring>
#include <memory>
#include <qpdf/Buffer.hh>
#include <set>
#include <string>
#include <vector>

#include "jpdfium_cmap_tounicode.h"

namespace {

int g_failures = 0;

#define CHECK(cond, what)                                                                        \
    do {                                                                                         \
        if (!(cond)) {                                                                           \
            std::fprintf(stderr, "cmap_tounicode_test: FAIL %s (line %d): %s\n", what, __LINE__, \
                         #cond);                                                                 \
            ++g_failures;                                                                        \
        }                                                                                        \
    } while (0)

std::shared_ptr<Buffer> bufferFromString(const std::string& text) {
    auto buf = std::make_shared<Buffer>(text.size());
    if (!text.empty()) std::memcpy(buf->getBuffer(), text.data(), text.size());
    return buf;
}

std::string hexOf(const std::string& bytes) {
    static const char* hexd = "0123456789ABCDEF";
    std::string out;
    out.reserve(bytes.size() * 2);
    for (unsigned char c : bytes) {
        out.push_back(hexd[c >> 4]);
        out.push_back(hexd[c & 0xF]);
    }
    return out;
}

const jpdfium_cmap::Entry* findEntry(const std::vector<jpdfium_cmap::Entry>& entries, int code) {
    for (const auto& e : entries) {
        if (e.code == code) return &e;
    }
    return nullptr;
}

void testIncrementPreservesWidth() {
    std::string v("\x00\xFF", 2);
    jpdfium_cmap::incrementBigEndian(v);
    CHECK(hexOf(v) == "0100", "increment carries across bytes and keeps width");
    std::string all("\xFF\xFF", 2);
    jpdfium_cmap::incrementBigEndian(all);
    CHECK(hexOf(all) == "0000", "increment wraps without changing width");
}

void testSupplementaryDestinationRoundTrip() {
    const std::string cmap =
        "/CIDInit /ProcSet findresource begin\n"
        "12 dict begin\n"
        "begincmap\n"
        "2 beginbfchar\n"
        "<0001> <D83DDE00>\n"
        "<0002> <006600660069>\n"
        "endbfchar\n"
        "1 beginbfrange\n"
        "<0010> <0012> <D840DC00>\n"
        "endbfrange\n"
        "endcmap\n"
        "CMapName currentdict /CMap defineresource pop\n"
        "end\n"
        "end\n";
    std::vector<jpdfium_cmap::Entry> entries;
    jpdfium_cmap::ParseResult result =
        jpdfium_cmap::parseToUnicode(bufferFromString(cmap), entries);
    CHECK(result == jpdfium_cmap::ParseResult::Ok, "supplementary CMap parses");
    CHECK(entries.size() == 5, "two bfchar plus three expanded bfrange entries");

    const auto* bmp = findEntry(entries, 0x0001);
    CHECK(bmp != nullptr && hexOf(bmp->utf16be) == "D83DDE00",
          "supplementary bfchar destination preserved");
    const auto* multi = findEntry(entries, 0x0002);
    CHECK(multi != nullptr && hexOf(multi->utf16be) == "006600660069",
          "multi-character bfchar destination preserved");
    const auto* r0 = findEntry(entries, 0x0010);
    const auto* r1 = findEntry(entries, 0x0011);
    const auto* r2 = findEntry(entries, 0x0012);
    CHECK(r0 != nullptr && hexOf(r0->utf16be) == "D840DC00",
          "consecutive bfrange start destination kept at 4 bytes");
    CHECK(r1 != nullptr && hexOf(r1->utf16be) == "D840DC01",
          "consecutive bfrange increments low surrogate");
    CHECK(r2 != nullptr && hexOf(r2->utf16be) == "D840DC02",
          "consecutive bfrange preserves 4-byte width on last entry");

    std::set<int> used{0x0001, 0x0010, 0x0011, 0x0012};
    std::string rebuilt = jpdfium_cmap::rebuildCmap(entries, used);
    CHECK(rebuilt.find("<0001> <D83DDE00>") != std::string::npos,
          "rebuilt CMap emits supplementary destination");
    CHECK(rebuilt.find("<0010> <D840DC00>") != std::string::npos,
          "rebuilt CMap emits first expanded destination");
    CHECK(rebuilt.find("<0011> <D840DC01>") != std::string::npos,
          "rebuilt CMap emits incremented destination");
    CHECK(rebuilt.find("<0012> <D840DC02>") != std::string::npos,
          "rebuilt CMap emits last destination");

    std::vector<jpdfium_cmap::Entry> roundTripped;
    jpdfium_cmap::ParseResult reparsed =
        jpdfium_cmap::parseToUnicode(bufferFromString(rebuilt), roundTripped);
    CHECK(reparsed == jpdfium_cmap::ParseResult::Ok, "rebuilt CMap reparses");
    CHECK(roundTripped.size() == 4, "rebuilt CMap round-trips four kept entries");
    const auto* rr = findEntry(roundTripped, 0x0012);
    CHECK(rr != nullptr && hexOf(rr->utf16be) == "D840DC02",
          "round-trip preserves 4-byte bfrange destination");
}

void testEntryCapIsExplicitAndAtomic() {
    const std::string cmap =
        "2 beginbfchar\n"
        "<0001> <0041>\n"
        "<0002> <0042>\n"
        "endbfchar\n"
        "1 beginbfrange\n"
        "<0010> <0012> <0043>\n"
        "endbfrange\n";

    jpdfium_cmap::Limits exact{5, jpdfium_cmap::kMaxDestinationBytes};
    std::vector<jpdfium_cmap::Entry> out;
    jpdfium_cmap::ParseResult ok = jpdfium_cmap::parseToUnicode(bufferFromString(cmap), out, exact);
    CHECK(ok == jpdfium_cmap::ParseResult::Ok, "exact entry cap fit succeeds");
    CHECK(out.size() == 5, "exact fit keeps all five entries");

    jpdfium_cmap::Limits oneShort{4, jpdfium_cmap::kMaxDestinationBytes};
    std::vector<jpdfium_cmap::Entry> rejected;
    jpdfium_cmap::ParseResult capped =
        jpdfium_cmap::parseToUnicode(bufferFromString(cmap), rejected, oneShort);
    CHECK(capped == jpdfium_cmap::ParseResult::EntryLimitExceeded,
          "one entry over the cap reports EntryLimitExceeded");
    CHECK(rejected.empty(), "cap failure does not leave a partial mapping table");

    std::vector<jpdfium_cmap::Entry> helperOut;
    jpdfium_cmap::Limits helperLimits{2, jpdfium_cmap::kMaxDestinationBytes};
    jpdfium_cmap::AddResult helper = jpdfium_cmap::appendBfRangeConsecutive(
        helperOut, helperLimits, std::string("\x00\x10", 2), std::string("\x00\x12", 2),
        std::string("\x00\x43", 2));
    CHECK(helper == jpdfium_cmap::AddResult::EntryLimitExceeded,
          "range helper reports cap failure");
    CHECK(helperOut.empty(), "range helper does not partially append");
}

void testUnsupportedDestinationFailsWholeParse() {
    const std::string cmap =
        "1 beginbfchar\n"
        "<0001> <0041>\n"
        "endbfchar\n"
        "1 beginbfrange\n"
        "<0010> <0011> <0000000000000000000000000000000000>\n"
        "endbfrange\n";
    std::vector<jpdfium_cmap::Entry> out;
    jpdfium_cmap::ParseResult result = jpdfium_cmap::parseToUnicode(bufferFromString(cmap), out);
    CHECK(result == jpdfium_cmap::ParseResult::Unsupported,
          "overlong consecutive destination is explicitly unsupported");
    CHECK(out.empty(), "unsupported parse does not expose a partial table");
}

void testIncrementWidthsAndCarries() {
    for (size_t width = 1; width <= 6; ++width) {
        std::string bytes(width, '\xFF');
        jpdfium_cmap::incrementBigEndian(bytes);
        CHECK(bytes.size() == width, "increment preserves width");
        CHECK(hexOf(bytes) == std::string(width * 2, '0'), "increment wraps all-FF to zeros");
    }
    for (size_t width = 1; width <= 6; ++width) {
        std::string bytes(width, '\x00');
        bytes[width - 1] = static_cast<char>(0xFE);
        jpdfium_cmap::incrementBigEndian(bytes);
        CHECK(static_cast<unsigned char>(bytes[width - 1]) == 0xFF,
              "increment 0xFE to 0xFF without carry");
    }
    std::string carry("\x01\xFF\xFF", 3);
    jpdfium_cmap::incrementBigEndian(carry);
    CHECK(hexOf(carry) == "020000", "increment carry crosses two bytes");
    std::string empty;
    jpdfium_cmap::incrementBigEndian(empty);
    CHECK(empty.empty(), "increment empty is a no-op");
}

void testParseEmptyAndUnsupportedInputs() {
    std::vector<jpdfium_cmap::Entry> out;
    CHECK(jpdfium_cmap::parseToUnicode(nullptr, out) == jpdfium_cmap::ParseResult::Empty,
          "null buffer is empty");
    CHECK(
        jpdfium_cmap::parseToUnicode(bufferFromString(""), out) == jpdfium_cmap::ParseResult::Empty,
        "empty CMap is empty");
    CHECK(jpdfium_cmap::parseToUnicode(bufferFromString("1 begincodespacerange\n<00> <FF>\n"),
                                       out) == jpdfium_cmap::ParseResult::Empty,
          "CMap without mappings is empty");

    const std::vector<std::string> badCmaps = {
        "1 beginbfchar\n<0001>\nendbfchar\n",                  // one operand
        "1 beginbfchar\n<0000010203> <0041>\nendbfchar\n",     // 5-byte source
        "1 beginbfchar\n<0001> <0041>\n<0002>\nendbfchar\n",   // incomplete trailing entry
        "1 beginbfrange\n<0001> <0002>\nendbfrange\n",         // missing destination
        "1 beginbfrange\n<0002> <0001> <0041>\nendbfrange\n",  // reversed range
        "1 beginbfrange\n<01> <0002> <0041>\nendbfrange\n",    // mismatched widths
        "1 beginbfrange\n<0001> <0002> <>\nendbfrange\n",      // empty destination
        "1 beginbfrange\n<0001> <0002> <0000000000000000000000000000000000>\n"
        "endbfrange\n",                                               // over destination cap
        "1 beginbfrange\n<0001> <0003> <0041> <0042>\nendbfrange\n",  // too few list entries
    };
    for (const auto& cmap : badCmaps) {
        out.push_back(jpdfium_cmap::Entry{0, 1, "stale"});
        const auto result = jpdfium_cmap::parseToUnicode(bufferFromString(cmap), out);
        CHECK(result == jpdfium_cmap::ParseResult::Unsupported,
              "malformed CMap reports Unsupported");
        CHECK(out.empty(), "malformed CMap leaves no partial table");
    }
}

void testBfCharAndRangeVariants() {
    const std::string valid =
        "% leading comment\n"
        "3 beginbfchar\n"
        "<01> <0041>\n"
        "<0042> <D83DDE00>\n"
        "<00000043> <006600660069>\n"
        "endbfchar\n"
        "2 beginbfrange\n"
        "<0010> <0012> <00FE>\n"
        "<0100> <0101> [<4E00> <4E8C>]\n"
        "endbfrange\n";
    std::vector<jpdfium_cmap::Entry> entries;
    auto result = jpdfium_cmap::parseToUnicode(bufferFromString(valid), entries);
    CHECK(result == jpdfium_cmap::ParseResult::Ok, "mixed CMap parses");
    CHECK(entries.size() == 8, "mixed CMap expands all entries");
    const auto* one = findEntry(entries, 0x01);
    CHECK(one && one->codeBytes == 1 && hexOf(one->utf16be) == "0041", "1-byte bfchar");
    const auto* supp = findEntry(entries, 0x0042);
    CHECK(supp && supp->codeBytes == 2 && hexOf(supp->utf16be) == "D83DDE00",
          "2-byte bfchar preserves supplementary 4-byte destination");
    const auto* four = findEntry(entries, 0x43);
    CHECK(four && four->codeBytes == 4 && hexOf(four->utf16be) == "006600660069",
          "4-byte bfchar preserves multi-character destination");
    const auto* r0 = findEntry(entries, 0x0010);
    const auto* r1 = findEntry(entries, 0x0011);
    const auto* r2 = findEntry(entries, 0x0012);
    CHECK(r0 && hexOf(r0->utf16be) == "00FE", "bfrange start");
    CHECK(r1 && hexOf(r1->utf16be) == "00FF", "bfrange increment");
    CHECK(r2 && hexOf(r2->utf16be) == "0100", "bfrange carry preserves 2-byte width");
    const auto* l0 = findEntry(entries, 0x0100);
    const auto* l1 = findEntry(entries, 0x0101);
    CHECK(l0 && hexOf(l0->utf16be) == "4E00", "bfrange list first");
    CHECK(l1 && hexOf(l1->utf16be) == "4E8C", "bfrange list second");
}

void testEntryCapLimitsAcrossSections() {
    // Three bfchar entries then a three-entry range: exact cap=6 succeeds.
    const std::string cmap =
        "3 beginbfchar\n"
        "<01> <0041>\n"
        "<02> <0042>\n"
        "<03> <0043>\n"
        "endbfchar\n"
        "1 beginbfrange\n"
        "<0010> <0012> <0044>\n"
        "endbfrange\n";
    for (size_t limit : {size_t{0}, size_t{1}, size_t{2}, size_t{3}, size_t{4}, size_t{5}}) {
        std::vector<jpdfium_cmap::Entry> out;
        const auto r = jpdfium_cmap::parseToUnicode(bufferFromString(cmap), out,
                                                    jpdfium_cmap::Limits{limit, 16});
        CHECK(r == jpdfium_cmap::ParseResult::EntryLimitExceeded,
              "cap below entry count fails explicitly");
        CHECK(out.empty(), "cap failure leaves no partial entries");
    }
    std::vector<jpdfium_cmap::Entry> exact;
    const auto ok =
        jpdfium_cmap::parseToUnicode(bufferFromString(cmap), exact, jpdfium_cmap::Limits{6, 16});
    CHECK(ok == jpdfium_cmap::ParseResult::Ok && exact.size() == 6,
          "exact entry cap succeeds with all entries");

    // A huge single range fails before appending anything.
    std::vector<jpdfium_cmap::Entry> untouched{jpdfium_cmap::Entry{1, 1, "keep"}};
    const auto result = jpdfium_cmap::appendBfRangeConsecutive(
        untouched, jpdfium_cmap::Limits{10, 16}, std::string("\x00\x00", 2),
        std::string("\xFF\xFF", 2), std::string("\x00\x41", 2));
    CHECK(result == jpdfium_cmap::AddResult::EntryLimitExceeded, "huge range exceeds cap");
    CHECK(untouched.size() == 1 && untouched[0].utf16be == "keep",
          "failed range does not modify existing table");
}

void testRebuildFilteringAndHexWidths() {
    std::vector<jpdfium_cmap::Entry> entries = {
        {0x41, 1, std::string("\x00\x41", 2)},
        {0x0002, 2, std::string("\x4E\x8C", 2)},
        {0x00000102, 4, std::string("\xD8\x40\xDC\x01", 4)},
        {0x00000003, 4, std::string("\x00\x00\x00\x43", 4)},
    };
    const std::string all = jpdfium_cmap::rebuildCmap(entries, {0x41, 2, 0x102, 3});
    CHECK(all.find("<41> <0041>") != std::string::npos, "1-byte code emits two hex digits");
    CHECK(all.find("<0002> <4E8C>") != std::string::npos, "2-byte code emits four hex digits");
    CHECK(all.find("<00000003> <00000043>") != std::string::npos,
          "4-byte code emits eight hex digits");
    CHECK(all.find("<00000102> <D840DC01>") != std::string::npos,
          "4-byte supplementary destination emitted");
    // Sorted by codeBytes then code: 41 (1-byte), 0002 (2-byte), ...4-byte order.
    CHECK(all.find("<41>") < all.find("<0002>"), "sort by code width first");

    const std::string filtered = jpdfium_cmap::rebuildCmap(entries, {0x41});
    CHECK(filtered.find("1 beginbfchar") != std::string::npos, "filtered count header");
    CHECK(filtered.find("<0002>") == std::string::npos, "unused entry removed");
    const std::string empty = jpdfium_cmap::rebuildCmap(entries, {0x9999});
    CHECK(empty.find("0 beginbfchar") != std::string::npos, "empty used set emits empty table");

    std::vector<jpdfium_cmap::Entry> reparsed;
    const auto rebuiltResult = jpdfium_cmap::parseToUnicode(bufferFromString(all), reparsed);
    CHECK(rebuiltResult == jpdfium_cmap::ParseResult::Ok && reparsed.size() == entries.size(),
          "rebuilt mixed-width CMap reparses");
    for (const auto& entry : entries) {
        const auto* read = findEntry(reparsed, entry.code);
        CHECK(
            read != nullptr && read->codeBytes == entry.codeBytes && read->utf16be == entry.utf16be,
            "rebuilt entry round-trips");
    }
}

void testMalformedTokenizerNoCrash() {
    std::uint32_t state = 0xC0FFEEu;
    for (int i = 0; i < 300; ++i) {
        std::string data;
        const int len = static_cast<int>(state % 96u);
        for (int j = 0; j < len; ++j) {
            state = state * 1664525u + 1013904223u;
            const char chars[] = "<>[]/0123456789ABCDEFabcdef \n\t%()";
            data.push_back(chars[state % (sizeof(chars) - 1)]);
        }
        std::vector<jpdfium_cmap::Entry> out;
        const auto result = jpdfium_cmap::parseToUnicode(bufferFromString(data), out);
        CHECK(result == jpdfium_cmap::ParseResult::Empty ||
                  result == jpdfium_cmap::ParseResult::Ok ||
                  result == jpdfium_cmap::ParseResult::Unsupported ||
                  result == jpdfium_cmap::ParseResult::EntryLimitExceeded,
              "random malformed input returns a typed result without crashing");
        if (result != jpdfium_cmap::ParseResult::Ok) {
            CHECK(out.empty(), "non-Ok parse clears output");
        }
    }
}

void testAppendHelpersDirectly() {
    std::vector<jpdfium_cmap::Entry> out;
    jpdfium_cmap::Limits small{1, 4};
    CHECK(jpdfium_cmap::appendBfChar(out, small, std::string("\x01", 1),
                                     std::string("\x00\x41", 2)) == jpdfium_cmap::AddResult::Ok,
          "appendBfChar accepts first entry");
    CHECK(jpdfium_cmap::appendBfChar(out, small, std::string("\x02", 1),
                                     std::string("\x00\x42", 2)) ==
              jpdfium_cmap::AddResult::EntryLimitExceeded,
          "appendBfChar enforces cap");
    CHECK(jpdfium_cmap::appendBfChar(out, small, std::string("\x01\x02\x03\x04\x05", 5),
                                     std::string("\x00\x41", 2)) ==
              jpdfium_cmap::AddResult::Unsupported,
          "appendBfChar rejects overlong code");
    CHECK(out.size() == 1, "failed appends leave table intact");

    std::vector<jpdfium_cmap::Entry> range;
    CHECK(
        jpdfium_cmap::appendBfRangeConsecutive(
            range, jpdfium_cmap::Limits{4, 16}, std::string("\x00\x10", 2),
            std::string("\x00\x11", 2), std::string("\x00\xFE", 2)) == jpdfium_cmap::AddResult::Ok,
        "consecutive helper accepts width-preserving increment");
    CHECK(
        range.size() == 2 && hexOf(range[0].utf16be) == "00FE" && hexOf(range[1].utf16be) == "00FF",
        "consecutive helper preserves destination width");
    CHECK(jpdfium_cmap::appendBfRangeConsecutive(
              range, jpdfium_cmap::Limits{10, 2}, std::string("\x00\x10", 2),
              std::string("\x00\x11", 2),
              std::string("\x00\x01\x02", 3)) == jpdfium_cmap::AddResult::Unsupported,
          "consecutive helper rejects overlong destination");

    std::vector<jpdfium_cmap::Entry> list;
    const std::vector<std::string> dests = {std::string("\x4E\x00", 2), std::string("\x4E\x8C", 2)};
    CHECK(jpdfium_cmap::appendBfRangeList(list, jpdfium_cmap::Limits{2, 16},
                                          std::string("\x01\x00", 2), std::string("\x01\x01", 2),
                                          dests) == jpdfium_cmap::AddResult::Ok,
          "list helper accepts exact destinations");
    CHECK(list.size() == 2 && hexOf(list[1].utf16be) == "4E8C", "list helper content");
    std::vector<jpdfium_cmap::Entry> badList;
    const std::vector<std::string> tooFew = {std::string("\x4E\x00", 2)};
    CHECK(jpdfium_cmap::appendBfRangeList(badList, jpdfium_cmap::Limits{10, 16},
                                          std::string("\x01\x00", 2), std::string("\x01\x01", 2),
                                          tooFew) == jpdfium_cmap::AddResult::Unsupported,
          "list helper rejects missing destinations");
    CHECK(badList.empty(), "failed list helper leaves no partial entries");
}

}  // namespace

int main() {
    testIncrementPreservesWidth();
    testIncrementWidthsAndCarries();
    testParseEmptyAndUnsupportedInputs();
    testBfCharAndRangeVariants();
    testEntryCapLimitsAcrossSections();
    testRebuildFilteringAndHexWidths();
    testMalformedTokenizerNoCrash();
    testAppendHelpersDirectly();
    testSupplementaryDestinationRoundTrip();
    testEntryCapIsExplicitAndAtomic();
    testUnsupportedDestinationFailsWholeParse();
    if (g_failures != 0) {
        std::fprintf(stderr, "cmap_tounicode_test: %d failure(s)\n", g_failures);
        return 1;
    }
    std::printf("cmap_tounicode_test: PASS\n");
    return 0;
}
