package stirling.software.jpdfium.fonts;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Rebuild a missing {@code kern} table for a subset font by pooling kerning pairs
 * from other copies of the same font.
 *
 * <p>Many PDF producers subset a font and strip its {@code kern} and {@code GPOS}
 * layout tables. Anything that shapes text with such a program then falls back to
 * unkerned advance widths: on DejaVu Serif, "AVAToTy" at 2048 units per em measures
 * 9559 units stripped against 9047 kerned, and on Arial the same string inflates by
 * about 10 percent. Layout built on those widths breaks lines earlier and spreads
 * justified text wider than the source document did.
 *
 * <p>When a document carries several embedded copies of one family (the usual case
 * after each page or run is subset independently) at least one copy may still carry
 * a {@code kern} table. {@link #reconstruct(byte[], byte[]...)} transfers those pairs
 * into a stripped copy, remapping glyph ids through each font's Unicode cmap, so
 * glyph-id differences between subsets do not matter. {@link #reconstructAll(byte[][])}
 * applies that pooling across every copy in a document in one call.
 *
 * <p>The transfer is deliberately narrow:
 *
 * <ul>
 *   <li>Only donor {@code kern} tables with a horizontal format 0 subtable are read.
 *       GPOS-only donors (most CFF-flavoured OpenType) contribute nothing.
 *   <li>A target that already kerns, through a {@code kern} table with pairs or a
 *       {@code kern} feature in GPOS, is returned unchanged: pooling never overrides
 *       kerning the font already has.
 *   <li>Donor pairs are only pooled when donor and target name the same font:
 *       PostScript names must match after the six-letter subset prefix is dropped,
 *       or family and subfamily must match. Unparseable names never pool.
 *   <li>Pair values are rescaled when donor and target units-per-em differ. When
 *       several donors carry the same codepoint pair, the first donor wins.
 *   <li>TTC collections and malformed programs are returned unchanged.
 * </ul>
 *
 * <p>All methods are pure Java over SFNT bytes; no native library is involved.
 */
public final class KernReconstructor {

    private static final Logger LOG = System.getLogger(KernReconstructor.class.getName());

    private static final int TT_VERSION = 0x00010000;
    private static final int OTTO_VERSION = 0x4F54544F; // 'OTTO'
    private static final int TRUE_VERSION = 0x74727565; // 'true'
    private static final int MAX_TABLES = 4096;

    private KernReconstructor() {}

    /**
     * True when the font program already carries kerning HarfBuzz will apply: a
     * {@code kern} table with at least one pair, or a {@code kern} feature in GPOS.
     * Null, empty, non-SFNT and TTC input reports false rather than throwing, so the
     * method doubles as the warn-on-unkerned check for layout code. Note this is
     * wider than {@link FontNormalizer.FontClassification#hasKerning()}, which via
     * FreeType counts only the {@code kern} table and reports GPOS-only fonts as
     * unkerned.
     */
    public static boolean hasKerning(byte[] font) {
        if (font == null || font.length == 0) return false;
        Sfnt parsed = Sfnt.parse(font);
        return parsed != null && hasKerning(parsed);
    }

    /**
     * Return {@code font} with a {@code kern} table rebuilt from the donor programs,
     * or a copy of {@code font} unchanged when it already kerns, when no donor is a
     * same-family copy carrying a readable {@code kern} table, or when {@code font}
     * cannot be parsed as a single SFNT face. Null or empty donor entries are ignored.
     *
     * @throws IllegalArgumentException when {@code font} is null or empty
     */
    public static byte[] reconstruct(byte[] font, byte[]... donors) {
        if (font == null || font.length == 0) {
            throw new IllegalArgumentException("font must not be empty");
        }
        byte[] rebuilt = reconstructOrNull(font, donors == null ? List.of() : Arrays.asList(donors));
        return rebuilt != null ? rebuilt : font.clone();
    }

    /**
     * Pool kerning across every embedded copy in one document: each stripped font is
     * rebuilt from all the others, in array order. Entries that need no rebuild keep
     * their original array reference; the returned array itself is always new.
     *
     * @throws IllegalArgumentException when {@code fonts} or any entry is null or empty
     */
    public static byte[][] reconstructAll(byte[][] fonts) {
        if (fonts == null) throw new IllegalArgumentException("fonts must not be null");
        byte[][] out = new byte[fonts.length][];
        for (int i = 0; i < fonts.length; i++) {
            if (fonts[i] == null || fonts[i].length == 0) {
                throw new IllegalArgumentException("fonts[" + i + "] must not be empty");
            }
            List<byte[]> donors = new ArrayList<>(fonts.length - 1);
            for (int j = 0; j < fonts.length; j++) {
                if (j != i) donors.add(fonts[j]);
            }
            byte[] rebuilt = reconstructOrNull(fonts[i], donors);
            out[i] = rebuilt != null ? rebuilt : fonts[i];
        }
        return out;
    }

    /** Rebuilt font bytes, or null when the input must stay as it is. */
    private static byte[] reconstructOrNull(byte[] font, List<byte[]> donors) {
        Sfnt target = Sfnt.parse(font);
        if (target == null) {
            LOG.log(Level.WARNING, "kern reconstruction skipped: not a single-face SFNT program");
            return null;
        }
        if (hasKerning(target)) return null;
        Identity targetIdentity = Identity.read(target);
        Cmap targetCmap = Cmap.read(target);
        int targetUpem = unitsPerEm(target);
        if (targetIdentity == null || targetCmap == null || targetUpem <= 0) {
            LOG.log(Level.WARNING,
                    "kern reconstruction skipped: target name, cmap or unitsPerEm unreadable");
            return null;
        }
        Map<Long, Integer> pooled = new TreeMap<>();
        int usedDonors = 0;
        for (byte[] donorBytes : donors) {
            if (donorBytes == null || donorBytes.length == 0 || donorBytes == font) continue;
            Sfnt donor = Sfnt.parse(donorBytes);
            if (donor == null) continue;
            Map<Long, Integer> donorPairs = kernPairs(donor);
            if (donorPairs.isEmpty()) continue;
            Identity donorIdentity = Identity.read(donor);
            if (donorIdentity == null || !targetIdentity.matches(donorIdentity)) continue;
            Cmap donorCmap = Cmap.read(donor);
            int donorUpem = unitsPerEm(donor);
            if (donorCmap == null || donorUpem <= 0) continue;
            int before = pooled.size();
            for (Map.Entry<Long, Integer> pair : donorPairs.entrySet()) {
                int left = (int) (pair.getKey() >> 32);
                int right = (int) pair.getKey().longValue();
                Integer leftCp = donorCmap.gidToCp.get(left);
                Integer rightCp = donorCmap.gidToCp.get(right);
                if (leftCp == null || rightCp == null) continue;
                Integer targetLeft = targetCmap.cpToGid.get(leftCp);
                Integer targetRight = targetCmap.cpToGid.get(rightCp);
                if (targetLeft == null || targetRight == null || targetLeft == 0 || targetRight == 0) {
                    continue;
                }
                int value = pair.getValue();
                if (donorUpem != targetUpem) {
                    value = (int) Math.round(value * (double) targetUpem / donorUpem);
                }
                pooled.putIfAbsent(pack(targetLeft, targetRight), value);
            }
            if (pooled.size() > before) usedDonors++;
        }
        if (pooled.isEmpty()) {
            LOG.log(Level.WARNING,
                    "no same-family donor kern pairs to pool; font will shape unkerned");
            return null;
        }
        byte[] kernTable = buildKernTable(pooled);
        byte[] rebuilt = target.withKernTable(kernTable);
        if (rebuilt == null) return null;
        LOG.log(Level.INFO,
                "rebuilt kern table with {0} pooled pair(s) from {1} donor(s)",
                pooled.size(), usedDonors);
        return rebuilt;
    }

    private static long pack(int left, int right) {
        return ((long) left << 32) | (right & 0xFFFF_FFFFL);
    }

    private static boolean hasKerning(Sfnt font) {
        return !kernPairs(font).isEmpty() || hasGposKernFeature(font);
    }

    /** Horizontal format 0 kern pairs, keyed by packed glyph ids. Empty when unreadable. */
    private static Map<Long, Integer> kernPairs(Sfnt font) {
        Table kern = font.table("kern");
        if (kern == null) return Map.of();
        ByteBuffer b = font.bytes;
        // kern header is uint16 version (0) followed by uint16 nTables.
        if (kern.length < 4 || b.getShort(kern.offset) != 0) return Map.of();
        int subTables = b.getShort(kern.offset + 2) & 0xFFFF;
        Map<Long, Integer> pairs = new HashMap<>();
        int pos = kern.offset + 4;
        int end = kern.offset + kern.length;
        for (int i = 0; i < subTables; i++) {
            if (pos + 6 > end) break;
            int length = b.getShort(pos + 2) & 0xFFFF;
            int coverage = b.getShort(pos + 4) & 0xFFFF;
            if (length < 14 || pos + length > end) break;
            boolean format0 = (coverage >> 8) == 0;
            boolean horizontal = (coverage & 1) != 0;
            if (format0 && horizontal) {
                int nPairs = b.getShort(pos + 6) & 0xFFFF;
                if (14L + 6L * nPairs <= length) {
                    for (int p = 0; p < nPairs; p++) {
                        int pairAt = pos + 14 + p * 6;
                        int left = b.getShort(pairAt) & 0xFFFF;
                        int right = b.getShort(pairAt + 2) & 0xFFFF;
                        int value = b.getShort(pairAt + 4);
                        if (left != 0 && right != 0) pairs.put(pack(left, right), value);
                    }
                }
            }
            pos += length;
        }
        return pairs;
    }

    private static boolean hasGposKernFeature(Sfnt font) {
        Table gpos = font.table("GPOS");
        if (gpos == null || gpos.length < 10) return false;
        ByteBuffer b = font.bytes;
        // GPOS header: scriptList at +4, featureList at +6, lookupList at +8.
        int featureList = gpos.offset + (b.getShort(gpos.offset + 6) & 0xFFFF);
        if (featureList + 2 > gpos.offset + gpos.length) return false;
        int count = b.getShort(featureList) & 0xFFFF;
        for (int i = 0; i < count; i++) {
            int record = featureList + 2 + i * 6;
            if (record + 4 > gpos.offset + gpos.length) return false;
            if (b.getInt(record) == 0x6B65726E) return true; // 'kern'
        }
        return false;
    }

    private static int unitsPerEm(Sfnt font) {
        Table head = font.table("head");
        if (head == null || head.length < 20) return 0;
        return font.bytes.getShort(head.offset + 18) & 0xFFFF;
    }

    private static byte[] buildKernTable(Map<Long, Integer> pairs) {
        // nPairs is a uint16; pooling across many donors cannot exceed it in one subtable.
        int nPairs = Math.min(pairs.size(), 0xFFFF);
        int subLength = 14 + 6 * nPairs;
        ByteBuffer b = ByteBuffer.allocate(4 + subLength);
        b.putShort((short) 0); // kern version 0
        b.putShort((short) 1); // one subtable
        b.putShort((short) 0); // subtable version
        b.putShort((short) subLength);
        b.putShort((short) 1); // coverage: horizontal format 0
        b.putShort((short) nPairs);
        int power = 31 - Integer.numberOfLeadingZeros(nPairs);
        b.putShort((short) (6 * (1 << power)));
        b.putShort((short) power);
        b.putShort((short) (6 * nPairs - 6 * (1 << power)));
        int written = 0;
        for (Map.Entry<Long, Integer> pair : pairs.entrySet()) {
            if (written >= nPairs) break;
            b.putShort((short) (pair.getKey() >> 32));
            b.putShort((short) pair.getKey().longValue());
            b.putShort(pair.getValue().shortValue());
            written++;
        }
        return b.array();
    }

    private record Table(String tag, int offset, int length) {}

    /** A parsed single-face SFNT directory. All offsets are validated against the input. */
    private record Sfnt(ByteBuffer bytes, int version, List<Table> tables) {

        static Sfnt parse(byte[] data) {
            try {
                if (data == null || data.length < 12) return null;
                ByteBuffer b = ByteBuffer.wrap(data);
                int version = b.getInt(0);
                if (version != TT_VERSION && version != OTTO_VERSION && version != TRUE_VERSION) {
                    return null;
                }
                int numTables = b.getShort(4) & 0xFFFF;
                if (numTables < 1 || numTables > MAX_TABLES) return null;
                if (12L + 16L * numTables > data.length) return null;
                List<Table> tables = new ArrayList<>(numTables);
                for (int i = 0; i < numTables; i++) {
                    int record = 12 + i * 16;
                    int tag = b.getInt(record);
                    int offset = b.getInt(record + 8);
                    int length = b.getInt(record + 12);
                    if (offset < 0 || length < 0 || offset > data.length - length) return null;
                    char[] chars = {
                        (char) (tag >>> 24), (char) (tag >>> 16 & 0xFF), (char) (tag >>> 8 & 0xFF),
                        (char) (tag & 0xFF)
                    };
                    tables.add(new Table(new String(chars), offset, length));
                }
                return new Sfnt(b, version, tables);
            } catch (RuntimeException malformed) {
                return null;
            }
        }

        Table table(String tag) {
            for (Table table : tables) {
                if (table.tag.equals(tag)) return table;
            }
            return null;
        }

        /** The same font with {@code kern} replaced or appended, directory and checksums rebuilt. */
        byte[] withKernTable(byte[] kernTable) {
            try {
                List<byte[]> payloads = new ArrayList<>(tables.size() + 1);
                List<String> tags = new ArrayList<>(tables.size() + 1);
                boolean replaced = false;
                for (Table table : tables) {
                    tags.add(table.tag);
                    if (table.tag.equals("kern") && !replaced) {
                        payloads.add(kernTable);
                        replaced = true;
                    } else {
                        payloads.add(Arrays.copyOfRange(
                                bytes.array(), table.offset, table.offset + table.length));
                    }
                }
                if (!replaced) {
                    tags.add("kern");
                    payloads.add(kernTable);
                }
                // The directory must stay sorted ascending by tag: readers such as
                // read-fonts binary-search it, and an appended 'kern' at the end
                // would never be found. Stable sort keeps duplicate tags in order.
                List<Integer> order = new ArrayList<>(tags.size());
                for (int i = 0; i < tags.size(); i++) order.add(i);
                order.sort((a, b) -> Integer.compareUnsigned(tagInt(tags.get(a)), tagInt(tags.get(b))));
                List<String> sortedTags = new ArrayList<>(tags.size());
                List<byte[]> sortedPayloads = new ArrayList<>(payloads.size());
                for (int index : order) {
                    sortedTags.add(tags.get(index));
                    sortedPayloads.add(payloads.get(index));
                }
                tags.clear();
                tags.addAll(sortedTags);
                payloads.clear();
                payloads.addAll(sortedPayloads);
                int n = tags.size();
                int header = 12 + 16 * n;
                int[] offsets = new int[n];
                int cursor = header;
                for (int i = 0; i < n; i++) {
                    cursor = (cursor + 3) & ~3;
                    offsets[i] = cursor;
                    cursor += payloads.get(i).length;
                }
                ByteBuffer out = ByteBuffer.allocate(cursor);
                out.putInt(version);
                out.putShort((short) n);
                int power = 31 - Integer.numberOfLeadingZeros(n);
                out.putShort((short) (16 * (1 << power)));
                out.putShort((short) power);
                out.putShort((short) (16 * n - 16 * (1 << power)));
                int headAt = -1;
                for (int i = 0; i < n; i++) {
                    byte[] payload = payloads.get(i);
                    int record = 12 + i * 16;
                    out.putInt(record, tagInt(tags.get(i)));
                    byte[] forChecksum = payload;
                    if (tags.get(i).equals("head") && payload.length >= 12) {
                        // The head directory checksum is taken with checkSumAdjustment zeroed.
                        forChecksum = payload.clone();
                        Arrays.fill(forChecksum, 8, 12, (byte) 0);
                    }
                    out.putInt(record + 4, checksum(forChecksum, 0, forChecksum.length));
                    out.putInt(record + 8, offsets[i]);
                    out.putInt(record + 12, payload.length);
                    out.position(offsets[i]);
                    out.put(payload);
                    if (tags.get(i).equals("head") && payload.length >= 12) {
                        headAt = offsets[i];
                        // The adjustment field participates as zero in the total checksum.
                        out.position(headAt + 8);
                        out.putInt(0);
                    }
                }
                if (headAt >= 0) {
                    int total = checksum(out.array(), 0, out.array().length);
                    out.putInt(headAt + 8, 0xB1B0AFBA - total);
                }
                return out.array();
            } catch (RuntimeException malformed) {
                LOG.log(Level.WARNING, "kern reconstruction failed while rebuilding the font");
                return null;
            }
        }

        private static int tagInt(String tag) {
            int value = 0;
            for (int i = 0; i < 4; i++) value = (value << 8) | tag.charAt(i);
            return value;
        }

        private static int checksum(byte[] data, int offset, int length) {
            int sum = 0;
            int end = offset + length;
            int i = offset;
            while (i + 4 <= end) {
                sum += (data[i] & 0xFF) << 24 | (data[i + 1] & 0xFF) << 16
                        | (data[i + 2] & 0xFF) << 8 | data[i + 3] & 0xFF;
                i += 4;
            }
            int tail = 0;
            for (int shift = 24; i < end; i++, shift -= 8) {
                tail |= (data[i] & 0xFF) << shift;
            }
            return sum + tail;
        }
    }

    /** Unicode cmap of one subtable: codepoint to glyph id and back. */
    private record Cmap(Map<Integer, Integer> cpToGid, Map<Integer, Integer> gidToCp) {

        static Cmap read(Sfnt font) {
            Table cmap = font.table("cmap");
            if (cmap == null || cmap.length < 4) return null;
            ByteBuffer b = font.bytes;
            int numTables = b.getShort(cmap.offset + 2) & 0xFFFF;
            int bestRank = Integer.MAX_VALUE;
            Cmap best = null;
            for (int i = 0; i < numTables; i++) {
                int record = cmap.offset + 4 + i * 8;
                if (record + 8 > cmap.offset + cmap.length) break;
                int platform = b.getShort(record) & 0xFFFF;
                int encoding = b.getShort(record + 2) & 0xFFFF;
                int subOffset = b.getInt(record + 4);
                if (subOffset < 4 || subOffset >= cmap.length) continue;
                int rank = rank(platform, encoding);
                if (rank >= bestRank) continue;
                Cmap parsed = readSubtable(b, cmap.offset + subOffset,
                        cmap.offset + cmap.length);
                if (parsed == null) continue;
                best = parsed;
                bestRank = rank;
                if (rank == 0) break;
            }
            return best;
        }

        /** Lower is better: full-Unicode subtables first, then BMP Unicode, then Mac. */
        private static int rank(int platform, int encoding) {
            if (platform == 3 && encoding == 10) return 0;
            if (platform == 0) return 1;
            if (platform == 3 && encoding == 1) return 2;
            if (platform == 1 && encoding == 0) return 3;
            return 4;
        }

        private static Cmap readSubtable(ByteBuffer b, int at, int end) {
            try {
                int format = b.getShort(at) & 0xFFFF;
                if (format == 4) return readFormat4(b, at, end);
                if (format == 12) return readFormat12(b, at, end);
                return null;
            } catch (RuntimeException malformed) {
                return null;
            }
        }

        private static Cmap readFormat4(ByteBuffer b, int at, int end) {
            int length = b.getShort(at + 2) & 0xFFFF;
            if (length < 14 || at + length > end) return null;
            int segCount = (b.getShort(at + 6) & 0xFFFF) / 2;
            int endCodes = at + 14;
            int startCodes = endCodes + 2 * segCount + 2;
            int idDeltas = startCodes + 2 * segCount;
            int idRangeOffsets = idDeltas + 2 * segCount;
            int glyphArray = idRangeOffsets + 2 * segCount;
            if (idRangeOffsets + 2 * segCount > at + length) return null;
            Map<Integer, Integer> cpToGid = new HashMap<>();
            Map<Integer, Integer> gidToCp = new HashMap<>();
            for (int seg = 0; seg < segCount; seg++) {
                int endCp = b.getShort(endCodes + 2 * seg) & 0xFFFF;
                int startCp = b.getShort(startCodes + 2 * seg) & 0xFFFF;
                int delta = b.getShort(idDeltas + 2 * seg);
                int rangeOffset = b.getShort(idRangeOffsets + 2 * seg) & 0xFFFF;
                if (startCp == 0xFFFF || endCp < startCp) continue;
                for (int cp = startCp; cp <= endCp; cp++) {
                    int gid;
                    if (rangeOffset == 0) {
                        gid = (cp + delta) & 0xFFFF;
                    } else {
                        int glyphAt = idRangeOffsets + 2 * seg + rangeOffset
                                + 2 * (cp - startCp);
                        if (glyphAt < glyphArray || glyphAt + 2 > at + length) continue;
                        int indexed = b.getShort(glyphAt) & 0xFFFF;
                        gid = indexed == 0 ? 0 : (indexed + delta) & 0xFFFF;
                    }
                    if (gid != 0) {
                        cpToGid.putIfAbsent(cp, gid);
                        gidToCp.putIfAbsent(gid, cp);
                    }
                }
            }
            return cpToGid.isEmpty() ? null : new Cmap(cpToGid, gidToCp);
        }

        private static Cmap readFormat12(ByteBuffer b, int at, int end) {
            int length = b.getInt(at + 4);
            if (length < 16 || at + length > end) return null;
            int nGroups = b.getInt(at + 12);
            if (nGroups < 0 || 16L + 12L * nGroups > length) return null;
            Map<Integer, Integer> cpToGid = new HashMap<>();
            Map<Integer, Integer> gidToCp = new HashMap<>();
            for (int g = 0; g < nGroups; g++) {
                int groupAt = at + 16 + g * 12;
                int startCp = b.getInt(groupAt);
                int endCp = b.getInt(groupAt + 4);
                int startGid = b.getInt(groupAt + 8);
                if (endCp < startCp || endCp - startCp > 0xFFFF) continue;
                for (int cp = startCp; cp <= endCp; cp++) {
                    int gid = startGid + (cp - startCp);
                    if (gid != 0) {
                        cpToGid.putIfAbsent(cp, gid);
                        gidToCp.putIfAbsent(gid, cp);
                    }
                }
            }
            return cpToGid.isEmpty() ? null : new Cmap(cpToGid, gidToCp);
        }
    }

    /** Normalized name-table identity used for same-family checks. */
    private record Identity(String postScriptKey, String familyKey, String subfamilyKey) {

        static Identity read(Sfnt font) {
            Table name = font.table("name");
            if (name == null || name.length < 6) return null;
            ByteBuffer b = font.bytes;
            int count = b.getShort(name.offset + 2) & 0xFFFF;
            int strings = name.offset + (b.getShort(name.offset + 4) & 0xFFFF);
            Map<Integer, String> values = new HashMap<>();
            Map<Integer, Integer> ranks = new HashMap<>();
            for (int i = 0; i < count; i++) {
                int record = name.offset + 6 + i * 12;
                if (record + 12 > name.offset + name.length) break;
                int platform = b.getShort(record) & 0xFFFF;
                int encoding = b.getShort(record + 2) & 0xFFFF;
                int language = b.getShort(record + 4) & 0xFFFF;
                int id = b.getShort(record + 6) & 0xFFFF;
                if (id != 1 && id != 2 && id != 4 && id != 6) continue;
                int rank = nameRank(platform, encoding, language);
                if (rank >= ranks.getOrDefault(id, Integer.MAX_VALUE)) continue;
                int length = b.getShort(record + 8) & 0xFFFF;
                int offset = b.getShort(record + 10) & 0xFFFF;
                if (strings + offset + length > name.offset + name.length) continue;
                byte[] raw = new byte[length];
                b.get(strings + offset, raw);
                String decoded = platform == 1
                        ? new String(raw, StandardCharsets.ISO_8859_1)
                        : new String(raw, StandardCharsets.UTF_16BE);
                values.put(id, decoded);
                ranks.put(id, rank);
            }
            String family = key(values.get(1));
            String subfamily = key(values.get(2));
            String postScript = key(values.get(6));
            if (postScript.isEmpty()) postScript = key(values.get(4));
            if (family.isEmpty() && postScript.isEmpty()) return null;
            return new Identity(postScript, family, subfamily);
        }

        private static int nameRank(int platform, int encoding, int language) {
            if (platform == 3 && encoding == 1 && language == 0x409) return 0;
            if (platform == 0) return 1;
            if (platform == 3 && encoding == 1) return 2;
            if (platform == 3 && encoding == 10 && language == 0x409) return 3;
            if (platform == 1 && language == 0) return 4;
            return 5;
        }

        boolean matches(Identity other) {
            if (!postScriptKey.isEmpty() && postScriptKey.equals(other.postScriptKey)) return true;
            return !familyKey.isEmpty() && familyKey.equals(other.familyKey)
                    && subfamilyKey.equals(other.subfamilyKey);
        }

        /** Lowercase alphanumerics only, subset prefix (six capitals plus '+') dropped. */
        private static String key(String value) {
            if (value == null) return "";
            String name = value.trim();
            if (name.length() > 7 && name.charAt(6) == '+') {
                boolean subset = true;
                for (int i = 0; i < 6; i++) {
                    char c = name.charAt(i);
                    if (c < 'A' || c > 'Z') {
                        subset = false;
                        break;
                    }
                }
                if (subset) name = name.substring(7);
            }
            StringBuilder out = new StringBuilder(name.length());
            for (int i = 0; i < name.length(); ) {
                int cp = name.codePointAt(i);
                if (Character.isLetterOrDigit(cp)) out.appendCodePoint(cp);
                i += Character.charCount(cp);
            }
            return out.toString().toLowerCase(Locale.ROOT);
        }
    }
}
