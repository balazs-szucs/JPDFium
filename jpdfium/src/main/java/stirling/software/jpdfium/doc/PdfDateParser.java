package stirling.software.jpdfium.doc;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

/**
 * Parser for PDF date strings (ISO 32000-2 section 7.9.4), as carried by a
 * signature dictionary's /M entry.
 *
 * <p>The {@code D:} prefix and every field after the year are optional, and
 * the zone may be {@code Z}, {@code +HH'mm'} or {@code -HH'mm'} (writers also
 * emit {@code Z00'00'}, a missing trailing apostrophe, or an hour-only zone).
 * Missing fields take the specification defaults (month and day 1, time
 * midnight), so a truncated value such as {@code D:2026} parses to the start
 * of that year - the raw string stays available when the written precision
 * matters. A missing zone means local time, so only the wall-clock fields are
 * meaningful then; the offset reading is empty rather than an invented zone.
 * Anything malformed (a garbage string, month 13, an odd digit count) parses
 * to empty on both readings.
 */
final class PdfDateParser {

    private PdfDateParser() {}

    /** Wall-clock fields plus the zone offset, or {@code null} offset when the text carried none. */
    private record Parsed(LocalDateTime local, ZoneOffset offset) {}

    /** The /M reading with its zone applied; empty when the text has no zone or does not parse. */
    static Optional<OffsetDateTime> toOffsetDateTime(String text) {
        Parsed parsed = parse(text);
        if (parsed == null || parsed.offset() == null) return Optional.empty();
        return Optional.of(OffsetDateTime.of(parsed.local(), parsed.offset()));
    }

    /** The wall-clock fields exactly as written; empty when the text does not parse. */
    static Optional<LocalDateTime> toLocalDateTime(String text) {
        Parsed parsed = parse(text);
        return parsed == null ? Optional.empty() : Optional.of(parsed.local());
    }

    private static Parsed parse(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.startsWith("D:") || s.startsWith("d:")) s = s.substring(2);

        int digits = 0;
        while (digits < s.length() && Character.isDigit(s.charAt(digits))) digits++;
        if (digits < 4 || digits > 14 || digits % 2 != 0) return null;

        int year = field(s, 0, 4);
        int month = digits >= 6 ? field(s, 4, 2) : 1;
        int day = digits >= 8 ? field(s, 6, 2) : 1;
        int hour = digits >= 10 ? field(s, 8, 2) : 0;
        int minute = digits >= 12 ? field(s, 10, 2) : 0;
        int second = digits >= 14 ? field(s, 12, 2) : 0;

        LocalDateTime local;
        try {
            local = LocalDateTime.of(year, month, day, hour, minute, second);
        } catch (DateTimeException e) {
            return null;
        }
        try {
            return new Parsed(local, parseOffset(s.substring(digits)));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int field(String s, int offset, int length) {
        return Integer.parseInt(s.substring(offset, offset + length));
    }

    /** Zone part after the digit fields; {@code null} when absent, and malformed zones fail the parse. */
    private static ZoneOffset parseOffset(String zone) {
        String z = zone.replace("'", "").trim();
        if (z.isEmpty()) return null;
        if (z.equals("Z") || z.equals("z")) return ZoneOffset.UTC;

        int sign;
        String rest;
        char first = z.charAt(0);
        if (first == 'Z' || first == 'z') {
            sign = 1;
            rest = z.substring(1);
        } else if (first == '+' || first == '-') {
            sign = first == '-' ? -1 : 1;
            rest = z.substring(1);
        } else {
            throw new IllegalArgumentException("malformed PDF date zone: " + zone);
        }
        if ((rest.length() != 2 && rest.length() != 4) || !rest.chars().allMatch(Character::isDigit)) {
            throw new IllegalArgumentException("malformed PDF date zone: " + zone);
        }
        int hours = Integer.parseInt(rest.substring(0, 2));
        int minutes = rest.length() == 4 ? Integer.parseInt(rest.substring(2, 4)) : 0;
        try {
            return ZoneOffset.ofTotalSeconds(sign * (hours * 60 + minutes) * 60);
        } catch (DateTimeException e) {
            throw new IllegalArgumentException("malformed PDF date zone: " + zone, e);
        }
    }
}
