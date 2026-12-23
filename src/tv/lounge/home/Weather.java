package tv.lounge.home;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Weather for where the TV is. The approximate location (city level) comes from
 * the TV's internet address and is kept for a day; the forecast comes from
 * Open-Meteo. Both are free and need no account. Runs off the main thread.
 */
final class Weather {

    static final class Hour {
        String time;      // "2026-12-22T21:00", local to the place
        int temp;
        int code;
        boolean day;
    }

    static final class Report {
        String city;
        int temp, high, low, code;
        boolean day;
        final List<Hour> next = new ArrayList<>();
    }

    private static final long LOCATION_TTL = 24L * 60 * 60 * 1000;

    static Report fetch(Context context) throws Exception {
        SharedPreferences prefs = context.getSharedPreferences("home", Context.MODE_PRIVATE);
        double lat, lon;
        String city;
        if (System.currentTimeMillis() - prefs.getLong("loc_at", 0) < LOCATION_TTL && prefs.contains("loc_city")) {
            lat = Double.longBitsToDouble(prefs.getLong("loc_lat", 0));
            lon = Double.longBitsToDouble(prefs.getLong("loc_lon", 0));
            city = prefs.getString("loc_city", "");
        } else {
            JSONObject loc;
            try {
                loc = new JSONObject(get("https://ipapi.co/json/"));
                lat = loc.getDouble("latitude");
                lon = loc.getDouble("longitude");
                city = loc.optString("city", "");
            } catch (Exception first) {
                loc = new JSONObject(get("https://ipwho.is/"));
                lat = loc.getDouble("latitude");
                lon = loc.getDouble("longitude");
                city = loc.optString("city", "");
            }
            prefs.edit()
                    .putLong("loc_at", System.currentTimeMillis())
                    .putLong("loc_lat", Double.doubleToRawLongBits(lat))
                    .putLong("loc_lon", Double.doubleToRawLongBits(lon))
                    .putString("loc_city", city)
                    .apply();
        }

        String url = String.format(Locale.ROOT,
                "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                        + "&current=temperature_2m,weather_code,is_day"
                        + "&hourly=temperature_2m,weather_code,is_day"
                        + "&daily=temperature_2m_max,temperature_2m_min,sunrise,sunset"
                        + "&timezone=auto&forecast_days=2", lat, lon);
        JSONObject w = new JSONObject(get(url));
        JSONObject cur = w.getJSONObject("current");
        Report r = new Report();
        r.city = city;
        r.temp = (int) Math.round(cur.getDouble("temperature_2m"));
        r.code = cur.getInt("weather_code");
        r.day = cur.optInt("is_day", 1) == 1;
        JSONObject daily = w.getJSONObject("daily");
        r.high = (int) Math.round(daily.getJSONArray("temperature_2m_max").getDouble(0));
        r.low = (int) Math.round(daily.getJSONArray("temperature_2m_min").getDouble(0));
        // Sunrise and sunset ("2026-12-22T06:52", local time), kept as minutes past midnight.
        // Home uses them for its light (day) and dark (night) look; saved so the right look
        // is known at power-on, before the weather has loaded.
        int rise = minutes(daily.optJSONArray("sunrise")), set = minutes(daily.optJSONArray("sunset"));
        if (rise >= 0 && set > rise) prefs.edit().putInt("sun_rise", rise).putInt("sun_set", set).apply();

        JSONObject hourly = w.getJSONObject("hourly");
        JSONArray times = hourly.getJSONArray("time");
        JSONArray temps = hourly.getJSONArray("temperature_2m");
        JSONArray codes = hourly.getJSONArray("weather_code");
        JSONArray days = hourly.getJSONArray("is_day");
        String nowHour = cur.getString("time").substring(0, 13); // "2026-12-22T19"
        int start = -1;
        for (int i = 0; i < times.length(); i++) {
            if (times.getString(i).startsWith(nowHour)) { start = i; break; }
        }
        if (start >= 0) {
            for (int step = 2; step <= 6; step += 2) {
                int i = start + step;
                if (i >= times.length()) break;
                Hour h = new Hour();
                h.time = times.getString(i);
                h.temp = (int) Math.round(temps.getDouble(i));
                h.code = codes.getInt(i);
                h.day = days.optInt(i, 1) == 1;
                r.next.add(h);
            }
        }
        return r;
    }

    private static int minutes(JSONArray a) {
        try {
            String t = a.getString(0);
            return Integer.parseInt(t.substring(11, 13)) * 60 + Integer.parseInt(t.substring(14, 16));
        } catch (Exception e) {
            return -1;
        }
    }

    /** Daytime by the saved sunrise and sunset; 07:00 to 18:30 until the first forecast. */
    static boolean isDaytime(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("home", Context.MODE_PRIVATE);
        java.util.Calendar now = java.util.Calendar.getInstance();
        int m = now.get(java.util.Calendar.HOUR_OF_DAY) * 60 + now.get(java.util.Calendar.MINUTE);
        return m >= prefs.getInt("sun_rise", 7 * 60) && m < prefs.getInt("sun_set", 18 * 60 + 30);
    }

    /** Plain words for a WMO weather code. */
    static String describe(int code) {
        if (code == 0) return "Clear";
        if (code <= 2) return "Partly cloudy";
        if (code == 3) return "Cloudy";
        if (code == 45 || code == 48) return "Foggy";
        if (code >= 51 && code <= 57) return "Drizzle";
        if ((code >= 61 && code <= 67) || (code >= 80 && code <= 82)) return "Raining";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "Snowing";
        if (code >= 95) return "Thunderstorms";
        return "Mixed weather";
    }

    static int icon(int code, boolean day) {
        if (code == 0) return day ? R.drawable.w_sun : R.drawable.w_moon;
        if (code <= 2) return day ? R.drawable.w_partly : R.drawable.w_moon;
        if (code == 3) return R.drawable.w_cloud;
        if (code == 45 || code == 48) return R.drawable.w_fog;
        if ((code >= 51 && code <= 67) || (code >= 80 && code <= 82)) return R.drawable.w_rain;
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return R.drawable.w_snow;
        if (code >= 95) return R.drawable.w_storm;
        return R.drawable.w_cloud;
    }

    private static String get(String address) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(address).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", "LoungeHome/1.0");
        c.setRequestProperty("Accept", "application/json");
        try {
            if (c.getResponseCode() != 200) throw new IllegalStateException("HTTP " + c.getResponseCode());
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[4096];
                int n;
                while ((n = in.read(chunk)) > 0) buf.write(chunk, 0, n);
                return new String(buf.toByteArray(), StandardCharsets.UTF_8);
            }
        } finally {
            c.disconnect();
        }
    }
}
