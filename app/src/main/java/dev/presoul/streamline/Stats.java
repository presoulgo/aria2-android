package dev.presoul.streamline;

import android.content.Context;
import android.content.SharedPreferences;
import org.json.JSONException;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/** Download totals kept across sessions: bytes and finished tasks per day, peak speed and time spent downloading. */
final class Stats {
    private Stats() {}
    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("stats", 0); }
    static String day(Date date) { return new SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(date); }
    static synchronized void add(Context c, long bytes, long speed, long activeMs, int completed) {
        SharedPreferences p = prefs(c);
        if (bytes <= 0 && activeMs <= 0 && completed == 0 && speed <= p.getLong("peak", 0)) return;
        JSONObject days;
        try { days = new JSONObject(p.getString("days", "{}")); } catch (JSONException e) { days = new JSONObject(); }
        try {
            String today = day(new Date());
            JSONObject d = days.optJSONObject(today);
            if (d == null) d = new JSONObject();
            days.put(today, d.put("bytes", d.optLong("bytes") + Math.max(bytes, 0)).put("done", d.optInt("done") + completed));
            List<String> keys = new ArrayList<>();
            for (Iterator<String> k = days.keys(); k.hasNext();) keys.add(k.next());
            Collections.sort(keys);
            for (int i = 0; i < keys.size() - 30; i++) days.remove(keys.get(i));
        } catch (JSONException ignored) {}
        p.edit().putLong("total", p.getLong("total", 0) + Math.max(bytes, 0))
            .putLong("peak", Math.max(p.getLong("peak", 0), speed))
            .putLong("activeMs", p.getLong("activeMs", 0) + Math.max(activeMs, 0))
            .putInt("completed", p.getInt("completed", 0) + completed)
            .putString("days", days.toString()).apply();
    }
}
