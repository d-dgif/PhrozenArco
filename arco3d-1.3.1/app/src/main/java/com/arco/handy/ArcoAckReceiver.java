package com.arco.handy;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 点通知里的「知道了」：记住这次任务已确认，撤掉通知，不再重复响 */
public class ArcoAckReceiver extends BroadcastReceiver {

    static final String ACTION_ACK = "com.arco.handy.ACK";

    @Override
    public void onReceive(Context c, Intent i) {
        try {
            String host = i.getStringExtra("host");
            String key = i.getStringExtra("key");
            int id = i.getIntExtra("id", -1);
            if (host != null && key != null && key.length() > 0) {
                c.getSharedPreferences("arco", Context.MODE_PRIVATE)
                        .edit().putString("doneAck_" + host, key).apply();
            }
            if (id >= 0) {
                NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(id);
            }
        } catch (Exception ignore) { }
    }
}
