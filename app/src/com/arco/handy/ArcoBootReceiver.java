package com.arco.handy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 开机 / 覆盖安装后把打印监控拉起来（保活第 3 层） */
public class ArcoBootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        PrintService.startFromPrefs(c);
    }
}
