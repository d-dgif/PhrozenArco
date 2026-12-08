package com.arco.handy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** AlarmManager 定时唤醒，服务被杀后拉起（保活第 2 层） */
public class ArcoWatchdog extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        PrintService.startFromPrefs(c);
    }
}
