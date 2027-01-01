package tv.lounge.home;

import java.time.LocalDate;

/** Desktop checks for Holidays, the greeting for each special day of any year. Run by tools/test-units.ps1. */
public class HolidaysTest {
    static int failures;

    static void is(String date, String want) {
        LocalDate d = LocalDate.parse(date);
        Holidays.Day day = Holidays.on(d.getYear(), d.getMonthValue(), d.getDayOfMonth());
        String got = day == null ? null : day.words;
        that(want == null ? got == null : want.equals(got), date + " " + got + " (wanted " + want + ")");
    }

    static void that(boolean ok, String what) {
        if (!ok) failures++;
        System.out.println((ok ? "PASS " : "FAIL ") + what);
    }

    public static void main(String[] args) {
        // The same day every year.
        is("2027-01-01", "Happy New Year");
        is("2041-01-01", "Happy New Year");
        is("2027-02-14", "Happy Valentine\u2019s Day");
        is("2027-05-01", "Happy Workers\u2019 Day");
        is("2027-05-27", "Happy Children\u2019s Day");
        is("2027-06-12", "Happy Democracy Day");
        is("2027-10-01", "Happy Independence Day");
        is("2027-12-25", "Merry Christmas");
        is("2027-12-26", "Happy Boxing Day");
        is("2027-12-31", "Happy New Year\u2019s Eve");
        // Easter and the days that follow from it.
        is("2024-03-31", "Happy Easter");
        is("2025-04-20", "Happy Easter");
        is("2026-04-05", "Happy Easter");
        is("2027-03-28", "Happy Easter");
        is("2027-03-29", "Happy Easter");
        is("2027-03-26", "Blessed Good Friday");
        is("2038-04-25", "Happy Easter"); // the latest Easter can be
        is("2027-03-07", "Happy Mother\u2019s Day");
        is("2027-06-20", "Happy Father\u2019s Day");
        // The days kept in past years.
        for (String d : new String[]{"2021-05-13", "2022-05-02", "2023-04-21", "2024-04-10", "2025-03-30", "2026-03-20",
                "2022-07-09", "2023-06-28", "2024-06-16", "2025-06-06", "2026-05-27"}) is(d, "Eid Mubarak");
        is("2024-09-16", "Happy Maulud");
        is("2025-09-05", "Happy Maulud");
        // Ordinary days keep the time-of-day greeting.
        is("2027-01-02", null);
        is("2027-08-10", null);
        // Every year for decades has each moving day, so nothing runs out.
        boolean all = true;
        for (int y = 2027; y <= 2070; y++) {
            int eid = 0, easter = 0, maulud = 0;
            for (LocalDate d = LocalDate.of(y, 1, 1); d.getYear() == y; d = d.plusDays(1)) {
                Holidays.Day day = Holidays.on(y, d.getMonthValue(), d.getDayOfMonth());
                if (day == null) continue;
                if (day.words.equals("Eid Mubarak")) eid++;
                if (day.words.equals("Happy Easter")) easter++;
                if (day.words.equals("Happy Maulud")) maulud++;
            }
            if (eid < 2 || easter < 1 || maulud < 1) { all = false; System.out.println("  " + y + ": " + eid + " " + easter + " " + maulud); }
        }
        that(all, "every year from 2027 to 2070 has its Eids, Easter and Maulud");
        that(Holidays.on(2027, 1, 1).colours != null, "New Year has confetti");
        that(Holidays.on(2027, 3, 26).colours == null, "Good Friday has none");
        that(Holidays.on(2500, 1, 1) != null && Holidays.on(2500, 8, 10) == null, "a clock set past the Islamic tables is harmless");
        if (failures > 0) { System.out.println(failures + " failed"); System.exit(1); }
        System.out.println("test-holidays: all passed");
    }
}
