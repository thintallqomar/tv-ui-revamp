package tv.lounge.home;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.chrono.HijrahDate;
import java.time.temporal.ChronoField;

/**
 * The greeting for the special days kept in Nigeria, worked out for any year, so there is no
 * list to update: fixed dates, Easter and the days counted from it, and the Islamic days from
 * the Umm al-Qura calendar built into Android (its tables run to 2077).
 * Nigeria sets the Islamic days by sighting the moon, so the real day can be the one after the
 * calendar's: those greetings show on both.
 * A one-off holiday the government declares cannot be known here.
 * Plain Java with no Android types, so tools/test-units.ps1 checks it on the PC.
 */
final class Holidays {
    static final class Day {
        final String words;
        /** The confetti's colours, or null for a day that is not one for confetti. */
        final int[] colours;
        Day(String words, int... colours) {
            this.words = words;
            this.colours = colours.length == 0 ? null : colours;
        }
    }

    private static final int GOLD = 0xFFF5C451, WHITE = 0xFFFFFFFF, RED = 0xFFE5383B, GREEN = 0xFF1FA35B,
            BLUE = 0xFF4DA3FF, PINK = 0xFFFF7EB6;
    static final int[] PARTY = {GOLD, WHITE, RED, GREEN, BLUE, PINK};

    private Holidays() { }

    /** The special day on this date (month 1 to 12), or null on an ordinary one. */
    static Day on(int year, int month, int day) {
        LocalDate date = LocalDate.of(year, month, day);

        // The days that move come first: when one lands on a fixed day, it is the bigger one.
        try {
            HijrahDate h = HijrahDate.from(date);
            int hm = h.get(ChronoField.MONTH_OF_YEAR), hd = h.get(ChronoField.DAY_OF_MONTH);
            if ((hm == 10 && hd <= 2) || (hm == 12 && (hd == 10 || hd == 11))) return new Day("Eid Mubarak", GREEN, GOLD, WHITE);
            if (hm == 3 && (hd == 12 || hd == 13)) return new Day("Happy Maulud", GREEN, GOLD, WHITE);
        } catch (DateTimeException ignored) { } // a clock set past the calendar's tables

        long fromEaster = date.toEpochDay() - easter(year).toEpochDay();
        if (fromEaster == -2) return new Day("Blessed Good Friday");
        if (fromEaster == 0 || fromEaster == 1) return new Day("Happy Easter", GOLD, WHITE, PINK, BLUE);

        switch (month * 100 + day) {
            case 101: return new Day("Happy New Year", PARTY);
            case 214: return new Day("Happy Valentine\u2019s Day", RED, PINK, WHITE);
            case 501: return new Day("Happy Workers\u2019 Day", GREEN, WHITE, GOLD);
            case 527: return new Day("Happy Children\u2019s Day", PARTY);
            case 612: return new Day("Happy Democracy Day", GREEN, WHITE);
            case 1001: return new Day("Happy Independence Day", GREEN, WHITE);
            case 1225: return new Day("Merry Christmas", RED, GREEN, GOLD, WHITE);
            case 1226: return new Day("Happy Boxing Day", RED, GREEN, GOLD, WHITE);
            case 1231: return new Day("Happy New Year\u2019s Eve", PARTY);
            default:
        }
        if (fromEaster == -21) return new Day("Happy Mother\u2019s Day", PINK, WHITE, GOLD); // Mothering Sunday
        if (month == 6 && day >= 15 && day <= 21 && date.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return new Day("Happy Father\u2019s Day", BLUE, WHITE, GOLD);
        }
        return null;
    }

    /** Easter Sunday (the Gregorian computus, good for any year). */
    static LocalDate easter(int y) {
        int a = y % 19, b = y / 100, c = y % 100;
        int h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30;
        int l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7;
        int m = (a + 11 * h + 22 * l) / 451;
        int n = h + l - 7 * m + 114;
        return LocalDate.of(y, n / 31, n % 31 + 1);
    }
}
