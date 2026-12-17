package app.pantrio;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Home-screen widget: food expiring in the next 7 days. Data comes from the page (Bridge.setWidget). */
public class PantrioWidget extends AppWidgetProvider {
    static final String KEY = "widget";

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) m.updateAppWidget(id, build(c));
    }

    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        int[] ids = m.getAppWidgetIds(new ComponentName(c, PantrioWidget.class));
        for (int id : ids) m.updateAppWidget(id, build(c));
    }

    private static long parse(String s) {
        try {
            SimpleDateFormat f = new SimpleDateFormat("dd-MM-yyyy", Locale.US);
            f.setLenient(false);
            return f.parse(s).getTime();
        } catch (Exception e) {
            return -1;
        }
    }

    private static RemoteViews build(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
        JSONObject o;
        try {
            o = new JSONObject(c.getSharedPreferences(ReminderReceiver.PREFS, Context.MODE_PRIVATE).getString(KEY, "{}"));
        } catch (Exception e) {
            o = new JSONObject();
        }
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        long today = cal.getTimeInMillis();
        List<long[]> order = new ArrayList<>();
        List<String> lines = new ArrayList<>();
        JSONArray items = o.optJSONArray("items");
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                long t = parse(it.optString("e"));
                if (t < 0) continue;
                int d = (int) Math.round((t - today) / 86400000.0);
                if (d > 7) continue;
                String when = d < 0 ? o.optString("expired") : d == 0 ? o.optString("today")
                        : d == 1 ? o.optString("tomorrow") : o.optString("inD").replace("{n}", String.valueOf(d));
                order.add(new long[]{d, lines.size()});
                lines.add(it.optString("n") + " · " + when);
            }
        }
        Collections.sort(order, (a, b) -> Long.compare(a[0], b[0]));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < order.size() && i < 6; i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(lines.get((int) order.get(i)[1]));
        }
        v.setTextViewText(R.id.w_title, o.optString("title", "Pantrio"));
        v.setTextViewText(R.id.w_body, sb.length() > 0 ? sb.toString() : o.optString("empty", ""));
        Intent open = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        v.setOnClickPendingIntent(R.id.w_root, PendingIntent.getActivity(c, 200, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
        return v;
    }
}
