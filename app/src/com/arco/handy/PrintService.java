package com.arco.handy;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PendingIntent;
import android.app.Service;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * 前台服务：把多台打印机的打印进度分别同步到通知栏。
 * 每台机器一条独立通知（各自带进度条），打印结束/待机时自动撤掉那一条。
 * 由 MainActivity 在进入设备页或检测到打印时启动；全部空闲后自动退出。
 */
public class PrintService extends Service {

    static final String CH = "arco_print";
    static final String CH_DONE = "arco_done";
    static final int ID_CHECK = 1000;
    static final int BASE_ID = 2000;      // 进度通知：BASE_ID + hash%200
    static final int BASE_DONE = 2400;    // 结束通知

    static class M {
        String name;
        String host;
        String user = "";
        String pass = "";
        String lastText = "";
        int lastPct = -1;
        boolean doneShown = false;
        String state = "";   // 最近一次成功读到的状态
        String pendKey = ""; // 本条结束通知对应的任务标识
        int fails = 0;
        int id, idDone;
    }

    final ArrayList<M> list = new ArrayList<M>();
    final Map<String, M> byHost = new HashMap<String, M>();
    ScheduledExecutorService sched;
    NotificationManager nm;
    volatile boolean fg = false;
    long deadSince = 0;
    PowerManager.WakeLock wl;

    @Override
    public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        makeChannel(this);
    }

    static void makeChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager m = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        NotificationChannel ch = new NotificationChannel(CH, "打印进度", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        ch.setSound(null, null);
        ch.enableVibration(false);
        m.createNotificationChannel(ch);

        // 完成/出错/取消单独走一条会响的渠道，进度条那条保持安静
        NotificationChannel done = new NotificationChannel(CH_DONE, "打印完成提醒",
                NotificationManager.IMPORTANCE_HIGH);
        done.setShowBadge(true);
        done.enableVibration(true);
        done.setVibrationPattern(new long[]{0, 300, 150, 300, 150, 400});
        done.enableLights(true);
        m.createNotificationChannel(done);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) merge(intent.getStringExtra("printers"));
        if (list.isEmpty()) loadFromPrefs();
        if (list.isEmpty()) { stopSelf(); return START_NOT_STICKY; }
        if (sched == null) {
            // 先占住前台身份：一旦退到后台，普通后台服务会被冻结、连不上网
            try {
                startForeground(ID_CHECK, buildRaw("正在连接打印机…", "后台监控启动中", 0, true, false));
                fg = true;
            } catch (Exception ignore) { }
            sched = Executors.newSingleThreadScheduledExecutor();
            sched.scheduleWithFixedDelay(new Runnable() {
                public void run() { try { tick(); } catch (Exception ignore) { } }
            }, 0, 5, TimeUnit.SECONDS);
        }
        armWatchdog();
        armJob();
        return START_STICKY;
    }

    /** 更新机器列表（保持已有对象的进度缓存） */
    void merge(String json) {
        if (json == null) return;
        try {
            JSONArray a = new JSONArray(json);
            synchronized (list) {
                ArrayList<String> seen = new ArrayList<String>();
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    String h = o.optString("host", "");
                    String n = o.optString("name", "Arco");
                    if (h.length() == 0) continue;
                    seen.add(h);
                    M m = byHost.get(h);
                    if (m == null) {
                        m = new M();
                        m.host = h;
                        int k = Math.abs(h.hashCode()) % 200;
                        m.id = BASE_ID + k;
                        m.idDone = BASE_DONE + k;
                        byHost.put(h, m);
                        list.add(m);
                    }
                    m.name = n;
                    m.user = o.optString("user", "");
                    m.pass = o.optString("pass", "");
                }
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (!seen.contains(list.get(i).host)) {
                        byHost.remove(list.get(i).host);
                        list.remove(i);
                    }
                }
            }
        } catch (Exception ignore) { }
    }

    @Override
    public void onDestroy() {
        if (sched != null) { sched.shutdownNow(); sched = null; }
        super.onDestroy();
    }

    void tick() {
        ArrayList<M> snapshot;
        synchronized (list) { snapshot = new ArrayList<M>(list); }
        if (snapshot.isEmpty()) { stopSelf(); return; }

        int active = 0;
        boolean allKnown = true;
        for (M m : snapshot) {
            try {
                if (step(m)) active++;
                m.fails = 0;
            } catch (Exception e) {
                // 网络抽风/后台被限流：保留上次已知状态，不要因此误判空闲
                m.fails++;
                allKnown = false;
                if ("printing".equals(m.state) || "paused".equals(m.state)) active++;
            }
        }

        if (active > 0) {
            deadSince = 0;
            holdWake(true);
        } else {
            holdWake(false);
        }

        // 真的空闲才退出；连不上就一直重试，最长撑 5 分钟再收工
        long now = System.currentTimeMillis();
        if (active == 0) {
            if (deadSince == 0) deadSince = now;
            if (allKnown || now - deadSince > 300000L) {
                if (fg) { try { stopForeground(true); } catch (Exception ignore) { } fg = false; }
                stopSelf();
            }
        }
    }

    /** 返回 true 表示这台机器正在打印或暂停 */
    boolean step(M m) throws Exception {
        String json = http(m.host + "/printer/objects/query?print_stats&display_status&virtual_sdcard");
        JSONObject st = new JSONObject(json).getJSONObject("result").getJSONObject("status");
        JSONObject ps = st.optJSONObject("print_stats");
        String state = ps == null ? "standby" : ps.optString("state", "standby");
        m.state = state;
        String fn = ps == null ? "" : ps.optString("filename", "");
        double dur = ps == null ? 0 : ps.optDouble("print_duration", 0);

        double p = 0;
        if (st.has("display_status"))
            p = st.getJSONObject("display_status").optDouble("progress", 0);
        if (p <= 0.02 && st.has("virtual_sdcard"))
            p = st.getJSONObject("virtual_sdcard").optDouble("progress", 0);
        if (p < 0) p = 0;
        if (p > 1) p = 1;
        int pct = (int) Math.round(p * 100);

        if ("printing".equals(state) || "paused".equals(state)) {
            m.doneShown = false;
            String head = "paused".equals(state) ? "已暂停" : "打印中";
            String left = (p > 0.01 && dur > 0) ? (" · 剩 " + hm(dur * (1 - p) / p)) : "";
            String text = head + " " + pct + "%" + left;
            String sub = fn.length() > 40 ? fn.substring(0, 40) + "…" : fn;
            push(m, text, sub, pct);
            return true;
        }

        if ("complete".equals(state) || "cancelled".equals(state) || "error".equals(state)) {
            String key = jobKey(ps);
            SharedPreferences pref = getSharedPreferences("arco", MODE_PRIVATE);
            String ack = pref.getString("doneAck_" + m.host, "");
            String noted = pref.getString("doneNote_" + m.host, "");
            if (!m.doneShown) {
                m.doneShown = true;
                m.pendKey = key;
                try { nm.cancel(m.id); } catch (Exception ignore) { }
                if (key.length() > 0 && (key.equals(ack) || key.equals(noted))) {
                    // 这次结果已经提醒过（或用户点过「知道了」）：只静默收尾，不再响
                    try { nm.cancel(m.idDone); } catch (Exception ignore) { }
                } else {
                    if (key.length() > 0) pref.edit().putString("doneNote_" + m.host, key).apply();
                    String t = "complete".equals(state) ? "打印完成 100%"
                            : ("error".equals(state) ? "打印出错" : "打印已取消");
                    try { nm.notify(m.idDone, build(m, t, fn, 100, false, true)); } catch (Exception ignore) { }
                }
            }
            return false;
        }

        // standby：撤掉这条通知
        m.lastPct = -1;
        m.lastText = "";
        m.doneShown = false;
        try { nm.cancel(m.id); } catch (Exception ignore) { }
        return false;
    }

    /** 用「文件名 + 时长」给每一次打印任务生成唯一标识，用来区分是不是同一次结束 */
    public static String jobKey(JSONObject ps) {
        if (ps == null) return "";
        String fn = ps.optString("filename", "");
        double st = ps.optDouble("start_time", 0);
        double td = ps.optDouble("total_duration", 0);
        double pd = ps.optDouble("print_duration", 0);
        double stamp = st > 0 ? st : (td > 0 ? td : pd);
        if (fn.length() == 0 && stamp <= 0) return "";
        return fn + "#" + (long) Math.round(stamp);
    }

    void push(M m, String text, String sub, int pct) {
        if (nm == null) return;
        if (pct == m.lastPct && text.equals(m.lastText)) return;
        m.lastPct = pct;
        m.lastText = text;
        Notification n = build(m, text, sub, pct, false, false);
        if (!fg) {
            // 找到正在打印的机器：立刻升级为前台服务
            try { startForeground(m.id, n); fg = true; } catch (Exception e) {
                try { nm.notify(m.id, n); } catch (Exception ignore) { }
            }
        } else {
            try { nm.notify(m.id, n); } catch (Exception ignore) { }
        }
        // 第一台机器的通知已经顶掉了“正在连接”，清掉占位那条
        try { nm.cancel(ID_CHECK); } catch (Exception ignore) { }
    }

    Notification buildRaw(String title, String text, int pct, boolean indet, boolean done) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CH);
        else b = new Notification.Builder(this);
        b.setSmallIcon(R.drawable.ic_stat_arco)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(!done)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, MainActivity.class),
                        Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        if (done) b.setProgress(0, 0, false);
        else b.setProgress(100, pct, indet);
        return b.build();
    }

    Notification build(M m, String text, String sub, int pct, boolean indet, boolean done) {
        boolean alert = done && getSharedPreferences("arco", MODE_PRIVATE).getBoolean("doneAlert", true);
        Intent open = new Intent(this, MainActivity.class);
        open.putExtra("host", m.host);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(this, m.host.hashCode(), open,
                Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, alert ? CH_DONE : CH);
        else b = new Notification.Builder(this);

        if (alert && Build.VERSION.SDK_INT < 26) {
            b.setPriority(Notification.PRIORITY_HIGH);
            b.setDefaults(Notification.DEFAULT_SOUND | Notification.DEFAULT_VIBRATE | Notification.DEFAULT_LIGHTS);
        }

        b.setSmallIcon(R.drawable.ic_stat_arco)
                .setContentTitle(m.name)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setContentIntent(pi)
                .setOngoing(!done);
        if (sub != null && sub.length() > 0) b.setSubText(sub);

        if (done) {
            // 通知上直接给一个「知道了」按钮：点掉就不再重复提醒这次任务
            try {
                Intent ack = new Intent(this, ArcoAckReceiver.class);
                ack.setAction(ArcoAckReceiver.ACTION_ACK);
                ack.putExtra("host", m.host);
                ack.putExtra("key", m.pendKey);
                ack.putExtra("id", m.idDone);
                PendingIntent api = PendingIntent.getBroadcast(this,
                        7000 + Math.abs(m.host.hashCode()) % 200, ack,
                        Build.VERSION.SDK_INT >= 23
                                ? (PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT)
                                : PendingIntent.FLAG_UPDATE_CURRENT);
                b.addAction(android.R.drawable.ic_menu_close_clear_cancel, "知道了", api);
            } catch (Exception ignore) { }
        }

        if (done) b.setProgress(0, 0, false);
        else b.setProgress(100, pct, indet);

        return b.build();
    }

    /** 这台机器配了访问口令就带上 Basic 头；后台通知也要过鉴权，否则锁屏后直接停更 */
    String authFor(String url) {
        try {
            synchronized (list) {
                for (M m : list) {
                    if (m.host.length() > 0 && url.startsWith(m.host) && m.user.length() > 0)
                        return "Basic " + Base64.encodeToString((m.user + ":" + m.pass).getBytes("UTF-8"),
                                Base64.NO_WRAP);
                }
            }
        } catch (Exception ignore) { }
        return null;
    }

    String http(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(6000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Connection", "close");
        String a = authFor(url);
        if (a != null) c.setRequestProperty("Authorization", a);
        int code = c.getResponseCode();
        if (code == 401) throw new Exception("需要账号密码");
        if (code == 403) throw new Exception("账号密码不对");
        if (code >= 400) throw new Exception("HTTP " + code);
        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String l;
        while ((l = br.readLine()) != null) sb.append(l);
        br.close();
        return sb.toString();
    }

    static String hm(double sec) {
        if (sec <= 0) return "—";
        int s = (int) sec;
        int h = s / 3600, m = s % 3600 / 60;
        if (h > 0) return h + "h " + m + "m";
        return m + "m";
    }

    // ---------- 保活层 ----------

    void holdWake(boolean on) {
        try {
            if (on) {
                if (wl == null) {
                    PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                    wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "arco:print");
                    wl.setReferenceCounted(false);
                }
                if (!wl.isHeld()) wl.acquire(3600000L);
            } else if (wl != null && wl.isHeld()) {
                wl.release();
            }
        } catch (Exception ignore) { }
    }

    /** 15 分钟一次的不精确闹钟，服务被杀也能把监控拉回来 */
    void armWatchdog() {
        try {
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(this, ArcoWatchdog.class);
            i.setAction("com.arco.handy.WATCHDOG");
            PendingIntent pi = PendingIntent.getBroadcast(this, 9001, i,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            am.setInexactRepeating(AlarmManager.RTC_WAKEUP,
                    System.currentTimeMillis() + 900000L, 900000L, pi);
        } catch (Exception ignore) { }
    }

    /** JobScheduler：系统级周期任务，进程被杀仍会触发 */
    void armJob() {
        try {
            JobScheduler js = (JobScheduler) getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            ComponentName cn = new ComponentName(this, KeepAliveJob.class);
            JobInfo.Builder b = new JobInfo.Builder(9001, cn)
                    .setPeriodic(15 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true);
            js.schedule(b.build());
        } catch (Exception ignore) { }
    }

    void loadFromPrefs() {
        try {
            String s = getSharedPreferences("arco", MODE_PRIVATE).getString("printers", "[]");
            merge(s);
        } catch (Exception ignore) { }
    }

    /** 供开机广播 / 闹钟 / JobService 从外部拉起 */
    static void startFromPrefs(Context c) {
        try {
            String s = c.getSharedPreferences("arco", Context.MODE_PRIVATE).getString("printers", "[]");
            JSONArray a = new JSONArray(s);
            if (a.length() == 0) return;
            Intent it = new Intent(c, PrintService.class);
            it.putExtra("printers", s);
            c.startService(it);
        } catch (Exception ignore) { }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 用户从最近任务里划掉 App：靠闹钟/Job 把监控重新拉起
        try {
            Intent i = new Intent(this, ArcoWatchdog.class);
            i.setAction("com.arco.handy.WATCHDOG");
            PendingIntent pi = PendingIntent.getBroadcast(this, 9001, i,
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.set(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + 60000L, pi);
        } catch (Exception ignore) { }
        super.onTaskRemoved(rootIntent);
    }
}
