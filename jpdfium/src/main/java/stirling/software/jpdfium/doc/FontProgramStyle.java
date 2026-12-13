package stirling.software.jpdfium.doc;

/**
 * Style evidence read from an embedded font program itself, used to check
 * whether a FontDescriptor's bold/italic claims are backed by the program.
 *
 * <p>The descriptor is what a renderer synthesizes from: a {@code ForceBold}
 * flag on a regular program makes the renderer embolden regular glyphs
 * (faux bold), and an italic flag/angle on an upright program makes it shear
 * them (faux italic). PDFium reports the descriptor claims, so the auditor
 * compares them against the program here instead of trusting the claims.
 *
 * <p>Evidence is deliberately conservative. For glyf-based and OpenType/CFF
 * programs (sfnt wrapper) a style verdict requires the OS/2 table; its
 * weight/selection bits are then combined with any bold/italic indicator
 * in {@code head} macStyle or {@code post} italic angle. OS/2 is required
 * because subsetters that strip it also zero {@code head.macStyle}, so
 * head/post-only evidence cannot prove a program is upright or regular.
 * For a raw CFF program
 * there is no weight field and slanted outlines cannot be distinguished
 * from baked-in italics, so bold is always unknown and italic is only
 * known when the FontMatrix carries a shear. Unknown evidence never
 * produces a synthetic-style verdict, so unparseable, stripped, Type 1 and
 * oversized programs are reported as not synthetic rather than misjudged.
 */
final class FontProgramStyle {

    private FontProgramStyle() {}

    /** Bold/italic evidence from a program; unknown axes are not evidence of absence. */
    record Style(boolean boldKnown, boolean bold, boolean italicKnown, boolean italic) {
        static Style unknown() {
            return new Style(false, false, false, false);
        }
    }

    /**
     * Descriptor claim: the ForceBold flag. PDFium's reported weight is
     * deliberately not a claim: it is a StemV-derived estimate (regular
     * italics in the test corpus report 610-2140) and the PDF descriptor
     * has no weight entry of its own.
     */
    static boolean claimsBold(int descriptorFlags) {
        return descriptorFlags >= 0 && (descriptorFlags & PdfFontAuditor.FLAG_FORCE_BOLD) != 0;
    }

    /** Descriptor claim: the Italic flag, or a non-zero ItalicAngle. */
    static boolean claimsItalic(int descriptorFlags, int descriptorItalicAngle) {
        return descriptorItalicAngle != 0
                || (descriptorFlags >= 0 && (descriptorFlags & PdfFontAuditor.FLAG_ITALIC) != 0);
    }

    /** True when the descriptor claims bold but the program itself is not bold. */
    static boolean syntheticBold(byte[] program, int descriptorFlags) {
        Style style = fromProgram(program);
        return claimsBold(descriptorFlags) && style.boldKnown() && !style.bold();
    }

    /** True when the descriptor claims italic but the program itself is not italic. */
    static boolean syntheticItalic(byte[] program, int descriptorFlags, int descriptorItalicAngle) {
        Style style = fromProgram(program);
        return claimsItalic(descriptorFlags, descriptorItalicAngle)
                && style.italicKnown()
                && !style.italic();
    }

    static Style fromProgram(byte[] program) {
        if (program == null || program.length < 4) return Style.unknown();
        int scaler = i32(program, 0);
        if (scaler == 0x00010000 || scaler == 0x4f54544f || scaler == 0x74727565) {
            return fromSfnt(program, 0);
        }
        if (scaler == 0x74746366) { // 'ttcf': first face follows the TTC header
            if (program.length < 16) return Style.unknown();
            return fromSfnt(program, i32(program, 12));
        }
        if (program[0] == 1 && program[1] == 0) return fromCff(program);
        return Style.unknown();
    }

    private static Style fromSfnt(byte[] program, int base) {
        if (base < 0 || base + 12 > program.length) return Style.unknown();
        int numTables = u16(program, base + 4);
        if (numTables <= 0 || numTables > 512) return Style.unknown();
        Integer os2 = null;
        Integer head = null;
        Integer post = null;
        for (int i = 0; i < numTables; i++) {
            int entry = base + 12 + i * 16;
            if (entry + 16 > program.length) return Style.unknown();
            String tag = tag(program, entry);
            int offset = i32(program, entry + 8);
            int length = i32(program, entry + 12);
            if (offset < 0 || length < 0 || offset > program.length) continue;
            int available = Math.min(length, program.length - offset);
            switch (tag) {
                case "OS/2" -> {
                    if (available >= 64) os2 = offset;
                }
                case "head" -> {
                    if (available >= 46) head = offset;
                }
                case "post" -> {
                    if (available >= 8) post = offset;
                }
                default -> {
                    // Other tables carry no style verdict here.
                }
            }
        }
        boolean bold = false;
        boolean italic = false;
        if (os2 != null) {
            int weight = u16(program, os2 + 4);
            int fsSelection = u16(program, os2 + 62);
            bold |= weight >= 600 || (fsSelection & 0x20) != 0;
            italic |= (fsSelection & 0x1) != 0;
        }
        if (head != null) {
            int macStyle = u16(program, head + 44);
            bold |= (macStyle & 0x1) != 0;
            italic |= (macStyle & 0x2) != 0;
        }
        if (post != null) {
            int angle = i32(program, post + 4);
            italic |= Math.abs(angle) >= 0x10000;
        }
        return new Style(os2 != null, bold, os2 != null, italic);
    }

    /**
     * Raw CFF: only a sheared FontMatrix proves an oblique transform. The
     * absence of one proves nothing, because a true italic bakes its slant
     * into the charstrings instead.
     */
    private static Style fromCff(byte[] program) {
        double[] matrix = cffTopDictFontMatrix(program);
        if (matrix == null || matrix.length < 6 || matrix[3] == 0) return Style.unknown();
        double shear = Math.abs(matrix[2] / matrix[3]);
        return shear > 0.01
                ? new Style(false, false, true, true)
                : Style.unknown();
    }

    /** The Top DICT FontMatrix operands, or null when absent or malformed. */
    private static double[] cffTopDictFontMatrix(byte[] program) {
        int pos = (program[2] & 0xff);
        if (pos < 4 || pos > program.length) return null;
        int[] afterName = skipIndex(program, pos);
        if (afterName == null) return null;
        int[] afterTopDict = skipIndex(program, afterName[0]);
        if (afterTopDict == null) return null;
        int start = afterTopDict[1];
        int end = afterTopDict[0];
        double[] operands = new double[6];
        int operandCount = 0;
        double[] result = null;
        int i = start;
        while (i < end) {
            int b0 = program[i] & 0xff;
            if (b0 <= 21) {
                int operator = b0;
                if (b0 == 12) {
                    if (++i >= end) return result;
                    operator = 1200 + (program[i] & 0xff);
                }
                if (operator == 1207 && operandCount >= 6) { // 12 7 FontMatrix
                    result = java.util.Arrays.copyOf(operands, 6);
                }
                operandCount = 0;
                i++;
            } else {
                double[] number = cffNumber(program, i, end);
                if (number == null) return result;
                if (operandCount < operands.length) operands[operandCount] = number[0];
                operandCount++;
                i += (int) number[1];
            }
        }
        return result;
    }

    /** Returns {offset after the INDEX, offset of the first object}. */
    private static int[] skipIndex(byte[] program, int pos) {
        if (pos + 2 > program.length) return null;
        int count = u16(program, pos);
        if (count == 0) {
            int next = pos + 2;
            return next <= program.length ? new int[] {next, next} : null;
        }
        if (pos + 3 > program.length) return null;
        int offSize = program[pos + 2] & 0xff;
        if (offSize < 1 || offSize > 4) return null;
        int offsetsStart = pos + 3;
        int dataStart = offsetsStart + (count + 1) * offSize;
        if (dataStart > program.length) return null;
        int first = u16n(program, offsetsStart, offSize) - 1;
        int last = u16n(program, offsetsStart + count * offSize, offSize) - 1;
        int firstOffset = dataStart + first;
        int dataEnd = dataStart + last;
        if (first < 0 || last < first || dataEnd > program.length) return null;
        return new int[] {dataEnd, firstOffset};
    }

    /** Decodes one DICT number at {@code pos}; returns {value, bytes consumed} or null. */
    private static double[] cffNumber(byte[] program, int pos, int end) {
        int b0 = program[pos] & 0xff;
        if (b0 >= 32 && b0 <= 246) return new double[] {b0 - 139, 1};
        if (b0 >= 247 && b0 <= 250) {
            if (pos + 1 >= end) return null;
            return new double[] {(b0 - 247) * 256 + (program[pos + 1] & 0xff) + 108, 2};
        }
        if (b0 >= 251 && b0 <= 254) {
            if (pos + 1 >= end) return null;
            return new double[] {-(b0 - 251) * 256 - (program[pos + 1] & 0xff) - 108, 2};
        }
        if (b0 == 28) {
            if (pos + 2 >= end) return null;
            return new double[] {(short) ((program[pos + 1] & 0xff) << 8 | (program[pos + 2] & 0xff)), 3};
        }
        if (b0 == 29) {
            if (pos + 4 >= end) return null;
            return new double[] {i32(program, pos + 1), 5};
        }
        if (b0 == 255) {
            if (pos + 4 >= end) return null;
            return new double[] {i32(program, pos + 1) / 65536.0, 5};
        }
        if (b0 == 30) {
            StringBuilder digits = new StringBuilder();
            int i = pos + 1;
            while (true) {
                if (i >= end) return null;
                int packed = program[i] & 0xff;
                for (int nibble : new int[] {(packed >> 4) & 0xf, packed & 0xf}) {
                    switch (nibble) {
                        case 15 -> {
                            try {
                                return new double[] {Double.parseDouble(digits.toString()), i - pos + 1};
                            } catch (NumberFormatException e) {
                                return null;
                            }
                        }
                        case 10 -> digits.append('.');
                        case 11 -> digits.append('E');
                        case 12 -> digits.append("E-");
                        case 14 -> digits.append('-');
                        case 13 -> {
                            return null;
                        }
                        default -> digits.append((char) ('0' + nibble));
                    }
                }
                i++;
            }
        }
        return null;
    }

    private static String tag(byte[] bytes, int offset) {
        return new String(bytes, offset, 4, java.nio.charset.StandardCharsets.US_ASCII);
    }

    private static int u16(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) << 8 | (bytes[offset + 1] & 0xff);
    }

    private static int u16n(byte[] bytes, int offset, int size) {
        int value = 0;
        for (int i = 0; i < size; i++) value = value << 8 | (bytes[offset + i] & 0xff);
        return value;
    }

    private static int i32(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) << 24
                | (bytes[offset + 1] & 0xff) << 16
                | (bytes[offset + 2] & 0xff) << 8
                | (bytes[offset + 3] & 0xff);
    }
}
