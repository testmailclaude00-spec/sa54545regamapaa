package com.nexora.messages;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** App ke andar ka apna receiver (exported nahi): delay wali notification aur "Mark as read". */
public class AlarmReceiver extends BroadcastReceiver {
    public static final String ACTION_ALARM = "com.nexora.messages.ALARM";
    public static final String ACTION_READ = "com.nexora.messages.MARK_READ";

    @Override
    public void onReceive(Context c, Intent i) {
        try {
            if (i == null) return;
            if (ACTION_READ.equals(i.getAction())) {
                NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(i.getIntExtra("nid", 0));
                return;
            }
            if (!ACTION_ALARM.equals(i.getAction())) return;
            if (MainActivity.fg) return;                       // app khuli hai: andar ka popup chalega
            String sender = i.getStringExtra("sender");
            String text = i.getStringExtra("text");
            if (sender == null || text == null) return;
            NexoraReceiver.notifyNative(c, NexoraReceiver.cleanSender(sender), text);
        } catch (Exception e) { /* ignore */ }
    }
}
