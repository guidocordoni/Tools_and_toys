package pantrio.app;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;

/**
 * Daily check at about 9:00. The page sends what to check (see MainActivity.Bridge.setReminders):
 * expiring food (Pro users who turned alerts on) and the end date of a free trial.
 */
public class ReminderReceiver extends BroadcastReceiver {
    static final String PREFS = "pantrio";
    static final String KEY = "reminders";
    static final String CHANNEL = "expiry";
    private static final String ACTION_DAILY = "pantrio.app.DAILY";

    private static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, ReminderReceiver.class).setAction(ACTION_DAILY);
        return PendingIntent.getBroadcast(c, 1, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void schedule(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 9);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        if (cal.getTimeInMillis() <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1);
        am.setInexactRepeating(AlarmManager.RTC_WAKEUP, cal.getTimeInMillis(), AlarmManager.INTERVAL_DAY, alarmIntent(c));
    }

    static void cancel(Context c) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(alarmIntent(c));
    }

    static JSONObject load(Context c) {
        try {
            return new JSONObject(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "{}"));
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    static boolean hasWork(JSONObject o) {
        return o.optBoolean("on") || o.optString("trialEnd").length() > 0;
    }

    @Override
    public void onReceive(Context c, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            if (hasWork(load(c))) schedule(c);
            return;
        }
        check(c);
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

    private static long today() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    static void check(Context c) {
        JSONObject o = load(c);
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, "Pantrio", NotificationManager.IMPORTANCE_DEFAULT));
        if (Build.VERSION.SDK_INT >= 33
                && c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        long now = today();

        // 1) food expiring today, tomorrow or in 2 days (or already expired)
        if (o.optBoolean("on")) {
            JSONArray items = o.optJSONArray("items");
            List<String> parts = new ArrayList<>();
            if (items != null) {
                for (int i = 0; i < items.length(); i++) {
                    JSONObject it = items.optJSONObject(i);
                    if (it == null) continue;
                    long t = parse(it.optString("e"));
                    if (t < 0) continue;
                    int d = (int) Math.round((t - now) / 86400000.0);
                    if (d > 2) continue;
                    String when = d < 0 ? o.optString("expired")
                            : d == 0 ? o.optString("today")
                            : d == 1 ? o.optString("tomorrow")
                            : o.optString("inD").replace("{n}", String.valueOf(d));
                    parts.add(it.optString("n") + " (" + when + ")");
                }
            }
            if (!parts.isEmpty()) {
                post(c, nm, 100, o.optString("title").replace("{n}", String.valueOf(parts.size())), TextUtils.join(", ", parts));
            }
        }

        // 2) free trial ending in 1-3 days: one alert per trial
        String te = o.optString("trialEnd");
        long t = parse(te);
        if (t > 0) {
            int d = (int) Math.round((t - now) / 86400000.0);
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (d >= 1 && d <= 3 && !te.equals(sp.getString("trialNotified", ""))) {
                post(c, nm, 101, o.optString("trTitle").replace("{n}", String.valueOf(d)), o.optString("trBody"));
                sp.edit().putString("trialNotified", te).apply();
            }
        }
    }

    private static void post(Context c, NotificationManager nm, int id, String title, String text) {
        Intent open = new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build();
        nm.notify(id, n);
    }
}
