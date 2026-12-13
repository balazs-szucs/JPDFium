package stirling.software.jpdfium.fonts;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Pure-Java SFNT directory, {@code fvar} and {@code name} reader backing the
 * variable-font reporting in {@link FontNormalizer}.
 *
 * <p>The native classify path (FreeType) reports no variation data, so axis
 * and named-instance metadata is read directly from the font program: the
 * SFNT table directory locates {@code fvar}/{@code name} (including the
 * first font of a {@code ttcf} collection), axes and instance coordinates are
 * decoded as 16.16 fixed point, and instance/axis names are resolved through
 * the name table preferring Windows English records. Anything malformed or
 * out of bounds yields no result rather than a partial one.
 */
final class SfntVariableFont {

    private SfntVariableFont() {}

    /** One SFNT table directory entry. */
    private record Table(long offset, long length) {}

    /**
     * True when the SFNT directory carries an {@code fvar} table inside the data.
     * Bare Type 1/CFF programs and non-font bytes are not variable fonts.
     */
    static boolean isVariable(byte[] fontData) {
        if (fontData == null || fontData.length < 12) return false;
        try {
            Map<String, Table> tables = tables(ByteBuffer.wrap(fontData));
            Table fvar = tables.get("fvar");
            return fvar != null && fvar.offset() >= 0
                    && fvar.offset() + fvar.length() <= fontData.length;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Parse axes and named instances, or empty when not a parseable variable font. */
    static Optional<FontNormalizer.VariableFontInfo> parse(byte[] fontData) {
        if (fontData == null || fontData.length < 12) return Optional.empty();
        try {
            ByteBuffer buf = ByteBuffer.wrap(fontData);
            Map<String, Table> tables = tables(buf);
            Table fvar = tables.get("fvar");
            if (fvar == null || !inBounds(fvar, fontData.length)) return Optional.empty();
            Table name = tables.get("name");
            Map<Integer, String> names = (name != null && inBounds(name, fontData.length))
                    ? names(buf, name)
                    : Map.of();

            long o = fvar.offset();
            int axesArrayOffset = u16(buf, o + 4);
            if (axesArrayOffset < 16) return Optional.empty();
            int axisCount = u16(buf, o + 8);
            int axisSize = u16(buf, o + 10);
            int instanceCount = u16(buf, o + 12);
            int instanceSize = u16(buf, o + 14);
            if (axisCount == 0 || axisSize < 20 || instanceSize < 4) return Optional.empty();

            long axesStart = o + axesArrayOffset;
            long instancesStart = axesStart + (long) axisCount * axisSize;
            if (instancesStart < 0 || instancesStart > o + fvar.length()) return Optional.empty();

            List<FontNormalizer.VariableAxis> axes = new ArrayList<>(axisCount);
            for (int i = 0; i < axisCount; i++) {
                long a = axesStart + (long) i * axisSize;
                if (a + 20 > o + fvar.length()) return Optional.empty();
                String tag = tag(buf, a);
                float minimum = fixed(buf, a + 4);
                float defaultValue = fixed(buf, a + 8);
                float maximum = fixed(buf, a + 12);
                int axisNameId = u16(buf, a + 18);
                axes.add(new FontNormalizer.VariableAxis(
                        tag, minimum, defaultValue, maximum, names.getOrDefault(axisNameId, "")));
            }

            List<FontNormalizer.NamedInstance> instances = new ArrayList<>(instanceCount);
            for (int i = 0; i < instanceCount; i++) {
                long inst = instancesStart + (long) i * instanceSize;
                if (inst + 4 > o + fvar.length()) return Optional.empty();
                int subfamilyNameId = u16(buf, inst);
                int fullSize = 4 + 4 * axisCount;
                int coordCount = instanceSize >= fullSize
                        ? axisCount
                        : Math.max(0, (instanceSize - 4) / 4);
                if (inst + 4L + 4L * coordCount > o + fvar.length()) return Optional.empty();
                Map<String, Float> coordinates = new LinkedHashMap<>();
                for (int axis = 0; axis < coordCount; axis++) {
                    coordinates.put(axes.get(axis).tag(), fixed(buf, inst + 4L + 4L * axis));
                }
                instances.add(new FontNormalizer.NamedInstance(
                        names.getOrDefault(subfamilyNameId, ""), coordinates));
            }
            return Optional.of(new FontNormalizer.VariableFontInfo(axes, instances));
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static boolean inBounds(Table table, long length) {
        return table.offset() >= 0 && table.length() >= 0
                && table.offset() <= length - table.length();
    }

    /** Table directory of the first font (offset 0, or the first TTC offset). */
    private static Map<String, Table> tables(ByteBuffer buf) {
        long base = 0;
        if ("ttcf".equals(tag(buf, 0))) {
            if (buf.capacity() < 16) throw new IndexOutOfBoundsException("truncated TTC");
            base = u32(buf, 12);
        } else {
            String version = tag(buf, 0);
            if (!"".equals(version) && !isSfntVersion(version)) {
                throw new IllegalArgumentException("not an SFNT font");
            }
        }
        if (base < 0 || base + 12 > buf.capacity()) throw new IndexOutOfBoundsException("no offset table");
        int numTables = u16(buf, base + 4);
        Map<String, Table> tables = new LinkedHashMap<>();
        for (int i = 0; i < numTables; i++) {
            long entry = base + 12 + 16L * i;
            if (entry + 16 > buf.capacity()) throw new IndexOutOfBoundsException("truncated directory");
            tables.put(tag(buf, entry), new Table(u32(buf, entry + 8), u32(buf, entry + 12)));
        }
        return tables;
    }

    private static boolean isSfntVersion(String version) {
        return "\u0000\u0001\u0000\u0000".equals(version)
                || "OTTO".equals(version) || "true".equals(version) || "typ1".equals(version);
    }

    /** Name records keyed by nameID, best record first per preference order. */
    private static Map<Integer, String> names(ByteBuffer buf, Table name) {
        long o = name.offset();
        long end = o + name.length();
        int format = u16(buf, o);
        if (format > 1 || o + 6 > end) return Map.of();
        int count = u16(buf, o + 2);
        long stringOffset = u16(buf, o + 4);
        long records = o + 6;
        if (format == 1) {
            if (records + 2 > end) return Map.of();
            int langTagCount = u16(buf, records);
            records += 2L + 4L * langTagCount;
        }
        Map<Integer, String> best = new LinkedHashMap<>();
        Map<Integer, Integer> bestRank = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            long r = records + 12L * i;
            if (r + 12 > end) break;
            int platform = u16(buf, r);
            int encoding = u16(buf, r + 2);
            int language = u16(buf, r + 4);
            int nameId = u16(buf, r + 6);
            int length = u16(buf, r + 8);
            long offset = u16(buf, r + 10);
            long start = o + stringOffset + offset;
            if (start < o || start + length > end || start + length > buf.capacity()) continue;
            int rank = rank(platform, encoding, language);
            Integer previous = bestRank.get(nameId);
            if (previous != null && previous <= rank) continue;
            bestRank.put(nameId, rank);
            best.put(nameId, decode(buf, start, length, platform));
        }
        return best;
    }

    /** Lower is better: Windows en-US, then Windows, Unicode, then Macintosh. */
    private static int rank(int platform, int encoding, int language) {
        if (platform == 3 && encoding == 1 && language == 0x0409) return 0;
        if (platform == 3 && encoding == 1) return 1;
        if (platform == 3 && encoding == 10) return 2;
        if (platform == 0) return 3;
        if (platform == 1 && encoding == 0) return 4;
        if (platform == 1) return 5;
        return 6;
    }

    private static String decode(ByteBuffer buf, long start, int length, int platform) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) bytes[i] = buf.get((int) (start + i));
        if (platform == 0 || platform == 3) {
            return new String(bytes, StandardCharsets.UTF_16BE);
        }
        // Macintosh records are MacRoman; IDs we resolve (axis/instance names)
        // are ASCII in practice, and Latin-1 agrees there.
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static int u16(ByteBuffer buf, long offset) {
        if (offset < 0 || offset + 2 > buf.capacity()) throw new IndexOutOfBoundsException("u16");
        return buf.getShort((int) offset) & 0xffff;
    }

    private static long u32(ByteBuffer buf, long offset) {
        if (offset < 0 || offset + 4 > buf.capacity()) throw new IndexOutOfBoundsException("u32");
        return buf.getInt((int) offset) & 0xffff_ffffL;
    }

    private static float fixed(ByteBuffer buf, long offset) {
        if (offset < 0 || offset + 4 > buf.capacity()) throw new IndexOutOfBoundsException("fixed");
        return buf.getInt((int) offset) / 65536.0f;
    }

    private static String tag(ByteBuffer buf, long offset) {
        if (offset < 0 || offset + 4 > buf.capacity()) throw new IndexOutOfBoundsException("tag");
        byte[] bytes = new byte[4];
        for (int i = 0; i < 4; i++) bytes[i] = buf.get((int) (offset + i));
        return new String(bytes, StandardCharsets.US_ASCII);
    }
}
