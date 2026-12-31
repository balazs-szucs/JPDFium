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

}  // namespace

int main() {
    testIncrementPreservesWidth();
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
