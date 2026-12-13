package stirling.software.jpdfium.doc;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Minimal Java-side reader for the OpenType {@code name} table of an embedded sfnt font
 * program (TrueType, OpenType/CFF, or the first face of a TrueType Collection).
 *
 * <p>Preference order mirrors Apache PDFBox/FontBox {@code NamingTable}: for family and full
 * names, Unicode platform (encodings 4 down to 0, language 0), then Windows en-US, then
 * Macintosh English; for the PostScript name, Macintosh English, then Windows en-US. Unlike
 * FontBox, records in other Windows languages (en-GB, ja-JP, ...), the symbol and UCS-4
 * Windows encodings, the ISO platform, and non-English Macintosh records are used as
 * fallbacks instead of being ignored, so a font whose only name records are in one of those
 * forms still yields a name. Blank records never win over a usable later record.
 */
final class FontNameTable {

    /** Names extracted from a font program; each component is empty when no record was usable. */
    record Names(String family, String fullName, String postScriptName) {
        static final Names EMPTY = new Names("", "", "");
    }

    private FontNameTable() {}

    // Name IDs (OpenType 'name' table).
    private static final int ID_FAMILY = 1;
    private static final int ID_FULL = 4;
    private static final int ID_POSTSCRIPT = 6;
    private static final int ID_TYPOGRAPHIC_FAMILY = 16;

    // Platform IDs.
    private static final int PLATFORM_UNICODE = 0;
    private static final int PLATFORM_MACINTOSH = 1;
    private static final int PLATFORM_ISO = 2;
    private static final int PLATFORM_WINDOWS = 3;

    // Encoding IDs.
    private static final int ENC_WINDOWS_SYMBOL = 0;
    private static final int ENC_WINDOWS_UNICODE_BMP = 1;
    private static final int ENC_WINDOWS_UCS4 = 10;
    private static final int ENC_ISO_ASCII = 0;
    private static final int ENC_ISO_UNICODE = 1;

    private static final int LANG_WINDOWS_EN_US = 0x0409;

    private record NameRecord(int platform, int encoding, int language, int nameId, String value) {}

    /**
     * Parse the {@code name} table of {@code fontData}.
     *
     * @return extracted family (name ID 1, falling back to typographic family ID 16 when no
     *     ID 1 record is usable), full (ID 4), and PostScript (ID 6) names, or
     *     {@link Names#EMPTY} for null, non-sfnt, truncated, or nameless font programs
     */
    static Names parse(byte[] fontData) {
        List<NameRecord> records = readRecords(fontData);
        if (records.isEmpty()) return Names.EMPTY;
        String family = pickFamilyStyle(records, ID_FAMILY);
        if (family.isEmpty()) family = pickFamilyStyle(records, ID_TYPOGRAPHIC_FAMILY);
        String full = pickFamilyStyle(records, ID_FULL);
        String postScript = pickPostScript(records).trim();
        return new Names(family, full, postScript);
    }

    private static List<NameRecord> readRecords(byte[] data) {
        if (data == null || data.length < 12) return List.of();
        int offset = sfntOffset(data);
        if (offset < 0 || offset + 12 > data.length) return List.of();
        int numTables = u16(data, offset + 4);
        int tableOffset = -1;
        int tableLength = -1;
        for (int i = 0; i < numTables; i++) {
            int entry = offset + 12 + i * 16;
            if (entry + 16 > data.length) return List.of();
            if (data[entry] == 'n'
                    && data[entry + 1] == 'a'
                    && data[entry + 2] == 'm'
                    && data[entry + 3] == 'e') {
                long off = u32(data, entry + 8);
                long len = u32(data, entry + 12);
                if (off > data.length || len > data.length - off || len < 6) return List.of();
                tableOffset = (int) off;
                tableLength = (int) len;
                break;
            }
        }
        if (tableOffset < 0) return List.of();

        int count = u16(data, tableOffset + 2);
        int storageOffset = u16(data, tableOffset + 4);
        if (storageOffset > tableLength) return List.of();
        long recordsBytes = 6L + (long) count * 12L;
        if (recordsBytes > tableLength) count = (tableLength - 6) / 12;
        int storageBase = tableOffset + storageOffset;
        int storageLength = tableLength - storageOffset;

        List<NameRecord> records = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int at = tableOffset + 6 + i * 12;
            int platform = u16(data, at);
            int encoding = u16(data, at + 2);
            int language = u16(data, at + 4);
            int nameId = u16(data, at + 6);
            int length = u16(data, at + 8);
            int stringOffset = u16(data, at + 10);
            if (nameId != ID_FAMILY
                    && nameId != ID_FULL
                    && nameId != ID_POSTSCRIPT
                    && nameId != ID_TYPOGRAPHIC_FAMILY) {
                continue;
            }
            if (stringOffset > storageLength || length > storageLength - stringOffset) continue;
            String value = decode(data, storageBase + stringOffset, length, platform, encoding);
            records.add(new NameRecord(platform, encoding, language, nameId, value));
        }
        return records;
    }

    private static int sfntOffset(byte[] data) {
        if (data[0] == 't' && data[1] == 't' && data[2] == 'c' && data[3] == 'f') {
            if (data.length < 16) return -1;
            long first = u32(data, 12);
            return first <= Integer.MAX_VALUE ? (int) first : -1;
        }
        return 0;
    }

    private static String decode(byte[] data, int offset, int length, int platform, int encoding) {
        Charset charset;
        int unit = 1;
        if (platform == PLATFORM_UNICODE) {
            charset = StandardCharsets.UTF_16BE;
            unit = 2;
        } else if (platform == PLATFORM_WINDOWS) {
            if (encoding == ENC_WINDOWS_UNICODE_BMP || encoding == ENC_WINDOWS_SYMBOL) {
                charset = StandardCharsets.UTF_16BE;
                unit = 2;
            } else if (encoding == ENC_WINDOWS_UCS4) {
                charset = Charset.forName("UTF-32BE");
                unit = 4;
            } else {
                charset = StandardCharsets.ISO_8859_1;
            }
        } else if (platform == PLATFORM_ISO) {
            if (encoding == ENC_ISO_UNICODE) {
                charset = StandardCharsets.UTF_16BE;
                unit = 2;
            } else if (encoding == ENC_ISO_ASCII) {
                charset = StandardCharsets.US_ASCII;
            } else {
                charset = StandardCharsets.ISO_8859_1;
            }
        } else {
            // Macintosh Roman and every other platform: FontBox decodes these as Latin-1.
            charset = StandardCharsets.ISO_8859_1;
        }
        int usable = unit == 1 ? length : length - length % unit;
        String value = new String(data, offset, usable, charset);
        int end = value.length();
        while (end > 0 && value.charAt(end - 1) == '\0') end--;
        return value.substring(0, end);
    }

    /** FontBox {@code getEnglishName} order, then wider fallbacks. */
    private static String pickFamilyStyle(List<NameRecord> records, int nameId) {
        for (int encoding = 4; encoding >= 0; encoding--) {
            String hit = exact(records, nameId, PLATFORM_UNICODE, encoding, 0);
            if (!hit.isEmpty()) return hit;
        }
        String hit = exact(records, nameId, PLATFORM_WINDOWS, ENC_WINDOWS_UNICODE_BMP, LANG_WINDOWS_EN_US);
        if (!hit.isEmpty()) return hit;
        hit = exact(records, nameId, PLATFORM_MACINTOSH, 0, 0);
        return hit.isEmpty() ? pickFallback(records, nameId) : hit;
    }

    /** FontBox PostScript order (Macintosh English, then Windows en-US), then wider fallbacks. */
    private static String pickPostScript(List<NameRecord> records) {
        String hit = exact(records, ID_POSTSCRIPT, PLATFORM_MACINTOSH, 0, 0);
        if (!hit.isEmpty()) return hit;
        hit = exact(records, ID_POSTSCRIPT, PLATFORM_WINDOWS, ENC_WINDOWS_UNICODE_BMP, LANG_WINDOWS_EN_US);
        if (!hit.isEmpty()) return hit;
        for (int encoding = 4; encoding >= 0; encoding--) {
            hit = exact(records, ID_POSTSCRIPT, PLATFORM_UNICODE, encoding, 0);
            if (!hit.isEmpty()) return hit;
        }
        return pickFallback(records, ID_POSTSCRIPT);
    }

    private static String pickFallback(List<NameRecord> records, int nameId) {
        // Windows English in any locale (en-GB 0x0809 is primary language 9 in the low bits).
        List<NameRecord> englishWindows = new ArrayList<>();
        List<NameRecord> unicode = new ArrayList<>();
        List<NameRecord> windows = new ArrayList<>();
        List<NameRecord> windowsExotic = new ArrayList<>();
        List<NameRecord> iso = new ArrayList<>();
        List<NameRecord> macintosh = new ArrayList<>();
        List<NameRecord> other = new ArrayList<>();
        for (NameRecord r : records) {
            if (r.nameId() != nameId || r.value().isBlank()) continue;
            if (r.platform() == PLATFORM_WINDOWS
                    && r.encoding() == ENC_WINDOWS_UNICODE_BMP
                    && (r.language() & 0x03FF) == 0x0009) {
                englishWindows.add(r);
            } else if (r.platform() == PLATFORM_UNICODE) {
                unicode.add(r);
            } else if (r.platform() == PLATFORM_WINDOWS && r.encoding() == ENC_WINDOWS_UNICODE_BMP) {
                windows.add(r);
            } else if (r.platform() == PLATFORM_WINDOWS) {
                windowsExotic.add(r);
            } else if (r.platform() == PLATFORM_ISO) {
                iso.add(r);
            } else if (r.platform() == PLATFORM_MACINTOSH) {
                macintosh.add(r);
            } else {
                other.add(r);
            }
        }
        englishWindows.sort(Comparator.comparingInt(NameRecord::language));
        unicode.sort(Comparator.comparingInt(NameRecord::language).thenComparing(Comparator.comparingInt(NameRecord::encoding).reversed()));
        windows.sort(Comparator.comparingInt(NameRecord::language));
        windowsExotic.sort(Comparator.comparingInt(NameRecord::encoding).thenComparingInt(NameRecord::language));
        iso.sort(Comparator.comparingInt(NameRecord::encoding).reversed().thenComparingInt(NameRecord::language));
        macintosh.sort(Comparator.comparingInt(NameRecord::language));
        for (List<NameRecord> group : List.of(englishWindows, unicode, windows, windowsExotic, iso, macintosh, other)) {
            if (!group.isEmpty()) return group.get(0).value();
        }
        return "";
    }

    private static String exact(List<NameRecord> records, int nameId, int platform, int encoding, int language) {
        for (NameRecord r : records) {
            if (r.nameId() == nameId
                    && r.platform() == platform
                    && r.encoding() == encoding
                    && r.language() == language
                    && !r.value().isBlank()) {
                return r.value();
            }
        }
        return "";
    }

    private static int u16(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
    }

    private static long u32(byte[] data, int offset) {
        return ((long) (data[offset] & 0xFF) << 24)
                | ((long) (data[offset + 1] & 0xFF) << 16)
                | ((long) (data[offset + 2] & 0xFF) << 8)
                | (data[offset + 3] & 0xFF);
    }
}
