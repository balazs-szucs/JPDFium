package stirling.software.jpdfium.fuzz;

import stirling.software.jpdfium.model.ImageFormat;

/** Deterministic input hashing and image signature checks shared by Jazzer targets. */
final class FuzzHash {

    private FuzzHash() {}

    static int fnv1a(byte[] data) {
        int h = 0x811c9dc5;
        int head = Math.min(data.length, 128);
        for (int i = 0; i < head; i++) {
            h ^= data[i] & 0xFF;
            h *= 0x01000193;
        }
        int tailStart = Math.max(head, data.length - 64);
        for (int i = tailStart; i < data.length; i++) {
            h ^= data[i] & 0xFF;
            h *= 0x01000193;
        }
        return h;
    }

    static boolean hasImageMagic(ImageFormat format, byte[] b) {
        if (b == null || b.length < 4) {
            return false;
        }
        return switch (format) {
            case PNG -> u8(b, 0) == 0x89 && u8(b, 1) == 'P' && u8(b, 2) == 'N' && u8(b, 3) == 'G';
            case JPEG -> b.length >= 4 && u8(b, 0) == 0xFF && u8(b, 1) == 0xD8
                    && u8(b, b.length - 2) == 0xFF && u8(b, b.length - 1) == 0xD9;
            case BMP -> u8(b, 0) == 'B' && u8(b, 1) == 'M';
            case TIFF -> (u8(b, 0) == 'I' && u8(b, 1) == 'I' && u8(b, 2) == 42 && u8(b, 3) == 0)
                    || (u8(b, 0) == 'M' && u8(b, 1) == 'M' && u8(b, 2) == 0 && u8(b, 3) == 42);
            case WEBP -> b.length >= 12 && u8(b, 0) == 'R' && u8(b, 1) == 'I'
                    && u8(b, 2) == 'F' && u8(b, 3) == 'F'
                    && u8(b, 8) == 'W' && u8(b, 9) == 'E' && u8(b, 10) == 'B' && u8(b, 11) == 'P';
            case JPEG2000 -> (b.length >= 8 && u8(b, 0) == 0 && u8(b, 1) == 0 && u8(b, 2) == 0
                    && u8(b, 3) == 0x0C && u8(b, 4) == 'j' && u8(b, 5) == 'P'
                    && u8(b, 6) == ' ' && u8(b, 7) == ' ')
                    || (u8(b, 0) == 0xFF && u8(b, 1) == 0x4F && u8(b, 2) == 0xFF && u8(b, 3) == 0x51);
            default -> true;
        };
    }

    private static int u8(byte[] b, int off) {
        return b[off] & 0xFF;
    }
}
