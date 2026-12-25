package com.nexora.messages;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;

/** Nexora app se aane wala message (Intent broadcast). Internet ya WiFi ki zaroorat nahi. */
public class NexoraReceiver extends BroadcastReceiver {
    public static final Object LOCK = new Object();
    public static final String ACTION = "com.nexora.messages.NEXORA_SEND";
    static final String CH = "nexora_msgs2";

    static String norm(String k) { return k == null ? "" : k.trim().toUpperCase(); }

    static String cleanSender(String s) {
        s = s == null ? "" : s.trim();
        if (!s.toLowerCase().startsWith("nexora")) s = "Nexora";   // sender hamesha Nexora se shuru
        if (s.length() > 40) s = s.substring(0, 40);
        return s;
    }

    @Override
    public void onReceive(Context c, Intent i) {
        try {
            if (i == null || !ACTION.equals(i.getAction())) return;
            String key = norm(i.getStringExtra("key"));
            String text = i.getStringExtra("text");
            SharedPreferences sp = c.getSharedPreferences("nx", Context.MODE_PRIVATE);
            String mine = sp.getString("key", "");
            if (mine.length() == 0 || !mine.equals(key)) return;          // key match nahi: ignore
            if (text == null || text.trim().length() == 0) return;
            String sender = cleanSender(i.getStringExtra("sender"));

            synchronized (LOCK) {
                JSONArray q = new JSONArray(sp.getString("q", "[]"));
                JSONObject o = new JSONObject();
                o.put("s", sender);
                o.put("t", text);
                o.put("ts", System.currentTimeMillis());
                q.put(o);
                while (q.length() > 200) q.remove(0);
                sp.edit().putString("q", q.toString()).commit();
            }
            MainActivity a = MainActivity.live;
            if (a != null && MainActivity.fg) { a.drain(); return; }       // app khuli hai: app ke andar popup
            notifyNative(c, sender, text);                                  // band/background: asli notification
        } catch (Exception e) { /* ignore */ }
    }

    static Bitmap avatar(String name) {
        int sz = 128;
        Bitmap b = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        int[] cols = {0xFF81C995, 0xFFA8C7FA, 0xFFF6AEA9, 0xFFFDD663, 0xFFD7AEFB};
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(cols[Math.abs(name.hashCode()) % cols.length]);
        cv.drawCircle(sz / 2f, sz / 2f, sz / 2f, p);
        p.setColor(0xFF1C2023);
        p.setTextSize(sz * 0.5f);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextAlign(Paint.Align.CENTER);
        String l = name.length() > 0 ? name.substring(0, 1).toUpperCase() : "N";
        cv.drawText(l, sz / 2f, sz / 2f - (p.descent() + p.ascent()) / 2f, p);
        return b;
    }

    static void notifyNative(Context c, String sender, String text) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH, "Messages", NotificationManager.IMPORTANCE_HIGH);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            nm.createNotificationChannel(ch);
        }
        int nid = (int) (System.currentTimeMillis() & 0x7fffffff);
        Intent open = new Intent(c, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent rd = new Intent(c, AlarmReceiver.class);
        rd.setAction(AlarmReceiver.ACTION_READ);
        rd.putExtra("nid", nid);
        PendingIntent pr = PendingIntent.getBroadcast(c, nid, rd, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(c, CH) : new Notification.Builder(c);
        b.setSmallIcon(R.drawable.ic_stat_msg)
         .setLargeIcon(avatar(sender))
         .setContentTitle(sender)
         .setContentText(text)
         .setStyle(new Notification.BigTextStyle().bigText(text))
         .setAutoCancel(true)
         .setVisibility(Notification.VISIBILITY_PUBLIC)
         .setCategory(Notification.CATEGORY_MESSAGE)
         .setContentIntent(pi)
         .addAction(new Notification.Action.Builder((android.graphics.drawable.Icon) null, "Mark as read", pr).build());
        if (Build.VERSION.SDK_INT < 26) b.setPriority(Notification.PRIORITY_HIGH);
        nm.notify(nid, b.build());
    }

    /** Delay ke baad notification (app band ho tab bhi). Sirf "Nexora..." naam ke liye. */
    static void schedule(Context c, int id, String sender, String text, long ms) {
        try {
            if (sender == null || !sender.trim().toLowerCase().startsWith("nexora") || ms <= 0) return;
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent in = new Intent(c, AlarmReceiver.class);
            in.setAction(AlarmReceiver.ACTION_ALARM);
            in.putExtra("sender", cleanSender(sender));
            in.putExtra("text", text);
            PendingIntent pi = PendingIntent.getBroadcast(c, id, in, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            long at = System.currentTimeMillis() + ms;
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.set(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Exception e) { /* ignore */ }
    }

    static void cancel(Context c, int id) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent in = new Intent(c, AlarmReceiver.class);
            in.setAction(AlarmReceiver.ACTION_ALARM);
            PendingIntent pi = PendingIntent.getBroadcast(c, id, in, PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            if (pi != null) { am.cancel(pi); pi.cancel(); }
        } catch (Exception e) { /* ignore */ }
    }
}
