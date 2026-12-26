package com.arco.handy;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class MainActivity extends androidx.activity.ComponentActivity {

    // ---------- 配色 ----------
    static final int BG      = 0xFFFFF2F5;
    static final int CARD    = 0xFFFFFFFF;
    static final int CARD2   = 0xFFFFE6ED;
    static final int LINEC   = 0xFFF6D0DC;
    static final int TXT     = 0xFF2B1E24;
    static final int SUB     = 0xFF9A7C88;
    static final int ACCENT  = 0xFFE8466F;
    static final int WARN    = 0xFFCC8A00;
    static final int ERRC    = 0xFFD9364A;
    static final int INFO    = 0xFF3E7BD8;

    LinearLayout lastCard;

    static final int TAB_DEVICE  = 0;
    static final int TAB_CONTROL = 1;
    static final int TAB_LEVEL   = 2;
    static final int TAB_SETTINGS= 3;
    static final int TAB_SLICE   = 4;   // 切片：内嵌在同一个 Activity 里

    // ---------- 存储 ----------
    SharedPreferences sp;
    ArrayList<JSONObject> printers = new ArrayList<JSONObject>();
    int idx = 0;
    int tab = TAB_DEVICE;

    // ---------- 布局 ----------
    LinearLayout root, content, nav;
    TextView navD, navC, navL, navP, navS;
    ScrollView sv;
    FrameLayout sliceHost;
    View sliceView;
    BedMeshView meshView;
    TextView meshInfo, meshRange;
    ScheduledExecutorService meshSched;

    // ---------- 设备页视图 ----------
    TextView chip, fileNow, elapsed, left, filament, msg, tNoz, tgNoz, tBed, tgBed;
    TextView speedTxt;
    double speedFactor = 1.0;
    String lastPrintState = "";
    volatile boolean resettingSpeed = false;
    TextView flowTxt;
    double maxFlow = 12.0;
    double flowNow = 0;
    double lastFil = 0;
    long lastFilTs = 0;
    long lastFlowAdjust = 0;
    Button btnPause, btnStop;
    LinearLayout doneBar;
    TextView doneTxt, doneAck;
    String doneKey = "";
    LinearLayout fileBox;
    RingView ring;
    ImageView camImg;
    TextView camStatus;
    TextView camLive, camLite;

    // ---------- 设备页：官方服务器（Phrozen 官方云）模式 ----------
    String cloudToken() {
        return getSharedPreferences(CLOUD_PREFS, MODE_PRIVATE).getString("token", "");
    }

    boolean cloudOn() {
        JSONObject o = cur();
        return o != null && o.optBoolean("cloudOn", false);
    }

    void toggleCloud() {
        JSONObject o = cur();
        if (o == null) return;
        if (cloudOn()) {
            try { o.put("cloudOn", false); } catch (Exception ignore) { }
            savePrefs();
            toast("已关闭官方服务器，回到本地连接");
            setTab(TAB_DEVICE);
            return;
        }
        if (cloudToken().length() == 0) {
            toast("先登录 Phrozen 官方云并绑定这台打印机，回来再开这个开关");
            startActivity(new Intent(MainActivity.this, CloudActivity.class));
            return;
        }
        try { o.put("cloudOn", true); } catch (Exception ignore) { }
        savePrefs();
        toast("「" + o.optString("name", "Arco") + "」已切到官方服务器");
        setTab(TAB_DEVICE);
    }

    void cloudTeardown() {
        stopCloudPolling();
        stopCloudLive();
        cloudDevObj = null;
        cloudInfoTxt = null;
        cloudCamStatus = null;
        cloudHintTxt = null;
        cloudCtrlStatusTxt = null;
        cloudLightBtn = null;
        if (cloudCamView != null) {
            try { cloudCamView.release(); } catch (Throwable ignore) { }
            cloudCamView = null;
        }
    }

    void stopCloudLive() {
        CloudLive l = cloudLive;
        cloudLive = null;
        cloudLiveSn = "";
        if (l != null) { try { l.stop(); } catch (Throwable ignore) { } }
    }

    void startCloudLive() {
        if (tab != TAB_DEVICE || !cloudOn()) return;
        if (cloudCamView == null) return;
        final JSONObject d = cloudDevObj;
        if (d == null) return;
        final String sn = optS(d, "sn");
        if (cloudLive != null && sn.equals(cloudLiveSn)) return;
        stopCloudLive();
        final String tk = cloudToken();
        if (tk.length() == 0) return;
        cloudLiveSn = sn;
        if (cloudCamStatus != null) {
            cloudCamStatus.setText("正在连接官方云画面…");
            cloudCamStatus.setVisibility(View.VISIBLE);
        }
        final CloudLive l = new CloudLive(this);
        cloudLive = l;
        l.start(tk, d, cloudCamView, new CloudLive.Callback() {
            public void onStatus(final String text) {
                ui.post(new Runnable() {
                    public void run() {
                        if (cloudCamStatus != null && cloudLive == l) {
                            cloudCamStatus.setText(text);
                            cloudCamStatus.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }

            public void onConnected() {
                ui.post(new Runnable() {
                    public void run() {
                        if (cloudLive == l && cloudCamStatus != null) {
                            cloudCamStatus.setVisibility(View.GONE);
                        }
                    }
                });
            }

            public void onScreenshot(final Bitmap bmp, final String err) {
                ui.post(new Runnable() {
                    public void run() {
                        if (cloudLive != l) return;
                        if (bmp == null) toast("截图失败：" + (err == null ? "未知错误" : err));
                        else showShotDialog(bmp);
                    }
                });
            }
        });
    }

    void deviceCloudPage() {
        header();

        // 状态卡（官方云数据）
        LinearLayout c1 = card();
        ring = new RingView(this);
        c1.addView(ring, new LinearLayout.LayoutParams(-1, dp(238)));
        fileNow = tv("连接官方云中…", 12, SUB, false);
        fileNow.setGravity(Gravity.CENTER);
        fileNow.setSingleLine(true);
        fileNow.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        c1.addView(fileNow);
        gap(12);

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        elapsed = tile(r1, "已打印");
        left = tile(r1, "剩余");
        filament = tile(r2, "层数");
        msg = tile(r2, "状态");
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.bottomMargin = dp(10);
        c1.addView(r1, rp);
        c1.addView(r2);

        cloudInfoTxt = tv("", 11, SUB, false);
        cloudInfoTxt.setPadding(0, dp(8), 0, 0);
        c1.addView(cloudInfoTxt);

        LinearLayout ops = new LinearLayout(this);
        ops.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams opTop = new LinearLayout.LayoutParams(-1, -2);
        opTop.topMargin = dp(14);
        ops.setLayoutParams(opTop);
        btnPause = btn("暂停打印", WARN, 0x24FFAB00, 0x55CC8A00);
        btnStop = btn("取消打印", ERRC, 0x1FD9364A, 0x55D9364A);
        btnPause.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnStop.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams op1 = new LinearLayout.LayoutParams(0, -2, 1f);
        op1.rightMargin = dp(5);
        op1.topMargin = 0;
        LinearLayout.LayoutParams op2 = new LinearLayout.LayoutParams(0, -2, 1f);
        op2.leftMargin = dp(5);
        op2.topMargin = 0;
        ops.addView(btnPause, op1);
        ops.addView(btnStop, op2);
        c1.addView(ops);
        addCard(c1);

        btnPause.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean paused = "继续打印".contentEquals(btnPause.getText());
                cloudAct(paused ? "resume" : "pause", paused ? "继续" : "暂停");
            }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("取消打印？")
                        .setMessage("会把停止指令发给官方云，已打印的部分作废且无法恢复。")
                        .setPositiveButton("停止", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) { cloudAct("stop", "停止"); }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });

        // 摄像头：官方云实时画面（TUTK/Kalay P2P）+ 截图
        LinearLayout c2 = card();
        LinearLayout ch = new LinearLayout(this);
        ch.setOrientation(LinearLayout.HORIZONTAL);
        ch.setGravity(Gravity.CENTER_VERTICAL);
        ch.addView(tv("摄像头 · 官方实时画面", 13, SUB, false), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView shotBtn = tv("截图", 12, ACCENT, true);
        shotBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        shotBtn.setBackground(bgdc(CARD2, 10, LINEC));
        LinearLayout.LayoutParams sbp = new LinearLayout.LayoutParams(-2, -2);
        sbp.rightMargin = dp(6);
        ch.addView(shotBtn, sbp);
        TextView recBtn = tv("重连", 12, SUB, false);
        recBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        recBtn.setBackground(bgdc(CARD2, 10, LINEC));
        ch.addView(recBtn);
        c2.addView(ch);
        gap(8);

        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(bgdc(0xFF000000, 12, LINEC));
        try {
            cloudCamView = new TutkCamView(this);
            frame.addView(cloudCamView, new FrameLayout.LayoutParams(-1, -1));
        } catch (Throwable t) {
            cloudCamView = null;
        }
        c2.addView(frame, new LinearLayout.LayoutParams(-1, dp(220)));
        // 状态/诊断日志放在画面下方，不再叠在视频上遮住画面
        cloudCamStatus = tv("等待连接…", 11, SUB, false);
        cloudCamStatus.setLineSpacing(0, 1.2f);
        cloudCamStatus.setPadding(dp(2), dp(8), dp(2), 0);
        c2.addView(cloudCamStatus, new LinearLayout.LayoutParams(-1, -2));

        c2.addView(tv("官方云的实时画面和截图走打印机的远程推流，机器离线或没开远程控制时没有画面。", 11, SUB, false));
        addCard(c2);

        shotBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { if (cloudLive != null) cloudLive.requestScreenshot(); else toast("画面还没连接"); }
        });
        recBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                stopCloudLive();
                if (cloudDevObj == null) startCloudPolling();
                else startCloudLive();
                toast("正在重连官方云画面…");
            }
        });

        // 连接/匹配提示卡
        LinearLayout hint = card();
        cloudHintTxt = tv("正在通过官方服务器读取这台打印机的状态…", 12, SUB, false);
        cloudHintTxt.setLineSpacing(0, 1.25f);
        hint.addView(cloudHintTxt);
        gap(8);
        LinearLayout hr = new LinearLayout(this);
        hr.setOrientation(LinearLayout.HORIZONTAL);
        TextView goLogin = tv("打开官方云（登录 / 绑定）", 12, ACCENT, true);
        goLogin.setPadding(0, dp(4), dp(8), dp(4));
        goLogin.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(MainActivity.this, CloudActivity.class)); }
        });
        TextView pickDev = tv("选择对应的官方云设备", 12, ACCENT, true);
        pickDev.setGravity(Gravity.RIGHT);
        pickDev.setPadding(dp(8), dp(4), 0, dp(4));
        pickDev.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { cloudPickDialog(); }
        });
        hr.addView(goLogin, new LinearLayout.LayoutParams(0, -2, 1f));
        hr.addView(pickDev, new LinearLayout.LayoutParams(-2, -2));
        hint.addView(hr);
        addCard(hint);

        cloudResetUi("连接官方云中…");
        startCloudPolling();
    }

    void cloudResetUi(String label) {
        if (ring == null || chip == null) return;
        ring.setProgress(0f);
        chip.setText("官方云");
        chip.setTextColor(SUB);
        chip.setBackground(bgd(CARD2, LINEC));
        fileNow.setText(label);
        elapsed.setText("—");
        left.setText("—");
        filament.setText("—");
        msg.setText("—");
        if (btnPause != null) { btnPause.setText("暂停打印"); btnPause.setEnabled(false); btnPause.setAlpha(0.45f); }
        if (btnStop != null) { btnStop.setEnabled(false); btnStop.setAlpha(0.45f); }
        if (cloudInfoTxt != null) cloudInfoTxt.setText("");
    }

    void setCloudHint(final String t) {
        Runnable r = new Runnable() {
            public void run() { if (cloudHintTxt != null) cloudHintTxt.setText(t); }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run(); else ui.post(r);
    }

    void startCloudPolling() {
        stopCloudPolling();
        if (!cloudOn()) return;
        boolean deviceTab = (tab == TAB_DEVICE);
        boolean ctrlTab = (tab == TAB_CONTROL && cloudCtrlStatusTxt != null);
        if (!deviceTab && !ctrlTab) return;
        final String tk = cloudToken();
        if (tk.length() == 0) {
            if (ctrlTab) { cloudCtrlStatusTxt.setText("还没登录官方云账号：去「设备」页点「打开官方云（登录 / 绑定）」登录并绑定这台打印机。"); return; }
            setCloudHint("还没登录官方云账号。点下面的「打开官方云」登录，并把这台「"
                    + (cur() == null ? "" : cur().optString("name", "Arco")) + "」对应的打印机绑定好。");
            if (cloudCamStatus != null) { cloudCamStatus.setText("未登录官方云"); cloudCamStatus.setVisibility(View.VISIBLE); }
            return;
        }
        cloudSched = Executors.newSingleThreadScheduledExecutor();
        cloudSched.scheduleWithFixedDelay(new Runnable() {
            public void run() { cloudPollOnce(); }
        }, 0, 3, TimeUnit.SECONDS);
    }

    void stopCloudPolling() {
        if (cloudSched != null) { cloudSched.shutdownNow(); cloudSched = null; }
    }

    void cloudPollOnce() {
        final String tk = cloudToken();
        if (tk.length() == 0) return;
        final JSONObject p = cur();
        if (p == null) return;
        try {
            List<JSONObject> ds = CloudApi.INSTANCE.devices(tk);
            JSONObject dev = matchCloudDevice(ds, p);
            final JSONObject fdev = dev;
            ui.post(new Runnable() {
                public void run() {
                    if (!cloudOn() || cur() != p) return;
                    boolean ctrl = (tab == TAB_CONTROL && cloudCtrlStatusTxt != null);
                    if (tab != TAB_DEVICE && !ctrl) return;
                    if (fdev == null) {
                        cloudDevObj = null;
                        if (ctrl) {
                            cloudCtrlStatusTxt.setText("官方云里没找到这台打印机：先到「设备」页确认已登录并选择对应的官方云设备。");
                            return;
                        }
                        cloudResetUi("没找到对应的官方云设备");
                        setCloudHint("官方云里没有找到和这台「" + p.optString("name", "Arco")
                                + "」同名的打印机。\n请把官方 App 里这台机器的名字改成一样（arco1 ↔ arco1），再点「选择对应的官方云设备」手动指定。");
                        return;
                    }
                    cloudDevObj = fdev;
                    cloudSaveBinding(p, fdev);
                    if (ctrl) refreshCloudCtrlStatus(fdev);
                    else applyCloud(fdev);
                }
            });
        } catch (final Exception e) {
            final String em = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            final boolean expired = (e instanceof CloudApi.ApiException)
                    && ((((CloudApi.ApiException) e).getBizStatus() == 5)
                    || (((CloudApi.ApiException) e).getHttpCode() == 401)
                    || (((CloudApi.ApiException) e).getHttpCode() == 403));
            ui.post(new Runnable() {
                public void run() {
                    if (!cloudOn()) return;
                    boolean ctrl = (tab == TAB_CONTROL && cloudCtrlStatusTxt != null);
                    if (tab != TAB_DEVICE && !ctrl) return;
                    if (ctrl) {
                        cloudCtrlStatusTxt.setText(expired ? "官方云登录已过期：去「设备」页点「打开官方云」重新登录。"
                                : ("官方云刷新失败：" + em + "\n（每 3 秒自动重试）"));
                        return;
                    }
                    if (expired) {
                        cloudResetUi("官方云登录已过期");
                        setCloudHint("官方云登录已过期：点「打开官方云」重新登录。");
                    } else if (cloudDevObj == null) {
                        setCloudHint("官方云连接失败：" + em + "\n（每 3 秒自动重试）");
                    } else {
                        setCloudHint("官方云刷新失败：" + em + "\n（每 3 秒自动重试）");
                    }
                }
            });
        }
    }

    JSONObject matchCloudDevice(List<JSONObject> ds, JSONObject p) {
        String want = p.optString("cloudDev", "");
        if (want.length() > 0) {
            for (JSONObject d : ds)
                if (want.equals(optS(d, "id")) || want.equals(optS(d, "sn"))) return d;
        }
        String pn = p.optString("name", "").trim();
        if (pn.length() > 0) {
            for (JSONObject d : ds) {
                if (pn.equalsIgnoreCase(optS(d, "name").trim())) return d;
                JSONObject dev = d.optJSONObject("device");
                if (dev != null && pn.equalsIgnoreCase(optS(dev, "name").trim())) return d;
            }
        }
        return null;
    }

    void cloudSaveBinding(JSONObject p, JSONObject d) {
        String id = optS(d, "id"), sn = optS(d, "sn");
        if (id.length() == 0) return;
        if (!id.equals(p.optString("cloudDev", "")) || !sn.equals(p.optString("cloudSn", ""))) {
            try { p.put("cloudDev", id); p.put("cloudSn", sn); } catch (Exception ignore) { }
            savePrefs();
        }
    }

    void cloudPickDialog() {
        final String tk = cloudToken();
        if (tk.length() == 0) { toast("先登录 Phrozen 官方云"); return; }
        toast("正在拉取官方云设备…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    final List<JSONObject> ds = CloudApi.INSTANCE.devices(tk);
                    ui.post(new Runnable() { public void run() { showCloudPick(ds); } });
                } catch (final Exception e) {
                    ui.post(new Runnable() { public void run() { toast("拉取失败：" + e.getMessage()); } });
                }
            }
        }).start();
    }

    void showCloudPick(final List<JSONObject> ds) {
        final JSONObject p = cur();
        if (p == null || tab != TAB_DEVICE) return;
        if (ds.isEmpty()) { toast("官方云里还没有绑定打印机，先去「打开官方云」扫码绑定"); return; }
        String[] items = new String[ds.size()];
        for (int i = 0; i < ds.size(); i++) {
            JSONObject d = ds.get(i);
            items[i] = optS(d, "name") + " · SN " + optS(d, "sn") + " · " + cloudStateLabel(optS(d, "state").toLowerCase(Locale.US));
        }
        new AlertDialog.Builder(this)
                .setTitle("选择「" + p.optString("name", "Arco") + "」对应的官方云设备")
                .setItems(items, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        JSONObject dev = ds.get(w);
                        try { p.put("cloudDev", optS(dev, "id")); p.put("cloudSn", optS(dev, "sn")); } catch (Exception ignore) { }
                        savePrefs();
                        cloudDevObj = null;
                        stopCloudLive();
                        stopCloudPolling();
                        startCloudPolling();
                        toast("已指定：" + optS(dev, "name") + " ↔ " + p.optString("name", "Arco"));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    String cloudStateLabel(String st) {
        if ("idle".equals(st)) return "空闲";
        if ("print".equals(st)) return "打印中";
        if ("pause".equals(st) || "pausing".equals(st)) return "已暂停";
        if ("resumeprint".equals(st) || "resuming".equals(st)) return "继续中";
        if ("prepareprint".equals(st)) return "准备打印";
        if ("done".equals(st)) return "已完成";
        if ("error".equals(st) || st.contains("detect")) return "异常";
        if ("stop".equals(st) || "stopped".equals(st) || "cancel".equals(st) || "stophand".equals(st) || "stophandend".equals(st)) return "已停止";
        if ("disconnect".equals(st)) return "离线";
        return st == null || st.isEmpty() ? "未知" : st;
    }

    void applyCloud(JSONObject d) {
        if (ring == null || chip == null || fileNow == null || btnPause == null) return;
        String st = optS(d, "state").toLowerCase(Locale.US);
        String label = cloudStateLabel(st);
        int chipBg = CARD2, chipFg = SUB, chipStroke = LINEC;
        if ("print".equals(st) || "prepareprint".equals(st) || "resumeprint".equals(st) || "resuming".equals(st)) {
            chipBg = ACCENT; chipFg = 0xFFFFFFFF; chipStroke = ACCENT;
        } else if ("pause".equals(st) || "pausing".equals(st)) {
            chipBg = WARN; chipFg = 0xFFFFFFFF; chipStroke = WARN;
        } else if ("done".equals(st)) {
            chipBg = INFO; chipFg = Color.WHITE; chipStroke = INFO;
        } else if ("error".equals(st) || st.contains("detect")) {
            chipBg = ERRC; chipFg = Color.WHITE; chipStroke = ERRC;
        }
        chip.setText(label);
        chip.setTextColor(chipFg);
        chip.setBackground(bgd(chipBg, chipStroke));

        String fn = optS(d, "fileName");
        fileNow.setText(fn.length() > 0 ? fn : ("idle".equals(st) ? "未在打印" : label));

        int curLayer = optI(d, "currentLayer"), totLayer = optI(d, "totalLayer");
        int curTime = optI(d, "currentTime"), totTime = optI(d, "totalTime");
        double p;
        if (totLayer > 0) p = (double) curLayer / totLayer;
        else if (totTime > 0) p = (double) curTime / totTime;
        else p = "done".equals(st) ? 1 : 0;
        p = Math.max(0, Math.min(1, p));
        ring.setProgress((float) p);

        elapsed.setText(curTime > 0 ? hm(curTime) : "—");
        left.setText(totTime > 0 ? hm(Math.max(0, totTime - curTime)) : "—");
        filament.setText(totLayer > 0 ? (curLayer + "/" + totLayer + " 层") : "—");
        msg.setText(label);

        boolean paused = "pause".equals(st) || "pausing".equals(st);
        boolean canPause = "print".equals(st) || "prepareprint".equals(st) || "resumeprint".equals(st) || "resuming".equals(st);
        boolean canStop = canPause || paused;
        btnPause.setText(paused ? "继续打印" : "暂停打印");
        btnPause.setEnabled(canPause || paused);
        btnPause.setAlpha((canPause || paused) ? 1f : 0.45f);
        btnStop.setEnabled(canStop);
        btnStop.setAlpha(canStop ? 1f : 0.45f);

        cloudInfoTxt.setText("官方服务器 · " + optS(d, "name") + " · SN " + optS(d, "sn")
                + " · 每 3 秒刷新 " + new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date()));
        setCloudHint("已通过官方服务器连接。这一页：状态进度、官方摄像头实时画面 / 截图、暂停 / 继续 / 停止。"
                + "点动、回原点、温度、风扇、灯光、速度请到「控制」页（也已走官方服务器通道）；挤出进退料、校准、Z 偏移等仍请关掉「官方服务器」回到本地连接。");
        startCloudLive();
    }

    void cloudAct(final String action, final String label) {
        final JSONObject d = cloudDevObj;
        final String tk = cloudToken();
        if (d == null || tk.length() == 0) { toast("还没连上官方云设备"); return; }
        final String id = optS(d, "id");
        if (id.length() == 0) { toast("官方云设备缺少 id，无法操作"); return; }
        toast("正在发送「" + label + "」…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    CloudApi.INSTANCE.control(tk, id, action);
                    ui.post(new Runnable() { public void run() { toast(label + "指令已发送"); } });
                    Thread.sleep(600);
                    cloudPollOnce();
                } catch (final Exception e) {
                    final String em = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    ui.post(new Runnable() { public void run() { toast(label + "失败：" + em); } });
                }
            }
        }).start();
    }

    void showShotDialog(final Bitmap bmp) {
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setImageBitmap(bmp);
        int pad = dp(14);
        iv.setPadding(pad, pad, pad, pad);
        new AlertDialog.Builder(this)
                .setTitle("官方云截图")
                .setView(iv)
                .setPositiveButton("保存到相册", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { saveShot(bmp); }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    void saveShot(Bitmap bmp) {
        String name = "arco_cloud_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date()) + ".jpg";
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ARCO3D");
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("相册不可写");
                OutputStream os = getContentResolver().openOutputStream(uri);
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, os);
                os.close();
                toast("截图已保存到相册 Pictures/ARCO3D");
            } else {
                File dir = new File(getExternalFilesDir(null), "shots");
                if (!dir.exists()) dir.mkdirs();
                File f = new File(dir, name);
                FileOutputStream fo = new FileOutputStream(f);
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, fo);
                fo.close();
                toast("截图已保存：" + f.getAbsolutePath());
            }
        } catch (Exception e) {
            toast("保存失败：" + e.getMessage());
        }
    }

    static String optS(JSONObject o, String k) {
        if (o == null) return "";
        Object v = o.opt(k);
        if (v == null || v == JSONObject.NULL) return "";
        return v.toString();
    }

    static int optI(JSONObject o, String k) {
        if (o == null) return 0;
        Object v = o.opt(k);
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try { return Integer.parseInt(((String) v).trim()); } catch (Exception e) { return 0; }
        }
        return 0;
    }

    static void fire(Object target, String method, Class<?>[] types, Object[] args) {
        try { target.getClass().getMethod(method, types).invoke(target, args); } catch (Throwable ignore) { }
    }

    // ---------- 控制页 ----------
    int stepMm = 10;
    double zStep = 0.01;
    double estSec;
    String estFile;
    TextView liveTxt;
    String material = "";
    TextView[] matChips = new TextView[4];
    TextView capChip;
    TextView sliceTxt;
    String sliceFil = "";
    boolean flowFromSlice;
    boolean autoFlow = false;
    TextView flowAutoChip;
    ImageView hdAvatar, sleepImg;
    // ---------- 灯光 ----------
    LinearLayout lightBox;
    ArrayList<Light> lights = new ArrayList<Light>();

    // ---------- G-code 预览 ----------
    PreviewView pvView;
    SeekBar layerSeek;
    TextView layerTxt, pvStatus, followChip;
    GPreview gpPreview;
    boolean followLayer = false;
    ScheduledExecutorService pvSched;
    TextView sleepTxt, statTime, statFil, statJobs, statLong;
    LinearLayout sleepCard;
    TextView zOffTxt;
    TextView[] zChips = new TextView[4];
    TextView[] stepChips = new TextView[4];

    // ---------- 轮询 ----------
    ScheduledExecutorService sched;
    Handler ui = new Handler(Looper.getMainLooper());
    volatile boolean busy = false;

    // ---------- 缩略图 ----------
    final java.util.HashMap<String, Bitmap> thumbCache = new java.util.HashMap<String, Bitmap>();
    ExecutorService thumbPool = Executors.newFixedThreadPool(4);

    // ---------- 进退料 ----------
    volatile boolean busyFeed = false;
    int coolLeft = 0;
    String coolBase = "";
    TextView feedStatus;

    // ---------- 摄像头 ----------
    boolean camFlip = true;
    volatile boolean camRunning = false;
    volatile boolean camLiveMode = false;
    Thread camThread;
    int camSession = 0;
    int camFail = 0;
    long camAutoAt = 0;
    javax.net.ssl.HttpsURLConnection camTlsConn;
    java.net.HttpURLConnection camConn;

    // ---------- 官方服务器（设备页切换 → Phrozen 官方云） ----------
    static final String CLOUD_PREFS = "arco_cloud";
    ScheduledExecutorService cloudSched;
    CloudLive cloudLive;
    String cloudLiveSn = "";
    TutkCamView cloudCamView;
    JSONObject cloudDevObj;
    TextView cloudInfoTxt, cloudCamStatus, cloudHintTxt;
    // 控制页（官方服务器通道）
    TextView cloudCtrlStatusTxt;
    Button cloudLightBtn;
    boolean cloudLightOn = false;
    final java.util.concurrent.atomic.AtomicInteger cloudSeq = new java.util.concurrent.atomic.AtomicInteger(1);

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            getWindow().setStatusBarColor(BG);
            if (android.os.Build.VERSION.SDK_INT >= 23)
                getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        } catch (Exception e) { }
        sp = getSharedPreferences("arco", MODE_PRIVATE);
        loadPrefs();
        installCrashLog();

        try { PrintService.makeChannel(this); } catch (Exception e) { }
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 1001);
            } catch (Exception e) { }
        }

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);

        sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setBackgroundColor(BG);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(10), dp(16), dp(20));
        sv.addView(content, new ScrollView.LayoutParams(-1, -2));
        root.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1f));

        nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setBackgroundColor(0xFFFFF7FA);
        nav.setPadding(0, dp(8), 0, dp(10));
        navD = navItem("设备");
        navC = navItem("控制");
        navL = navItem("调平");
        navP = navItem("切片");
        navS = navItem("设置");
        nav.addView(navD, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(navC, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(navL, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(navP, new LinearLayout.LayoutParams(0, -2, 1f));
        nav.addView(navS, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(nav, new LinearLayout.LayoutParams(-1, -2));

        sliceHost = new FrameLayout(this);
        sliceHost.setVisibility(View.GONE);
        root.addView(sliceHost, 0, new LinearLayout.LayoutParams(-1, 0, 1f));

        setContentView(root);

        navD.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setTab(TAB_DEVICE); }
        });
        navC.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setTab(TAB_CONTROL); }
        });
        navL.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setTab(TAB_LEVEL); }
        });
        navP.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setTab(TAB_SLICE); }
        });
        navS.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setTab(TAB_SETTINGS); }
        });

        openFromNotification(getIntent());

        if (printers.isEmpty()) { nav.setVisibility(View.GONE); showSetup(); }
        else setTab(TAB_DEVICE);
    }

    @Override
    protected void onNewIntent(Intent it) {
        super.onNewIntent(it);
        setIntent(it);
        openFromNotification(it);
    }

    void openFromNotification(Intent it) {
        if (it == null) return;
        String h = it.getStringExtra("host");
        if (h == null || h.length() == 0) return;
        it.removeExtra("host");
        for (int i = 0; i < printers.size(); i++) {
            if (h.equals(printers.get(i).optString("host", ""))) {
                idx = i;
                savePrefs();
                setTab(TAB_DEVICE);
                return;
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!printers.isEmpty() && tab == TAB_DEVICE) {
            if (cloudOn()) {
                // 从官方云页面登录/绑定回来：重新匹配一次再连
                if (cloudDevObj == null && cloudToken().length() > 0) setTab(TAB_DEVICE);
                startCloudPolling();
                startCloudLive();
            } else { startPolling(); camStart(); startPrintNotify(); }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        stopPolling();
        camStop();
        stopCloudPolling();
        stopCloudLive();
        stopPreviewFollow();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        cloudTeardown();
    }

    // ---------- 偏好 ----------
    void loadPrefs() {
        printers.clear();
        try {
            JSONArray a = new JSONArray(sp.getString("printers", "[]"));
            for (int i = 0; i < a.length(); i++) printers.add(a.getJSONObject(i));
        } catch (Exception e) { }
        idx = sp.getInt("idx", 0);
        if (idx >= printers.size()) idx = 0;
        // 迁移：老版本把「机内摄像头」的地址写死成当时那条线路（多半是内网），
        // 出门后内网不通就一直重连黑屏。这里改成跟随线路（auto），由 camResolve 现算。
        for (JSONObject o : printers) {
            JSONArray cs = o.optJSONArray("cams");
            if (cs == null) continue;
            String host = o.optString("host", ""), lan = o.optString("lan", "");
            for (int i = 0; i < cs.length(); i++) {
                JSONObject c = cs.optJSONObject(i);
                if (c == null) continue;
                if (!"机内摄像头".equals(c.optString("name", ""))) continue;
                String u = c.optString("url", "");
                if (u.length() == 0) { try { c.put("auto", true); } catch (Exception ignore) { } continue; }
                if ((lan.length() > 0 && u.startsWith(lan)) || (host.length() > 0 && u.startsWith(host))) {
                    try { c.put("auto", true); c.remove("url"); } catch (Exception ignore) { }
                }
            }
        }
        unloadTemp = sp.getInt("unloadTemp", 220);
        if (unloadTemp < 120) unloadTemp = 120;
        if (unloadTemp > 300) unloadTemp = 300;
        coldOk = sp.getBoolean("coldOk", false);
        lanFirst = sp.getBoolean("lanFirst", true);
        lanOk = true;
        startLanWatch();
    }

    void savePrefs() {
        try {
            JSONArray a = new JSONArray();
            for (JSONObject o : printers) a.put(o);
            sp.edit().putString("printers", a.toString()).putInt("idx", idx).apply();
        } catch (Exception e) { }
    }

    JSONObject cur() { return (idx >= 0 && idx < printers.size()) ? printers.get(idx) : null; }

    /** 当前这台机器该走的地址：填了局域网且局域网通，就走局域网，否则走外网地址 */
    String base() {
        JSONObject o = cur();
        if (o == null) return null;
        String wan = o.optString("host", "");
        String lan = o.optString("lan", "");
        if (lan.length() == 0 || !lanFirst || !lanOk) return wan;
        return lan;
    }

    /** 当前走的是局域网还是外网，仅用于界面提示 */
    String baseKind() {
        JSONObject o = cur();
        if (o == null) return "";
        String lan = o.optString("lan", "");
        if (lan.length() == 0) return "外网";
        if (!lanFirst) return "外网";
        return lanOk ? "内网" : "外网（内网不通）";
    }

    /** 局域网探测：每 3 秒探一次 /server/info，通不通决定 base() 走哪条 */
    void startLanWatch() {
        if (lanWatch != null) return;
        lanWatch = new Thread(new Runnable() {
            public void run() {
                while (true) {
                    try { Thread.sleep(3000); } catch (Exception e) { return; }
                    JSONObject o = cur();
                    if (o == null) continue;
                    String lan = o.optString("lan", "");
                    if (lan.length() == 0 || !lanFirst) {
                        if (!lanOk) { lanOk = true; refreshNetTag(); }
                        continue;
                    }
                    boolean ok;
                    try {
                        HttpURLConnection c = (HttpURLConnection) new URL(lan + "/server/info").openConnection();
                        c.setConnectTimeout(1200);
                        c.setReadTimeout(2500);
                        String a = basicAuth(o.optString("user", ""), o.optString("pass", ""));
                        if (a != null) c.setRequestProperty("Authorization", a);
                        ok = c.getResponseCode() < 500;
                        c.disconnect();
                    } catch (Exception e) { ok = false; }
                    if (ok != lanOk) { lanOk = ok; refreshNetTag(); }
                    persistActiveBase();
                }
            }
        });
        lanWatch.start();
    }

    void persistActiveBase() {
        String b = base();
        if (b != null && !b.equals(sp.getString("activeBase", "")))
            sp.edit().putString("activeBase", b).apply();
    }

    void refreshNetTag() {
        ui.post(new Runnable() {
            public void run() {
                persistActiveBase();
                // 线路变了：自动模式的摄像头立刻按新线路重连，别守着旧地址一直黑屏
                if (camImg != null && tab == TAB_DEVICE) {
                    JSONObject c = curCam();
                    if (c != null && c.optBoolean("auto", false)) camStart();
                }
                if (netTag == null) return;
                if (cloudOn()) {
                    netTag.setText("官方云");
                    netTag.setTextColor(ACCENT);
                    return;
                }
                netTag.setText(baseKind());
                netTag.setTextColor("内网".equals(baseKind()) ? INFO : SUB);
            }
        });
    }

    // ---------- 访问口令 ----------
    /** 这台机器配了账号密码就返回 Basic 头，没配返回 null（老配置行为不变） */
    static String basicAuth(String user, String pass) {
        if (user == null || user.length() == 0) return null;
        try {
            String s = user + ":" + (pass == null ? "" : pass);
            return "Basic " + Base64.encodeToString(s.getBytes("UTF-8"), Base64.NO_WRAP);
        } catch (Exception e) { return null; }
    }

    /** 按 URL 找它属于哪台机器，用那台机器的凭据 */
    String authFor(String url) {
        if (url == null) return null;
        for (int i = 0; i < printers.size(); i++) {
            JSONObject o = printers.get(i);
            String h = o.optString("host", "");
            String l = o.optString("lan", "");
            if ((h.length() > 0 && url.startsWith(h)) || (l.length() > 0 && url.startsWith(l)))
                return basicAuth(o.optString("user", ""), o.optString("pass", ""));
        }
        JSONObject c = cur();
        return c == null ? null : basicAuth(c.optString("user", ""), c.optString("pass", ""));
    }

    /** 统一出口：所有 HTTP（含摄像头 MJPG、gcode 下载）都从这里拿连接 */
    HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        String a = authFor(url);
        if (a != null) c.setRequestProperty("Authorization", a);
        return c;
    }

    String httpFail(int code) {
        if (code == 401) return "服务器要求账号密码，去设置页填写";
        if (code == 403) return "账号或密码不正确";
        return "HTTP " + code;
    }

    // ---------- 摄像头数据 ----------
    /** 摄像头实际地址：自动模式或本机内网地址遇上内网不通时，按当前线路现算，不把某条线路写死 */
    String camResolve(String url) {
        JSONObject o = cur();
        String b = base();
        if (url == null || url.length() == 0) return b == null ? "" : b + "/webcam/";
        if (b == null || o == null) return url;
        String lan = o.optString("lan", "");
        if (lan.length() > 0 && !lanOk && url.startsWith(lan)) return b + url.substring(lan.length());
        return url;
    }

    JSONArray camsOf(JSONObject p) {
        JSONArray out = new JSONArray();
        if (p == null) return out;
        JSONArray st = p.optJSONArray("cams");
        if (st != null && st.length() > 0) {
            for (int i = 0; i < st.length(); i++) {
                JSONObject c = st.optJSONObject(i);
                if (c == null) continue;
                try {
                    JSONObject o = new JSONObject();
                    o.put("name", c.optString("name", "摄像头"));
                    String u = c.optString("url", "");
                    if (c.optBoolean("auto", false) || u.length() == 0) o.put("auto", true);
                    o.put("url", camResolve(u));
                    out.put(o);
                } catch (Exception e) { }
            }
            if (out.length() > 0) return out;
        }
        String legacy = p.optString("cam", "");
        String b = base();
        try {
            JSONObject o = new JSONObject();
            if (legacy.length() > 0) {
                o.put("name", "摄像头");
                o.put("url", camResolve(normCam(legacy)));
            } else if (b != null) {
                o.put("name", "机内摄像头");
                o.put("auto", true);
                o.put("url", b + "/webcam/");
            } else {
                return out;
            }
            out.put(o);
        } catch (Exception e) { }
        return out;
    }

    int camIdxOf(JSONObject p) {
        if (p == null) return 0;
        int i = p.optInt("camIdx", 0);
        JSONArray a = camsOf(p);
        if (i < 0 || i >= a.length()) return 0;
        return i;
    }

    JSONObject curCam() {
        JSONObject p = cur();
        if (p == null) return null;
        JSONArray a = camsOf(p);
        if (a.length() == 0) return null;
        return a.optJSONObject(camIdxOf(p));
    }

    /** 统一成 “基址”，如 http://ip:8808/webcam/ —— 后面直接拼 ?action=stream */
    String normCam(String u) {
        if (u == null) return "";
        u = u.trim();
        if (u.length() == 0) return "";
        if (!u.toLowerCase().startsWith("http")) u = "http://" + u;
        int q = u.indexOf('?');
        if (q > 0) u = u.substring(0, q);
        int sp = u.indexOf("://");
        int slash = sp > 0 ? u.indexOf('/', sp + 3) : -1;
        if (slash > 0) {
            if (!u.endsWith("/")) u = u + "/";
        } else {
            u = u + "/webcam/";
        }
        return u;
    }

    String camUrl(boolean live) {
        JSONObject c = curCam();
        if (c == null) return null;
        String base = c.optString("url", "");
        if (base.length() == 0) return null;
        return base + (live ? "?action=stream" : "?action=snapshot");
    }

    // ---------- 页签 ----------
    void setTab(int t) {
        tab = t;
        if (sv != null) sv.setVisibility(View.VISIBLE);
        if (sliceHost != null) sliceHost.setVisibility(View.GONE);
        stopPolling();
        camStop();
        cloudTeardown();
        stopMesh();
        stopPreviewFollow();
        pvView = null;
        layerSeek = null;
        layerTxt = null;
        pvStatus = null;
        followChip = null;
        content.removeAllViews();
        lastCard = null;
        chip = null;
        ring = null;
        camImg = null;
        nav.setVisibility(View.VISIBLE);
        if (navD != null) {
            navD.setTextColor(t == TAB_DEVICE ? ACCENT : SUB);
            navC.setTextColor(t == TAB_CONTROL ? ACCENT : SUB);
            navL.setTextColor(t == TAB_LEVEL ? ACCENT : SUB);
            navP.setTextColor(t == TAB_SLICE ? ACCENT : SUB);
            navS.setTextColor(t == TAB_SETTINGS ? ACCENT : SUB);
        }
        if (t == TAB_DEVICE) { if (cloudOn()) deviceCloudPage(); else devicePage(); }
        else if (t == TAB_CONTROL) controlPage();
        else if (t == TAB_LEVEL) levelingPage();
        else if (t == TAB_SLICE) {
            // 切片页：内嵌 Compose，底部页签照旧可见
            content.removeAllViews();
            lastCard = null;
            chip = null;
            ring = null;
            camImg = null;
            if (sv != null) sv.setVisibility(View.GONE);
            if (sliceHost != null) {
                sliceHost.setVisibility(View.VISIBLE);
                ensureSlice();
            }
            nav.setVisibility(View.VISIBLE);
        }
        else settingsPage();
    }

    // ---------- 首次配置 ----------
    void showSetup() {
        content.removeAllViews();
        LinearLayout heroWrap = new LinearLayout(this);
        heroWrap.setOrientation(LinearLayout.HORIZONTAL);
        heroWrap.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(158), dp(158));
        hlp.bottomMargin = dp(10);
        ImageView hero = mascot(158, true);
        heroWrap.addView(hero, hlp);
        content.addView(heroWrap);
        content.addView(tv("ARCO 3D", 26, TXT, true));
        content.addView(tv("输入打印机（或云服务器）的网页地址，用一次就记住。", 13, SUB, false));
        gap(18);

        LinearLayout c = card();
        c.addView(tv("外网地址", 12, SUB, false));
        final EditText et = input();
        et.setHint("http://外网地址");
        et.setText("http://");
        c.addView(et);
        c.addView(tv("只填到端口，不用带 / 后面的路径。", 11, SUB, false));
        gap(10);
        c.addView(tv("内网地址（可选，优先走内网，连不上自动退回外网）", 12, SUB, false));
        final EditText el = input();
        el.setHint("内网填这里");
        c.addView(el);
        gap(10);
        c.addView(tv("账号密码（服务器开了访问口令才用得上，可留空）", 12, SUB, false));
        final EditText eu = input();
        eu.setHint("用户名");
        eu.setInputType(InputType.TYPE_CLASS_TEXT);
        c.addView(eu);
        final EditText ep = input();
        ep.setHint("密码");
        ep.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        c.addView(ep);
        final CheckBox cbShow = new CheckBox(this);
        cbShow.setText("显示密码");
        cbShow.setTextSize(12);
        cbShow.setTextColor(SUB);
        cbShow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                ep.setInputType(cbShow.isChecked()
                        ? InputType.TYPE_CLASS_TEXT
                        : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD));
                ep.setSelection(ep.getText().length());
            }
        });
        c.addView(cbShow);
        addCard(c);

        Button b = btn("连接并进入", 0xFFFFFFFF, ACCENT, ACCENT);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String host = normHost(et.getText().toString());
                String lan = normHost(el.getText().toString());
                if (host.length() == 0) { toast("地址不能为空"); return; }
                testThenEnter(host, lan, eu.getText().toString().trim(), ep.getText().toString());
            }
        });
        content.addView(b);
    }

    void testThenEnter(final String host, final String lan, final String user, final String pass) {
        toast("正在连接…");
        new Thread(new Runnable() {
            public void run() {
                boolean ok; String err = "";
                try { ok = probe(host, user, pass).contains("result"); }
                catch (Exception e) { ok = false; err = e.toString().replace("java.lang.Exception: ", ""); }
                final boolean fok = ok; final String ferr = err;
                ui.post(new Runnable() {
                    public void run() {
                        if (!fok) { toast("连不上：" + ferr); return; }
                        JSONObject o = new JSONObject();
                        try {
                            o.put("name", "Arco");
                            o.put("host", host);
                            if (lan != null && lan.length() > 0) o.put("lan", lan);
                            o.put("user", user);
                            o.put("pass", pass);
                        } catch (Exception e) { }
                        printers.add(o);
                        idx = printers.size() - 1;
                        savePrefs();
                        nav.setVisibility(View.VISIBLE);
                        setTab(TAB_DEVICE);
                    }
                });
            }
        }).start();
    }

    /** 用指定地址与凭据试连一次，返回 /server/info 正文 */
    String probe(String host, String user, String pass) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(host + "/server/info").openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(9000);
        c.setRequestProperty("Accept", "application/json");
        String a = basicAuth(user, pass);
        if (a != null) c.setRequestProperty("Authorization", a);
        int code = c.getResponseCode();
        if (code == 401) throw new Exception("口令没被接受：账号「" + user + "」、密码 " + (pass == null ? 0 : pass.length()) + " 位");
        if (code >= 400) throw new Exception(httpFail(code));
        InputStream is = c.getInputStream();
        String s = readAll(is);
        is.close();
        return s;
    }

    // ---------- 设备页 ----------
    void devicePage() {
        if (!sp.getBoolean("noPreset", false)) {   // 一次性迁移：旧版本存的预设上限作废
            sp.edit().putFloat("maxFlow", 0f).putString("material", "").putBoolean("noPreset", true).apply();
        }
        material = sp.getString("material", "");
        maxFlow = sp.getFloat("maxFlow", 0f);
        if (!sp.getBoolean("noCapV124", false)) {   // 一次性迁移：清掉旧版遗留的固定上限（30 之类）
            maxFlow = 0;
            material = "";
            sp.edit().putFloat("maxFlow", 0f).putString("material", "")
                    .putBoolean("noCapV124", true).apply();
        }
        if (!sp.getBoolean("autoFlowDefault", false)) {   // 一次性迁移：默认关
            sp.edit().putBoolean("autoFlow", false).putBoolean("autoFlowDefault", true).apply();
        }
        autoFlow = sp.getBoolean("autoFlow", false);
        flowFromSlice = false;
        header();

        LinearLayout c1 = card();
        ring = new RingView(this);
        c1.addView(ring, new LinearLayout.LayoutParams(-1, dp(238)));
        fileNow = tv("未在打印", 12, SUB, false);
        fileNow.setGravity(Gravity.CENTER);
        fileNow.setSingleLine(true);
        fileNow.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        c1.addView(fileNow);
        gap(12);

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        elapsed = tile(r1, "已打印");
        left = tile(r1, "剩余");
        filament = tile(r2, "挤出");
        msg = tile(r2, "状态");
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
        rp.bottomMargin = dp(10);
        c1.addView(r1, rp);
        c1.addView(r2);

        // 打印结束后的“知道了”条：点一下就不再重复提醒这次任务
        doneBar = new LinearLayout(this);
        doneBar.setOrientation(LinearLayout.HORIZONTAL);
        doneBar.setGravity(Gravity.CENTER_VERTICAL);
        doneBar.setPadding(dp(13), dp(9), dp(9), dp(9));
        doneBar.setBackground(bgd(0x1A34C77B, 0x5534C77B));
        doneTxt = tv("打印完成", 12, TXT, false);
        doneTxt.setSingleLine(true);
        doneTxt.setEllipsize(TextUtils.TruncateAt.END);
        doneBar.addView(doneTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        doneAck = tv("知道了", 12, Color.WHITE, true);
        doneAck.setGravity(Gravity.CENTER);
        doneAck.setPadding(dp(14), dp(7), dp(14), dp(7));
        doneAck.setBackground(bgd(0xFF34C77B, 0xFF34C77B));
        LinearLayout.LayoutParams ackP = new LinearLayout.LayoutParams(-2, -2);
        ackP.leftMargin = dp(8);
        doneBar.addView(doneAck, ackP);
        LinearLayout.LayoutParams dbarP = new LinearLayout.LayoutParams(-1, -2);
        dbarP.topMargin = dp(12);
        doneBar.setVisibility(View.GONE);
        c1.addView(doneBar, dbarP);
        doneAck.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String h = base();
                if (h != null && doneKey.length() > 0) {
                    sp.edit().putString("doneAck_" + h, doneKey).apply();
                    try {
                        android.app.NotificationManager nm =
                                (android.app.NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                        if (nm != null) nm.cancel(PrintService.BASE_DONE + Math.abs(h.hashCode()) % 200);
                    } catch (Exception ignore) { }
                }
                doneBar.setVisibility(View.GONE);
                toast("知道了，这次不再提醒；下次打印会自动提醒");
            }
        });

        // 速度
        LinearLayout spRow = new LinearLayout(this);
        spRow.setOrientation(LinearLayout.HORIZONTAL);
        spRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams spTop = new LinearLayout.LayoutParams(-1, -2);
        spTop.topMargin = dp(14);
        spRow.setLayoutParams(spTop);
        spRow.setPadding(dp(13), dp(8), dp(8), dp(8));
        spRow.setBackground(bgdc(CARD2, 12, LINEC));
        spRow.addView(tv("打印速度", 11, SUB, false));
        speedTxt = tv("100%", 18, TXT, true);
        speedTxt.setPadding(dp(10), 0, 0, 0);
        speedTxt.setGravity(Gravity.CENTER_VERTICAL);
        spRow.addView(speedTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        liveTxt = tv("—", 11, SUB, false);
        liveTxt.setPadding(0, 0, dp(4), 0);
        spRow.addView(liveTxt);
        Button minus = btn("−10%", TXT, 0xFFFFE8EE, LINEC);
        Button plus = btn("+10%", TXT, 0xFFFFE8EE, LINEC);
        minus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        plus.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        minus.setPadding(dp(10), dp(7), dp(10), dp(7));
        plus.setPadding(dp(10), dp(7), dp(10), dp(7));
        LinearLayout.LayoutParams mb = new LinearLayout.LayoutParams(dp(64), dp(36));
        mb.topMargin = 0;
        LinearLayout.LayoutParams pb = new LinearLayout.LayoutParams(dp(64), dp(36));
        pb.topMargin = 0;
        pb.leftMargin = dp(6);
        spRow.addView(minus, mb);
        spRow.addView(plus, pb);
        c1.addView(spRow);

        // 材料（决定体积流量上限）
        LinearLayout matRow = new LinearLayout(this);
        matRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams matP = new LinearLayout.LayoutParams(-1, -2);
        matP.topMargin = dp(10);
        matRow.setLayoutParams(matP);
        final String[] mats = {"PLA", "PETG", "ABS", "TPU"};
        for (int i = 0; i < 4; i++) {
            final String m2 = mats[i];
            final int mi = i;
            TextView mc = tv(m2 + " " + String.format(Locale.US, "%.0f", presetFlow(m2)),
                    11, m2.equals(material) ? ACCENT : SUB, true);
            mc.setGravity(Gravity.CENTER);
            mc.setPadding(0, dp(8), 0, dp(8));
            mc.setBackground(m2.equals(material) ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
            matChips[i] = mc;
            LinearLayout.LayoutParams mp2 = new LinearLayout.LayoutParams(0, -2, 1f);
            mp2.rightMargin = dp(6);
            mc.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    material = m2;
                    maxFlow = presetFlow(m2);
                    sp.edit().putString("material", m2).putFloat("maxFlow", (float) maxFlow).apply();
                    for (int k = 0; k < 4; k++) {
                        boolean on = (k == mi);
                        matChips[k].setTextColor(on ? ACCENT : SUB);
                        matChips[k].setBackground(on ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
                    }
                    flowFromSlice = false;
                    refreshMatChips();
                    refreshFlowText();
                    refreshSliceLabel();
                    toast(m2 + " 参考上限 " + String.format(Locale.US, "%.1f", maxFlow)
                            + " mm³/s（超了只告警，不会限速；点「不限」可关掉）");
                }
            });
            matRow.addView(mc, mp2);
        }
        capChip = tv("不限", 11, maxFlow <= 0 ? ACCENT : SUB, true);
        capChip.setGravity(Gravity.CENTER);
        capChip.setPadding(0, dp(8), 0, dp(8));
        capChip.setBackground(maxFlow <= 0 ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
        capChip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                material = "";
                maxFlow = 0;
                flowFromSlice = false;
                sp.edit().putString("material", "").putFloat("maxFlow", 0f).apply();
                refreshMatChips();
                refreshFlowText();
                refreshSliceLabel();
                toast("已取消上限：只显示流量，不告警也不降速");
            }
        });
        matRow.addView(capChip, new LinearLayout.LayoutParams(0, -2, 1f));
        c1.addView(matRow);
        sliceTxt = tv("", 11, SUB, false);
        sliceTxt.setPadding(dp(2), dp(7), 0, 0);
        c1.addView(sliceTxt);
        refreshSliceLabel();

        LinearLayout aRow = new LinearLayout(this);
        aRow.setOrientation(LinearLayout.HORIZONTAL);
        aRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams aP = new LinearLayout.LayoutParams(-1, -2);
        aP.topMargin = dp(6);
        aRow.setLayoutParams(aP);
        aRow.addView(tv("超限自动降速", 11, SUB, false), new LinearLayout.LayoutParams(0, -2, 1f));
        flowAutoChip = tv(autoFlow ? "开" : "关", 12, autoFlow ? ACCENT : SUB, true);
        flowAutoChip.setGravity(Gravity.CENTER);
        flowAutoChip.setPadding(dp(14), dp(6), dp(14), dp(6));
        flowAutoChip.setBackground(autoFlow ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
        aRow.addView(flowAutoChip);
        c1.addView(aRow);
        flowAutoChip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                autoFlow = !autoFlow;
                sp.edit().putBoolean("autoFlow", autoFlow).apply();
                flowAutoChip.setText(autoFlow ? "开" : "关");
                flowAutoChip.setTextColor(autoFlow ? ACCENT : SUB);
                flowAutoChip.setBackground(autoFlow ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
                if (autoFlow && maxFlow <= 0) toast("开了，但现在没有上限，不会触发；点材料或 ±0.5 设个上限才生效");
                else toast(autoFlow ? "超限会自动降速保护" : "只报警，不动速度");
            }
        });

        // 体积流量
        LinearLayout flRow = new LinearLayout(this);
        flRow.setOrientation(LinearLayout.HORIZONTAL);
        flRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams flTop = new LinearLayout.LayoutParams(-1, -2);
        flTop.topMargin = dp(8);
        flRow.setLayoutParams(flTop);
        flRow.setPadding(dp(13), dp(8), dp(8), dp(8));
        flRow.setBackground(bgdc(CARD2, 12, LINEC));
        flRow.addView(tv("体积流量", 11, SUB, false));
        flowTxt = tv(String.format(Locale.US, "— / %.1f", maxFlow), 13, TXT, true);
        flowTxt.setPadding(dp(10), 0, 0, 0);
        flRow.addView(flowTxt, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView fMinus = tv("−0.5", 12, TXT, true);
        fMinus.setGravity(Gravity.CENTER);
        fMinus.setBackground(bgdc(0xFFFFE8EE, 10, LINEC));
        TextView fPlus = tv("+0.5", 12, TXT, true);
        fPlus.setGravity(Gravity.CENTER);
        fPlus.setBackground(bgdc(0xFFFFE8EE, 10, LINEC));
        LinearLayout.LayoutParams fm = new LinearLayout.LayoutParams(dp(58), dp(36));
        fm.topMargin = 0;
        LinearLayout.LayoutParams fp2 = new LinearLayout.LayoutParams(dp(58), dp(36));
        fp2.topMargin = 0;
        fp2.leftMargin = dp(6);
        flRow.addView(fMinus, fm);
        flRow.addView(fPlus, fp2);
        c1.addView(flRow);

        refreshFlowText();

        fMinus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setMaxFlow(-0.5); }
        });
        fPlus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setMaxFlow(0.5); }
        });

        minus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { changeSpeed(-10); }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { changeSpeed(10); }
        });
        speedTxt.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { gcode("M220 S100", "速度已复位 100%"); }
        });
        addCard(c1);

        // 待机：纱雾趴在数位板上打瞌睡
        sleepCard = card();
        sleepCard.setBackground(bgdc(0xFFFFF0F5, 16, 0xFFF6CFDC));
        sleepImg = new ImageView(this);
        sleepImg.setImageResource(R.drawable.sagiri_sleep);
        sleepImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        sleepImg.setBackground(bgdc(CARD2, 14, LINEC));
        sleepImg.setClipToOutline(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, dp(168));
        sleepCard.addView(sleepImg, slp);
        sleepTxt = tv("主人不在，我先睡一会儿～", 13, ACCENT, true);
        sleepTxt.setGravity(Gravity.CENTER);
        sleepTxt.setPadding(0, dp(9), 0, 0);
        sleepCard.addView(sleepTxt);
        addCard(sleepCard);

        // 摄像头
        LinearLayout c2 = card();
        LinearLayout ch = new LinearLayout(this);
        ch.setOrientation(LinearLayout.HORIZONTAL);
        ch.setGravity(Gravity.CENTER_VERTICAL);
        ch.addView(tv("摄像头", 13, SUB, false), new LinearLayout.LayoutParams(0, -2, 1f));
        camLive = tv("实时", 12, TXT, true);
        camLive.setPadding(dp(10), dp(5), dp(10), dp(5));
        camLive.setBackground(bgd(CARD2, LINEC));
        camLite = tv("省流", 12, SUB, false);
        camLite.setPadding(dp(10), dp(5), dp(10), dp(5));
        camLite.setBackground(bgd(CARD2, LINEC));
        TextView camFlipBtn = tv("翻转", 12, SUB, false);
        camFlipBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        camFlipBtn.setBackground(bgd(CARD2, LINEC));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-2, -2);
        cl.rightMargin = dp(6);
        ch.addView(camLive, cl);
        ch.addView(camLite, cl);
        camFlipBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                camFlip = !camFlip;
                if (camImg != null) camImg.setRotation(camFlip ? 180f : 0f);
                try { printers.get(idx).put("flip", camFlip); savePrefs(); } catch (Exception e) { }
                toast(camFlip ? "画面已翻转 180°" : "画面已恢复正向");
            }
        });
        ch.addView(camFlipBtn);

        TextView camAddBtn = tv("＋", 13, ACCENT, true);
        camAddBtn.setPadding(dp(10), dp(3), dp(6), dp(3));
        camAddBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { camDialog(-1); }
        });
        LinearLayout.LayoutParams cal = new LinearLayout.LayoutParams(-2, -2);
        cal.leftMargin = dp(4);
        ch.addView(camAddBtn, cal);
        c2.addView(ch);
        gap(8);

        // 摄像头切换 chips：点切换，长按编辑/删除
        final JSONArray cams = camsOf(cur());
        final int curCi = camIdxOf(cur());
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < cams.length(); i++) {
            final int fi = i;
            JSONObject co = cams.optJSONObject(i);
            String nm = co == null ? ("摄像头" + (i + 1)) : co.optString("name", "摄像头" + (i + 1));
            TextView ct = tv(nm, 12, i == curCi ? ACCENT : SUB, i == curCi);
            ct.setPadding(dp(10), dp(5), dp(10), dp(5));
            ct.setBackground(i == curCi ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
            ct.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try { cur().put("camIdx", fi); savePrefs(); } catch (Exception e) { }
                    setTab(TAB_DEVICE);
                }
            });
            ct.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) { camDialog(fi); return true; }
            });
            LinearLayout.LayoutParams cpl = new LinearLayout.LayoutParams(-2, -2);
            cpl.rightMargin = dp(6);
            chipRow.addView(ct, cpl);
        }
        if (cams.length() > 0) {
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(chipRow);
            c2.addView(hs);
            gap(8);
        }

        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(bgdc(0xFF000000, 12, LINEC));
        camImg = new ImageView(this);
        camImg.setScaleType(ImageView.ScaleType.CENTER_CROP);
        camFlip = printers.get(idx).optBoolean("flip", true);
        if (camFlip) camImg.setRotation(180f);
        frame.addView(camImg, new FrameLayout.LayoutParams(-1, -1));
        camStatus = tv("连接中…", 12, SUB, false);
        FrameLayout.LayoutParams fp = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        frame.addView(camStatus, fp);
        c2.addView(frame, new LinearLayout.LayoutParams(-1, dp(200)));

        LinearLayout camFoot = new LinearLayout(this);
        camFoot.setOrientation(LinearLayout.HORIZONTAL);
        camFoot.setGravity(Gravity.CENTER_VERTICAL);
        camFoot.setPadding(0, dp(8), 0, 0);
        camFoot.addView(tv("不出图？", 11, SUB, false), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView rstCam = tv("重启摄像头服务", 12, ACCENT, true);
        rstCam.setPadding(dp(8), dp(4), 0, dp(4));
        rstCam.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { confirmRestartCam(); }
        });
        camFoot.addView(rstCam);
        c2.addView(camFoot);
        addCard(c2);

        camLive.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setCamMode(true); }
        });
        camLite.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setCamMode(false); }
        });

        // 温度 + 操作
        LinearLayout c3 = card();
        c3.addView(tv("温度", 13, SUB, false));
        gap(10);
        LinearLayout tp = new LinearLayout(this);
        tp.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout tt1 = tempTile("喷嘴");
        tNoz = (TextView) tt1.getChildAt(1);
        tgNoz = (TextView) tt1.getChildAt(0);
        LinearLayout tt2 = tempTile("热床");
        tBed = (TextView) tt2.getChildAt(1);
        tgBed = (TextView) tt2.getChildAt(0);
        LinearLayout.LayoutParams tp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        tp1.rightMargin = dp(5);
        LinearLayout.LayoutParams tp2 = new LinearLayout.LayoutParams(0, -2, 1f);
        tp2.leftMargin = dp(5);
        tp.addView(tt1, tp1);
        tp.addView(tt2, tp2);
        c3.addView(tp);
        gap(14);

        LinearLayout ops = new LinearLayout(this);
        ops.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams opTop = new LinearLayout.LayoutParams(-1, -2);
        opTop.topMargin = dp(14);
        ops.setLayoutParams(opTop);
        btnPause = btn("暂停打印", WARN, 0x24FFAB00, 0x55CC8A00);
        btnStop = btn("取消打印", ERRC, 0x1FD9364A, 0x55D9364A);
        btnPause.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        btnStop.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        LinearLayout.LayoutParams op1 = new LinearLayout.LayoutParams(0, -2, 1f);
        op1.rightMargin = dp(5);
        op1.topMargin = 0;
        LinearLayout.LayoutParams op2 = new LinearLayout.LayoutParams(0, -2, 1f);
        op2.leftMargin = dp(5);
        op2.topMargin = 0;
        ops.addView(btnPause, op1);
        ops.addView(btnStop, op2);
        c1.addView(ops);

        btnPause.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                boolean paused = "继续打印".contentEquals(btnPause.getText());
                op(paused ? "/printer/print/resume" : "/printer/print/pause",
                        paused ? "已继续打印" : "已暂停");
            }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirm("取消打印？", "已打印的部分作废，且无法恢复。", "cancel", "已取消打印");
            }
        });
        addCard(c3);

        // 灯光
        LinearLayout cL = card();
        cL.addView(tv("灯光", 13, SUB, false));
        gap(8);
        lightBox = new LinearLayout(this);
        lightBox.setOrientation(LinearLayout.VERTICAL);
        cL.addView(lightBox);
        addCard(cL);
        loadLights();

        // 文件
        LinearLayout c4 = card();
        LinearLayout fh = new LinearLayout(this);
        fh.setOrientation(LinearLayout.HORIZONTAL);
        fh.setGravity(Gravity.CENTER_VERTICAL);
        fh.addView(tv("打印文件", 13, SUB, false), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView rf = tv("刷新", 12, SUB, false);
        rf.setPadding(dp(10), dp(4), 0, dp(4));
        rf.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { loadFiles(); }
        });
        fh.addView(rf);
        c4.addView(fh);
        gap(4);
        fileBox = new LinearLayout(this);
        fileBox.setOrientation(LinearLayout.VERTICAL);
        c4.addView(fileBox);
        addCard(c4);

        loadFiles();
        startPolling();
        setCamMode(camLiveMode);
    }

    ImageView mascot(int sizeDp, boolean circle) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(R.drawable.sagiri_face);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (circle) {
            iv.setBackground(bgdc(CARD2, sizeDp / 2, LINEC));
            iv.setClipToOutline(true);
        }
        return iv;
    }

    void header() {
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = tv(printers.get(idx).optString("name", "Arco"), 18, TXT, true);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        hd.addView(title, new LinearLayout.LayoutParams(0, -2, 1f));

        LinearLayout.LayoutParams avp = new LinearLayout.LayoutParams(dp(44), dp(44));
        avp.rightMargin = dp(8);
        hdAvatar = mascot(44, true);
        hd.addView(hdAvatar, avp);

        chip = tv("待机", 12, SUB, true);
        chip.setPadding(dp(11), dp(5), dp(11), dp(5));
        chip.setBackground(bgd(CARD2, LINEC));
        hd.addView(chip);

        TextView sw = tv("切换", 12, SUB, false);
        sw.setPadding(dp(12), dp(6), 0, dp(6));
        sw.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (printers.size() < 2) { setTab(TAB_SETTINGS); return; }
                idx = (idx + 1) % printers.size();
                savePrefs();
                setTab(TAB_DEVICE);
                toast("已切换到 " + printers.get(idx).optString("name"));
            }
        });
        hd.addView(sw);
        content.addView(hd);
        gap(6);

        boolean cOn = cloudOn();
        netTag = tv(cOn ? "官方云" : baseKind(), 11, cOn ? ACCENT : ("内网".equals(baseKind()) ? INFO : SUB), false);
        netTag.setPadding(dp(9), dp(3), dp(9), dp(3));
        netTag.setBackground(bgdc(CARD2, 8, LINEC));
        LinearLayout tagRow = new LinearLayout(this);
        tagRow.setOrientation(LinearLayout.HORIZONTAL);
        tagRow.setGravity(Gravity.CENTER_VERTICAL);
        tagRow.addView(netTag);
        content.addView(tagRow);
        gap(8);

        // 官方服务器切换（按这台打印机单独保存；每台机器的名字对应官方云里的同名设备）
        LinearLayout cloudRow = new LinearLayout(this);
        cloudRow.setOrientation(LinearLayout.HORIZONTAL);
        cloudRow.setGravity(Gravity.CENTER_VERTICAL);
        cloudRow.setPadding(dp(12), dp(7), dp(7), dp(7));
        cloudRow.setBackground(bgdc(cOn ? 0x22E8466F : CARD2, 12, cOn ? 0x80E8466F : LINEC));
        cloudRow.addView(tv("官方服务器", 12, cOn ? ACCENT : SUB, cOn), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView clSw = tv(cOn ? "开" : "关", 12, cOn ? Color.WHITE : TXT, true);
        clSw.setPadding(dp(14), dp(5), dp(14), dp(5));
        clSw.setBackground(cOn ? bgd(ACCENT, ACCENT) : bgdc(CARD2, 10, LINEC));
        cloudRow.addView(clSw);
        cloudRow.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleCloud(); }
        });
        content.addView(cloudRow);
        gap(4);
    }

// ---------- 控制页：官方服务器通道（Phrozen 官方云 REST 指令） ----------
    // 已实测可用的官方云接口（都是 POST /mobile/devices/{id}/xxx，body 里带自增的 sequence）：
    //   control/toolhead/move   {axis:"x|y|z", offset:mm, speed:mm/s}
    //   control/toolhead/home   {axisArray:["x","y","z"]}
    //   control/toolhead/stop   {}
    //   control/extruder/temperature {temperature}
    //   control/heater_bed/temperature {temperature}
    //   control/part_fan/speed  {speed:0-100}
    //   control/case_light      {enable:true|false}
    //   control/speed           {speed:50-120}
    void cloudControlPage() {
        JSONObject p = cur();
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(tv("运动控制 · 官方服务器通道", 18, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView sw = tv("切换设备", 12, SUB, false);
        sw.setPadding(dp(10), dp(6), 0, dp(6));
        sw.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (printers.size() < 2) { toast("只添加了一台"); return; }
                idx = (idx + 1) % printers.size();
                savePrefs();
                setTab(TAB_CONTROL);
            }
        });
        hd.addView(sw);
        content.addView(hd);
        content.addView(tv(p == null ? "Arco" : p.optString("name", "Arco"), 12, SUB, false));
        gap(12);

        // 实时状态
        LinearLayout cS = card();
        cS.addView(tv("实时状态 · 官方云每 3 秒刷新", 12, SUB, false));
        gap(6);
        cloudCtrlStatusTxt = tv("正在通过官方服务器读取这台打印机的状态…", 13, TXT, true);
        cloudCtrlStatusTxt.setLineSpacing(0, 1.25f);
        cS.addView(cloudCtrlStatusTxt);
        addCard(cS);

        // 步进
        LinearLayout cStep = card();
        cStep.addView(tv("步进距离", 12, SUB, false));
        gap(8);
        LinearLayout steps = new LinearLayout(this);
        steps.setOrientation(LinearLayout.HORIZONTAL);
        final int[] vals = {1, 10, 50, 100};
        for (int i = 0; i < 4; i++) {
            final int val = vals[i];
            TextView t = tv(val + "mm", 13, val == stepMm ? ACCENT : SUB, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(10), 0, dp(10));
            t.setBackground(val == stepMm ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
            stepChips[i] = t;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1f);
            lp.rightMargin = dp(6);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    stepMm = val;
                    for (int k = 0; k < 4; k++) {
                        boolean on = (vals[k] == val);
                        stepChips[k].setTextColor(on ? ACCENT : SUB);
                        stepChips[k].setBackground(on ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
                    }
                }
            });
            steps.addView(t, lp);
        }
        cStep.addView(steps);
        addCard(cStep);

        // 点动 + 回原点 + 停止运动
        LinearLayout cJog = card();
        cJog.addView(tv("点动", 12, SUB, false));
        gap(10);
        LinearLayout rowZ1 = new LinearLayout(this);
        rowZ1.setOrientation(LinearLayout.HORIZONTAL);
        rowZ1.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ1.addView(cloudJogBtn("Z+"), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ1.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowZ1);

        LinearLayout rowXY = new LinearLayout(this);
        rowXY.setOrientation(LinearLayout.HORIZONTAL);
        rowXY.addView(cloudJogBtn("X-"), new LinearLayout.LayoutParams(0, -2, 1f));
        Button home = btn("回原点", TXT, CARD2, LINEC);
        home.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, -2, 1f);
        hp.leftMargin = dp(6);
        hp.rightMargin = dp(6);
        home.setLayoutParams(hp);
        home.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("回原点")
                        .setMessage("通过官方云执行整机回原点（全部轴归位）。")
                        .setPositiveButton("执行", new DialogInterface.OnClickListener() {
                            public void onClick(DialogInterface d, int w) {
                                try {
                                    JSONArray arr = new JSONArray();
                                    arr.put("x"); arr.put("y"); arr.put("z");
                                    JSONObject body = new JSONObject();
                                    body.put("axisArray", arr);
                                    cloudCmd("control/toolhead/home", body, "回原点");
                                } catch (Exception e) { toast("回原点失败：" + e.getMessage()); }
                            }
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });
        rowXY.addView(home);
        rowXY.addView(cloudJogBtn("X+"), new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowXY);

        LinearLayout rowZ2 = new LinearLayout(this);
        rowZ2.setOrientation(LinearLayout.HORIZONTAL);
        rowZ2.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ2.addView(cloudJogBtn("Z-"), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ2.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowZ2);

        LinearLayout rowY = new LinearLayout(this);
        rowY.setOrientation(LinearLayout.HORIZONTAL);
        Button y1 = cloudJogBtn("Y-");
        Button y2 = cloudJogBtn("Y+");
        LinearLayout.LayoutParams yp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        yp1.rightMargin = dp(6);
        rowY.addView(y1, yp1);
        rowY.addView(y2, new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowY);

        gap(8);
        Button stopMove = btn("停止运动", WARN, 0x24FFAB00, 0x55CC8A00);
        stopMove.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { cloudCmd("control/toolhead/stop", new JSONObject(), "停止运动"); }
        });
        cJog.addView(stopMove);
        cJog.addView(tv("移动前需先回原点；打印过程中请勿点动。", 11, SUB, false));
        addCard(cJog);

        // 温度设定
        LinearLayout cT = card();
        cT.addView(tv("设定温度", 12, SUB, false));
        gap(8);
        LinearLayout trow1 = new LinearLayout(this);
        trow1.setOrientation(LinearLayout.HORIZONTAL);
        trow1.setGravity(Gravity.CENTER_VERTICAL);
        final EditText eNoz = input();
        eNoz.setHint("喷嘴温度");
        eNoz.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams ep1 = new LinearLayout.LayoutParams(0, -2, 1f);
        ep1.rightMargin = dp(8);
        ep1.topMargin = 0;
        trow1.addView(eNoz, ep1);
        Button bn = btn("设定", 0xFFFFFFFF, ACCENT, ACCENT);
        bn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bn.setLayoutParams(new LinearLayout.LayoutParams(dp(84), -2));
        bn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String s = eNoz.getText().toString().trim();
                if (s.length() == 0) { toast("先填温度"); return; }
                try {
                    JSONObject body = new JSONObject();
                    body.put("temperature", Integer.parseInt(s));
                    cloudCmd("control/extruder/temperature", body, "喷嘴目标 " + s + "°");
                } catch (Exception e) { toast("温度格式不对"); }
            }
        });
        trow1.addView(bn);
        cT.addView(trow1);

        gap(8);
        LinearLayout trow2 = new LinearLayout(this);
        trow2.setOrientation(LinearLayout.HORIZONTAL);
        trow2.setGravity(Gravity.CENTER_VERTICAL);
        final EditText eBed = input();
        eBed.setHint("热床温度");
        eBed.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams ep2 = new LinearLayout.LayoutParams(0, -2, 1f);
        ep2.rightMargin = dp(8);
        ep2.topMargin = 0;
        trow2.addView(eBed, ep2);
        Button bb = btn("设定", 0xFFFFFFFF, ACCENT, ACCENT);
        bb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bb.setLayoutParams(new LinearLayout.LayoutParams(dp(84), -2));
        bb.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String s = eBed.getText().toString().trim();
                if (s.length() == 0) { toast("先填温度"); return; }
                try {
                    JSONObject body = new JSONObject();
                    body.put("temperature", Integer.parseInt(s));
                    cloudCmd("control/heater_bed/temperature", body, "热床目标 " + s + "°");
                } catch (Exception e) { toast("温度格式不对"); }
            }
        });
        trow2.addView(bb);
        cT.addView(trow2);
        cT.addView(tv("填 0 表示关闭加热。官方云通道不支持「冲刷 / 进退料」，需要时请回到本地连接。", 11, SUB, false));
        addCard(cT);

        // 风扇 + 灯光
        LinearLayout cF = card();
        cF.addView(tv("风扇 / 灯光", 12, SUB, false));
        gap(8);
        LinearLayout frow = new LinearLayout(this);
        frow.setOrientation(LinearLayout.HORIZONTAL);
        int[] fanVals = {0, 50, 100};
        String[] fanNames = {"关", "50%", "100%"};
        for (int i = 0; i < 3; i++) {
            final int fv = fanVals[i];
            Button fb = btn(fanNames[i], TXT, CARD2, LINEC);
            fb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i < 2) fp.rightMargin = dp(6);
            fb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("speed", fv);
                        cloudCmd("control/part_fan/speed", body, "风扇 " + (fv == 0 ? "关闭" : fv + "%"));
                    } catch (Exception ignore) { }
                }
            });
            frow.addView(fb, fp);
        }
        cF.addView(frow);
        gap(8);
        cloudLightBtn = btn(cloudLightOn ? "关灯" : "开灯", TXT, CARD2, LINEC);
        cloudLightBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        cloudLightBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final boolean target = !cloudLightOn;
                try {
                    JSONObject body = new JSONObject();
                    body.put("enable", target);
                    cloudCmd("control/case_light", body, target ? "开灯" : "关灯");
                    cloudLightOn = target;
                    cloudLightBtn.setText(target ? "关灯" : "开灯");
                } catch (Exception ignore) { }
            }
        });
        cF.addView(cloudLightBtn);
        addCard(cF);

        // 速度倍率
        LinearLayout cSp = card();
        cSp.addView(tv("速度", 12, SUB, false));
        gap(8);
        LinearLayout sprow = new LinearLayout(this);
        sprow.setOrientation(LinearLayout.HORIZONTAL);
        int[] spVals = {50, 80, 100, 120};
        for (int i = 0; i < 4; i++) {
            final int sv = spVals[i];
            Button sb = btn(sv + "%", TXT, CARD2, LINEC);
            sb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
            LinearLayout.LayoutParams spl = new LinearLayout.LayoutParams(0, -2, 1f);
            if (i < 3) spl.rightMargin = dp(6);
            sb.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        JSONObject body = new JSONObject();
                        body.put("speed", sv);
                        cloudCmd("control/speed", body, "速度 " + sv + "%");
                    } catch (Exception ignore) { }
                }
            });
            sprow.addView(sb, spl);
        }
        cSp.addView(sprow);
        addCard(cSp);

        // 说明
        LinearLayout cN = card();
        cN.addView(tv("这一页的控制指令都经 Phrozen 官方服务器转发给打印机（官方 App 同款接口）：点动、回原点、停止运动、喷嘴 / 热床温度、风扇、灯光、速度。", 11, SUB, false));
        gap(4);
        cN.addView(tv("挤出进退料、校准、Z 偏移、解锁电机等官方云没有对应接口，仍请关掉「官方服务器」回到本地连接。", 11, SUB, false));
        addCard(cN);

        if (cloudDevObj != null) refreshCloudCtrlStatus(cloudDevObj);
        startCloudPolling();
    }

    Button cloudJogBtn(String label) {
        final String lab = label;
        Button b = btn(label, TXT, CARD2, LINEC);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String axis = lab.substring(0, 1).toLowerCase(Locale.US);
                int dir = lab.charAt(1) == '+' ? 1 : -1;
                try {
                    JSONObject body = new JSONObject();
                    body.put("axis", axis);
                    body.put("offset", stepMm * dir);
                    body.put("speed", "z".equals(axis) ? 5 : 10);
                    cloudCmd("control/toolhead/move", body, "点动 " + lab + " " + stepMm + "mm");
                } catch (Exception ignore) { }
            }
        });
        return b;
    }

    void cloudCmd(final String ep, final JSONObject body, final String label) {
        final JSONObject d = cloudDevObj;
        final String tk = cloudToken();
        if (d == null || tk.length() == 0) { toast("还没连上官方云设备，稍等几秒或到「设备」页重连"); return; }
        final String id = optS(d, "id");
        if (id.length() == 0) { toast("官方云设备缺少 id，无法操作"); return; }
        toast("正在发送「" + label + "」…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject b = new JSONObject();
                    if (body != null) {
                        java.util.Iterator<String> it = body.keys();
                        while (it.hasNext()) { String k = it.next(); b.put(k, body.get(k)); }
                    }
                    b.put("sequence", cloudSeq.getAndIncrement());
                    CloudApi.INSTANCE.cloudCmd(tk, id, ep, b);
                    ui.post(new Runnable() { public void run() { toast(label + " · 指令已发送"); } });
                    Thread.sleep(500);
                    cloudPollOnce();
                } catch (final Exception e) {
                    final String em = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    ui.post(new Runnable() { public void run() { toast(label + "失败：" + em); } });
                }
            }
        }, "cloud-cmd").start();
    }

    void refreshCloudCtrlStatus(JSONObject d) {
        if (cloudCtrlStatusTxt == null) return;
        String st = cloudStateLabel(optS(d, "state").toLowerCase(Locale.US));
        JSONObject f = d.optJSONObject("fdmStatus");
        if (f == null) {
            cloudCtrlStatusTxt.setText("状态：" + st + "\n（官方云还没返回这台打印机的实时状态，稍等几秒）");
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("状态：").append(st);
        JSONObject ex = f.optJSONObject("extruder");
        JSONObject bed = f.optJSONObject("heater_bed");
        if (ex != null) sb.append("\n喷嘴 ").append(Math.round(ex.optDouble("temperature", 0))).append("° / 目标 ").append(Math.round(ex.optDouble("target", 0))).append("°");
        if (bed != null) sb.append("　热床 ").append(Math.round(bed.optDouble("temperature", 0))).append("° / 目标 ").append(Math.round(bed.optDouble("target", 0))).append("°");
        JSONObject th = f.optJSONObject("toolhead");
        JSONArray pos = th == null ? null : th.optJSONArray("position");
        if (pos != null && pos.length() >= 3) {
            sb.append("\n位置 X ").append(fmt1(pos.optDouble(0))).append("  Y ").append(fmt1(pos.optDouble(1))).append("  Z ").append(fmt1(pos.optDouble(2)));
        }
        JSONObject pf = f.optJSONObject("part_fan");
        JSONObject gm = f.optJSONObject("gcode_move");
        JSONObject lt = f.optJSONObject("case_light_status");
        sb.append("\n风扇 ").append(pf == null ? "—" : (Math.round(pf.optDouble("speed", 0) * 100) + "%"));
        sb.append("　速度 ").append(gm == null ? "—" : (Math.round(gm.optDouble("speed_factor", 1) * 100) + "%"));
        if (lt != null) {
            cloudLightOn = lt.optBoolean("enable", false);
            sb.append("　灯光 ").append(cloudLightOn ? "开" : "关");
            if (cloudLightBtn != null) cloudLightBtn.setText(cloudLightOn ? "关灯" : "开灯");
        }
        cloudCtrlStatusTxt.setText(sb.toString());
    }

    String fmt1(double v) {
        return String.format(Locale.US, "%.1f", v);
    }

    // ---------- 控制页 ----------
    void controlPage() {
        if (cloudOn()) { cloudControlPage(); return; }
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(tv("运动控制", 18, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView sw = tv("切换设备", 12, SUB, false);
        sw.setPadding(dp(10), dp(6), 0, dp(6));
        sw.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (printers.size() < 2) { toast("只添加了一台"); return; }
                idx = (idx + 1) % printers.size();
                savePrefs();
                setTab(TAB_CONTROL);
            }
        });
        hd.addView(sw);
        content.addView(hd);
        content.addView(tv(printers.get(idx).optString("name", "Arco"), 12, SUB, false));
        gap(12);

        // 步进
        LinearLayout cStep = card();
        cStep.addView(tv("步进距离", 12, SUB, false));
        gap(8);
        LinearLayout steps = new LinearLayout(this);
        steps.setOrientation(LinearLayout.HORIZONTAL);
        int[] vals = {1, 10, 50, 100};
        for (int i = 0; i < 4; i++) {
            final int val = vals[i];
            TextView t = tv(val + "mm", 13, val == stepMm ? ACCENT : SUB, true);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, dp(10), 0, dp(10));
            t.setBackground(val == stepMm ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
            stepChips[i] = t;
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
            p.rightMargin = dp(6);
            t.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    stepMm = val;
                    for (int k = 0; k < 4; k++) {
                        boolean on = (k == indexOf(vals, val));
                        stepChips[k].setTextColor(on ? ACCENT : SUB);
                        stepChips[k].setBackground(on ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
                    }
                }
            });
            steps.addView(t, p);
        }
        cStep.addView(steps);
        addCard(cStep);

        // 十字键
        LinearLayout cJog = card();
        cJog.addView(tv("点动", 12, SUB, false));
        gap(10);

        LinearLayout rowZ1 = new LinearLayout(this);
        rowZ1.setOrientation(LinearLayout.HORIZONTAL);
        rowZ1.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ1.addView(jogBtn("Z+"), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ1.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowZ1);

        LinearLayout rowXY = new LinearLayout(this);
        rowXY.setOrientation(LinearLayout.HORIZONTAL);
        rowXY.addView(jogBtn("X-"), new LinearLayout.LayoutParams(0, -2, 1f));
        Button home = btn("回原点", TXT, CARD2, LINEC);
        home.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, -2, 1f);
        hp.leftMargin = dp(6);
        hp.rightMargin = dp(6);
        home.setLayoutParams(hp);
        home.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirm("回原点", "执行 G28，三轴全部归位。", "gcode:G28", "已执行回原点");
            }
        });
        rowXY.addView(home);
        rowXY.addView(jogBtn("X+"), new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowXY);

        LinearLayout rowZ2 = new LinearLayout(this);
        rowZ2.setOrientation(LinearLayout.HORIZONTAL);
        rowZ2.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ2.addView(jogBtn("Z-"), new LinearLayout.LayoutParams(0, -2, 1f));
        rowZ2.addView(new View(this), new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowZ2);

        LinearLayout rowY = new LinearLayout(this);
        rowY.setOrientation(LinearLayout.HORIZONTAL);
        Button y1 = jogBtn("Y-");
        Button y2 = jogBtn("Y+");
        LinearLayout.LayoutParams yp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        yp1.rightMargin = dp(6);
        rowY.addView(y1, yp1);
        rowY.addView(y2, new LinearLayout.LayoutParams(0, -2, 1f));
        cJog.addView(rowY);

        cJog.addView(tv("移动前需先回原点；打印过程中请勿点动。", 11, SUB, false));
        addCard(cJog);

        // 上传配置
        uploadCfgCard();

        // 校准
        LinearLayout cCal = card();
        cCal.addView(tv("校准", 12, SUB, false));
        gap(8);
        Button zt = btn("校准左右 Z", TXT, CARD2, LINEC);
        zt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        zt.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirm("校准左右 Z",
                        "执行 Z_TILT_ADJUST：探针在左右两点各测一次，自动修正两侧 Z 高度。需先回原点。",
                        "gcode:Z_TILT_ADJUST", "已开始校准左右 Z");
            }
        });
        cCal.addView(zt);
        cCal.addView(tv("第一层一边偏厚一边偏薄、或换过 Z 皮带后用。执行前请确认已回原点、探针已放下。", 11, SUB, false));
        addCard(cCal);

        // 温度设定
        LinearLayout cT = card();
        cT.addView(tv("设定温度", 12, SUB, false));
        gap(8);
        LinearLayout trow1 = new LinearLayout(this);
        trow1.setOrientation(LinearLayout.HORIZONTAL);
        trow1.setGravity(Gravity.CENTER_VERTICAL);
        final EditText eNoz = input();
        eNoz.setHint("喷嘴温度");
        eNoz.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams ep1 = new LinearLayout.LayoutParams(0, -2, 1f);
        ep1.rightMargin = dp(8);
        ep1.topMargin = 0;
        trow1.addView(eNoz, ep1);
        Button bn = btn("设定", 0xFFFFFFFF, ACCENT, ACCENT);
        bn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bn.setLayoutParams(new LinearLayout.LayoutParams(dp(84), -2));
        bn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String s = eNoz.getText().toString().trim();
                if (s.length() == 0) { toast("先填温度"); return; }
                gcode("M104 S" + s, "喷嘴目标已设为 " + s + "°");
            }
        });
        trow1.addView(bn);
        cT.addView(trow1);

        gap(8);
        LinearLayout trow2 = new LinearLayout(this);
        trow2.setOrientation(LinearLayout.HORIZONTAL);
        trow2.setGravity(Gravity.CENTER_VERTICAL);
        final EditText eBed = input();
        eBed.setHint("热床温度");
        eBed.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams ep2 = new LinearLayout.LayoutParams(0, -2, 1f);
        ep2.rightMargin = dp(8);
        ep2.topMargin = 0;
        trow2.addView(eBed, ep2);
        Button bb = btn("设定", 0xFFFFFFFF, ACCENT, ACCENT);
        bb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        bb.setLayoutParams(new LinearLayout.LayoutParams(dp(84), -2));
        bb.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String s = eBed.getText().toString().trim();
                if (s.length() == 0) { toast("先填温度"); return; }
                gcode("M140 S" + s, "热床目标已设为 " + s + "°");
            }
        });
        trow2.addView(bb);
        cT.addView(trow2);
        addCard(cT);

        // 挤出 & 电机
        LinearLayout cE = card();
        cE.addView(tv("冲刷 / 进退料（全自动）", 12, SUB, false));
        gap(6);
        feedStatus = tv("点一下自动加热并挤出；30 秒内可反复点，最后一次后 30 秒降温", 11, SUB, false);
        cE.addView(feedStatus);
        gap(10);

        LinearLayout erow = new LinearLayout(this);
        erow.setOrientation(LinearLayout.HORIZONTAL);
        Button e1 = btn("退料 50mm", WARN, 0x24FFAB00, 0x55CC8A00);
        Button e2 = btn("进料 150mm", 0xFFFFFFFF, ACCENT, ACCENT);
        e1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        LinearLayout.LayoutParams epa = new LinearLayout.LayoutParams(0, -2, 1f);
        epa.rightMargin = dp(6);
        erow.addView(e1, epa);
        erow.addView(e2, new LinearLayout.LayoutParams(0, -2, 1f));
        cE.addView(erow);
        gap(8);

        LinearLayout tips = new LinearLayout(this);
        tips.setOrientation(LinearLayout.HORIZONTAL);
        final TextView t1 = tv("退料 " + unloadTemp + "°C", 11, SUB, false);
        t1.setBackground(bgdc(CARD2, 8, LINEC));
        t1.setPadding(dp(9), dp(5), dp(9), dp(5));
        TextView t2 = tv("进料 250°C · 150mm", 11, SUB, false);
        t2.setBackground(bgdc(CARD2, 8, LINEC));
        t2.setPadding(dp(9), dp(5), dp(9), dp(5));
        LinearLayout.LayoutParams tp2 = new LinearLayout.LayoutParams(-2, -2);
        tp2.leftMargin = dp(6);
        tips.addView(t1);
        tips.addView(t2, tp2);
        cE.addView(tips);
        cE.addView(tv("进料 150mm 用来冲掉前一种颜色，不够就再点；退料 50mm 用于换料前收回。", 11, SUB, false));

        Button unmotor = btn("解锁电机 (M84)", TXT, CARD2, LINEC);
        unmotor.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirm("解锁电机", "关闭所有电机，轴可以手动拖动。", "gcode:M84", "电机已解锁");
            }
        });
        cE.addView(unmotor);
        addCard(cE);

        // 手动挤出（Fluidd 同款：距离 + 速度）
        LinearLayout cM = card();
        cM.addView(tv("手动挤出", 12, SUB, false));
        gap(8);

        LinearLayout rDist = new LinearLayout(this);
        rDist.setOrientation(LinearLayout.HORIZONTAL);
        rDist.setGravity(Gravity.CENTER_VERTICAL);
        TextView lDist = tv("挤出距离", 12, SUB, false);
        lDist.setWidth(dp(72));
        rDist.addView(lDist);
        final EditText eDist = input();
        eDist.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        eDist.setText("10");
        LinearLayout.LayoutParams dp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        dp1.topMargin = 0;
        rDist.addView(eDist, dp1);
        rDist.addView(tv("mm", 12, SUB, false));
        cM.addView(rDist);

        gap(14);
        LinearLayout rSpeed = new LinearLayout(this);
        rSpeed.setOrientation(LinearLayout.HORIZONTAL);
        rSpeed.setGravity(Gravity.CENTER_VERTICAL);
        TextView lSpeed = tv("挤出速度", 12, SUB, false);
        lSpeed.setWidth(dp(72));
        rSpeed.addView(lSpeed);
        final EditText eSpeed = input();
        eSpeed.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        eSpeed.setText("5");
        LinearLayout.LayoutParams sp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        sp1.topMargin = 0;
        rSpeed.addView(eSpeed, sp1);
        TextView unit = tv("mm/s", 12, SUB, false);
        unit.setPadding(dp(8), 0, 0, 0);
        rSpeed.addView(unit);
        cM.addView(rSpeed);

        gap(14);
        LinearLayout rUnload = new LinearLayout(this);
        rUnload.setOrientation(LinearLayout.HORIZONTAL);
        rUnload.setGravity(Gravity.CENTER_VERTICAL);
        TextView lUnload = tv("退料温度", 12, SUB, false);
        lUnload.setWidth(dp(72));
        rUnload.addView(lUnload);
        final EditText eUnload = input();
        eUnload.setInputType(InputType.TYPE_CLASS_NUMBER);
        eUnload.setText(String.valueOf(unloadTemp));
        LinearLayout.LayoutParams up1 = new LinearLayout.LayoutParams(0, -2, 1f);
        up1.topMargin = 0;
        rUnload.addView(eUnload, up1);
        TextView uunit = tv("°C", 12, SUB, false);
        uunit.setPadding(dp(8), 0, 0, 0);
        rUnload.addView(uunit);
        cM.addView(rUnload);
        cM.addView(tv("可填 120–300°C：PLA 冷拔 130–150 就很干净，PETG/ABS 换料用 160–220。", 11, SUB, false));

        eUnload.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s2, int a, int b2, int c) { }
            public void onTextChanged(CharSequence s2, int a, int b2, int c) { }
            public void afterTextChanged(Editable e2) {
                int v2 = parseInt(eUnload, unloadTemp);
                if (v2 < 120) v2 = 120;
                if (v2 > 300) v2 = 300;
                unloadTemp = v2;
                sp.edit().putInt("unloadTemp", unloadTemp).apply();
                t1.setText("退料 " + unloadTemp + "°C");
            }
        });

        gap(12);
        final TextView mFlow = tv("", 11, SUB, false);
        mFlow.setText("体积流量 ≈ " + flowOf(eDist, eSpeed) + " mm³/s");
        cM.addView(mFlow);

        TextWatcher tw = new TextWatcher() {
            public void beforeTextChanged(CharSequence s2, int a, int b2, int c) { }
            public void onTextChanged(CharSequence s2, int a, int b2, int c) { }
            public void afterTextChanged(Editable e2) {
                mFlow.setText("体积流量 ≈ " + flowOf(eDist, eSpeed) + " mm³/s");
            }
        };
        eDist.addTextChangedListener(tw);
        eSpeed.addTextChangedListener(tw);

        gap(10);
        LinearLayout mrow = new LinearLayout(this);
        mrow.setOrientation(LinearLayout.HORIZONTAL);
        Button back = btn("回抽", WARN, 0x24FFAB00, 0x55CC8A00);
        Button push = btn("挤出", 0xFFFFFFFF, ACCENT, ACCENT);
        LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        bp1.rightMargin = dp(6);
        bp1.topMargin = 0;
        LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(0, -2, 1f);
        bp2.topMargin = 0;
        mrow.addView(back, bp1);
        mrow.addView(push, bp2);
        cM.addView(mrow);
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { manualExtrude(-1, eDist, eSpeed); }
        });
        push.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { manualExtrude(1, eDist, eSpeed); }
        });
        final TextView coldBtn = tv("", 14, SUB, true);
        coldBtn.setGravity(Gravity.CENTER);
        coldBtn.setPadding(0, dp(14), 0, dp(14));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-1, -2);
        clp.topMargin = dp(14);
        clp.bottomMargin = dp(4);
        coldBtn.setLayoutParams(clp);
        coldBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                coldOk = !coldOk;
                sp.edit().putBoolean("coldOk", coldOk).apply();
                refreshColdBtn((TextView) v);
            }
        });
        cM.addView(coldBtn);
        refreshColdBtn(coldBtn);
        addCard(cM);

        // Z 轴偏移
        LinearLayout cZ = card();
        cZ.addView(tv("Z 轴偏移", 12, SUB, false));
        gap(6);
        zOffTxt = tv("当前 0.000 mm", 16, TXT, true);
        cZ.addView(zOffTxt);
        gap(14);

        LinearLayout zsteps = new LinearLayout(this);
        zsteps.setOrientation(LinearLayout.HORIZONTAL);
        final double[] zvals = {0.005, 0.01, 0.025, 0.05};
        String[] znames = {"0.005", "0.01", "0.025", "0.05"};
        for (int i = 0; i < 4; i++) {
            final double zv = zvals[i];
            final int idx2 = i;
            TextView t3 = tv(znames[i], 12, zv == zStep ? ACCENT : SUB, true);
            t3.setGravity(Gravity.CENTER);
            t3.setPadding(0, dp(9), 0, dp(9));
            t3.setBackground(zv == zStep ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
            zChips[i] = t3;
            LinearLayout.LayoutParams p3 = new LinearLayout.LayoutParams(0, -2, 1f);
            p3.rightMargin = dp(6);
            t3.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    zStep = zv;
                    for (int k = 0; k < 4; k++) {
                        boolean on = (k == idx2);
                        zChips[k].setTextColor(on ? ACCENT : SUB);
                        zChips[k].setBackground(on ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
                    }
                }
            });
            zsteps.addView(t3, p3);
        }
        cZ.addView(zsteps);

        gap(12);
        LinearLayout zrow = new LinearLayout(this);
        zrow.setOrientation(LinearLayout.HORIZONTAL);
        Button zDown = btn("降低 ▼", WARN, 0x24FFAB00, 0x55CC8A00);
        Button zUp = btn("抬高 ▲", 0xFFFFFFFF, ACCENT, ACCENT);
        LinearLayout.LayoutParams zp1 = new LinearLayout.LayoutParams(0, -2, 1f);
        zp1.rightMargin = dp(6);
        zp1.topMargin = 0;
        LinearLayout.LayoutParams zp2 = new LinearLayout.LayoutParams(0, -2, 1f);
        zp2.topMargin = 0;
        zrow.addView(zDown, zp1);
        zrow.addView(zUp, zp2);
        cZ.addView(zrow);
        cZ.addView(tv("降低＝喷嘴更贴近床（首层更压），抬高＝间隙变大。打印首层时点，立刻生效。", 11, SUB, false));
        addCard(cZ);

        zDown.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { zAdjust(-zStep); }
        });
        zUp.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { zAdjust(zStep); }
        });

        e1.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { feedSequence(-1); }
        });
        e2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { feedSequence(1); }
        });
        refreshZ();
    }

    int indexOf(int[] arr, int v) {
        for (int i = 0; i < arr.length; i++) if (arr[i] == v) return i;
        return 0;
    }

    Button jogBtn(String label) {
        final String lab = label;
        Button b = btn(label, TXT, CARD2, LINEC);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String axis = lab.substring(0, 1);
                int dir = lab.charAt(1) == '+' ? 1 : -1;
                int dist = stepMm * dir;
                int feed = "Z".equals(axis) ? 300 : 600;
                gcode("G91\nG1 " + axis + dist + " F" + feed + "\nG90", "已移动 " + lab + " " + stepMm + "mm");
            }
        });
        return b;
    }

    int unloadTemp = 160;
    boolean coldOk = false;

    // 局域网优先：一台机器可同时存外网地址(host)与局域网地址(lan)
    boolean lanFirst = true;
    volatile boolean lanOk = true;
    Thread lanWatch = null;
    TextView netTag = null;

    void refreshColdBtn(TextView b) {
        b.setText(coldOk ? "低温挤出：已开启" : "低温挤出：已关闭");
        b.setTextColor(coldOk ? 0xFFFFFFFF : SUB);
        b.setBackground(coldOk ? bgd(ACCENT, ACCENT) : bgdc(CARD2, 12, LINEC));
    }

    void feedSequence(final int dir) {
        if (busyFeed) { toast("正在加热/挤出，请稍等"); return; }
        final String b = base();
        if (b == null) return;
        final int temp = dir > 0 ? 250 : unloadTemp;
        final int dist = dir > 0 ? 150 : -50;
        final String doneLabel = dir > 0 ? "已进料 150mm" : "已退料 50mm";
        final String tempTag = dir > 0 ? "250°C" : unloadTemp + "°C";
        busyFeed = true;
        postFeed("检查状态…");

        new Thread(new Runnable() {
            public void run() {
                try {
                    String st = printState(b);
                    if ("printing".equals(st) || "paused".equals(st)) {
                        postFeed("已取消：正在打印");
                        postFeedToast("打印中不能进退料");
                        return;
                    }

                    double cur = extruderTemp(b);
                    // 目标温度高于当前就加热，低于当前就等它降下来（冷拔必须真的到低温）
                    if (Math.abs(cur - temp) > 6) {
                        String lbl = cur < temp ? "加热中" : "降温中";
                        postFeed(lbl + " " + (int) cur + "/" + temp + "°C");
                        gscript(b, "M104 S" + temp);
                        boolean reached = false;
                        long t0 = System.currentTimeMillis();
                        while (System.currentTimeMillis() - t0 < 300000) {
                            Thread.sleep(1000);
                            cur = extruderTemp(b);
                            postFeed(lbl + " " + (int) cur + "/" + temp + "°C");
                            if (cur >= temp - 6 && cur <= temp + 10) { reached = true; break; }
                        }
                        if (!reached) {
                            gscript(b, "M104 S0");
                            postFeed("温度没到 " + temp + "°C，已关闭加热");
                            postFeedToast("温度未到位（" + (int) cur + "°C）");
                            return;
                        }
                    }

                    postFeed("挤出中…");
                    moveExtruder(b, dist, 6.7, temp < 170 && coldOk);
                    postFeed(doneLabel + " · 30 秒内可继续点");
                    postFeedToast(doneLabel);
                    startCool(b);
                } catch (Exception e) {
                    postFeed("失败：" + e.getMessage());
                    postFeedToast("失败：" + e.getMessage());
                } finally {
                    busyFeed = false;
                }
            }
        }).start();
    }

    // 冷却倒计时：每次都重置，以最后一次点击为准
    Runnable coolTick = new Runnable() {
        public void run() {
            if (coolLeft > 0) {
                postFeed("可继续点 · " + coolLeft + " 秒后降温");
                coolLeft--;
                ui.postDelayed(coolTick, 1000);
                return;
            }
            final String b = coolBase;
            postFeed("降温中…");
            new Thread(new Runnable() {
                public void run() {
                    try {
                        String st = printState(b);
                        if ("printing".equals(st) || "paused".equals(st)) {
                            postFeed("正在打印，跳过降温");
                            return;
                        }
                        gscript(b, "M104 S0");
                        postFeed("喷嘴已降温（目标 0°C）");
                        postFeedToast("喷嘴已开始降温");
                    } catch (Exception e) {
                        postFeed("降温失败：" + e.getMessage());
                    }
                }
            }).start();
        }
    };

    void startCool(final String b) {
        ui.post(new Runnable() {
            public void run() {
                coolBase = b;
                coolLeft = 30;
                ui.removeCallbacks(coolTick);
                ui.postDelayed(coolTick, 1000);
            }
        });
    }

    String printState(String b) throws Exception {
        return new JSONObject(http(b + "/printer/objects/query?print_stats", "GET"))
                .getJSONObject("result").getJSONObject("status").getJSONObject("print_stats")
                .optString("state", "standby");
    }

    double extruderTemp(String b) throws Exception {
        return new JSONObject(http(b + "/printer/objects/query?extruder", "GET"))
                .getJSONObject("result").getJSONObject("status").getJSONObject("extruder")
                .optDouble("temperature", 0);
    }

    void zAdjust(double delta) {
        String sgn = String.format(Locale.US, "%.3f", delta);
        gcode("SET_GCODE_OFFSET Z_ADJUST=" + sgn + " MOVE=1 MOVE_SPEED=50",
                (delta > 0 ? "抬高 " : "降低 ") + String.format(Locale.US, "%.3f", Math.abs(delta)) + "mm");
        ui.postDelayed(new Runnable() {
            public void run() { refreshZ(); }
        }, 900);
    }

    void refreshZ() {
        final String b = base();
        if (b == null) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONArray org = new JSONObject(http(b + "/printer/objects/query?gcode_move", "GET"))
                            .getJSONObject("result").getJSONObject("status").getJSONObject("gcode_move")
                            .getJSONArray("homing_origin");
                    final double z = org.optDouble(2, 0);
                    ui.post(new Runnable() {
                        public void run() {
                            if (zOffTxt != null) {
                                zOffTxt.setText(String.format(Locale.US, "当前 %+.3f mm", z));
                                zOffTxt.setTextColor(Math.abs(z) > 0.0001 ? ACCENT : TXT);
                            }
                        }
                    });
                } catch (Exception e) { }
            }
        }).start();
    }

    String flowOf(EditText d, EditText v) {
        double mm = parseD(d, 10);
        double sp = parseD(v, 5);
        return String.format(Locale.US, "%.1f", sp * 2.405);
    }

    int parseInt(EditText e, int def) {
        try {
            String t = e.getText().toString().trim();
            return t.length() == 0 ? def : Integer.parseInt(t);
        } catch (Exception ex) { return def; }
    }

    double parseD(EditText e, double def) {
        try { return Double.parseDouble(e.getText().toString().trim()); } catch (Exception ex) { return def; }
    }

    /** 推挤出机：正常走 G1 E，低于 min_extrude_temp 被拒时按需退回 FORCE_MOVE */
    void moveExtruder(String b, double mm, double speedMmS, boolean allowForceMove) throws Exception {
        String cmd = "G91\nG1 E" + String.format(Locale.US, "%.2f", mm)
                + " F" + (int) Math.round(speedMmS * 60) + "\nG90";
        try {
            gscript(b, cmd);
            return;
        } catch (Exception e) {
            String m = String.valueOf(e.getMessage());
            boolean tooCold = m.contains("minimum temp") || m.contains("min_extrude_temp") || m.contains("below minimum");
            if (!tooCold || !allowForceMove) throw e;
        }
        // 固件温度限制绕不过去，用 FORCE_MOVE 直接驱动挤出机电机
        gscript(b, "FORCE_MOVE STEPPER=extruder DISTANCE=" + String.format(Locale.US, "%.2f", mm)
                + " VELOCITY=" + String.format(Locale.US, "%.1f", Math.max(1.0, Math.min(speedMmS, 10.0))));
    }

    void manualExtrude(int dir, EditText d, EditText v) {
        boolean cold = coldOk;
        double mm = parseD(d, 10);
        double sp = parseD(v, 5);
        if (mm <= 0) { toast("距离要大于 0"); return; }
        if (sp <= 0) { toast("速度要大于 0"); return; }
        if (mm > 300) mm = 300;
        if (sp > 30) sp = 30;
        int f = (int) Math.round(sp * 60);
        final double dist = dir * mm;
        final double spd = sp;
        final String b = base();
        final boolean allowCold = cold;
        final String lab = (dir > 0 ? "挤出 " : "回抽 ") + String.format(Locale.US, "%.1f", mm) + "mm @" + String.format(Locale.US, "%.1f", sp) + "mm/s";
        toast("发送中…");
        new Thread(new Runnable() {
            public void run() {
                try {
                    if (b == null) throw new Exception("没选打印机");
                    moveExtruder(b, dist, spd, allowCold);
                    toast(lab + " 已发送");
                } catch (Exception e) {
                    String m = String.valueOf(e.getMessage());
                    if (m.contains("force_move") || m.contains("Unknown command") || m.contains("未知命令")) {
                        toast("低温推送需要在 printer.cfg 加 [force_move] enable_force_move: True，或把 min_extrude_temp 改成 120");
                    } else {
                        toast("失败：" + (m.length() > 110 ? m.substring(0, 110) + "…" : m));
                    }
                }
            }
        }).start();
    }

    void gscript(String base, String script) throws Exception {
        String json = "{\"script\":\"" + esc(script) + "\"}";
        httpPost(base + "/printer/gcode/script", json);
    }

    void postFeed(final String s) {
        ui.post(new Runnable() {
            public void run() { if (feedStatus != null) feedStatus.setText(s); }
        });
    }

    void postFeedToast(final String s) {
        ui.post(new Runnable() {
            public void run() { toast(s); }
        });
    }

    void gcode(final String script, final String okText) {
        final String b = base();
        if (b == null) return;
        busy = true;
        toast("发送中…");
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try { httpPost(b + "/printer/gcode/script", "{\"script\":\"" + esc(script) + "\"}"); }
                catch (Exception e) { err = e.getMessage(); }
                final String ferr = err;
                ui.post(new Runnable() {
                    public void run() {
                        busy = false;
                        toast(ferr == null ? okText : ("被拒绝：" + ferr));
                        new Thread(new Runnable() { public void run() { pollOnce(); } }).start();
                    }
                });
            }
        }).start();
    }

    // ---------- 上传配置 ----------
    void uploadCfgCard() {
        LinearLayout c = card();
        c.addView(tv("上传配置", 12, SUB, false));
        gap(8);
        c.addView(tv("一次把这套配置传进机器的 config 目录：", 11, SUB, false));
        gap(6);
        c.addView(tv("beep.cfg　蜂鸣器唱歌，打印结束放《小星星》", 11, SUB, false));
        c.addView(tv("addon.cfg　校准左右 Z 用；校准网床前也会先回零，防刮板", 11, SUB, false));
        c.addView(tv("printer_gcode_macro.cfg　修复原厂自动调平失效", 11, SUB, false));
        gap(6);
        c.addView(tv("原文件先备份成 xxx-时间.cfg.bak；printer.cfg 只补 [include beep.cfg]、[include addon.cfg] 两行（已有就跳过）；最后重启 Klipper。", 11, SUB, false));
        gap(10);
        String lastUp = sp.getString("uploadLast", "");
        if (lastUp.length() > 0) {
            TextView lu = tv("上次：" + lastUp, 11, SUB, false);
            c.addView(lu);
            gap(4);
        }
        String lastCrash = sp.getString("lastCrash", "");
        if (lastCrash.length() > 0) {
            c.addView(tv("上次崩溃：" + firstLines(lastCrash, 4), 11, 0xFFB00020, false));
            TextView copy = tv("复制崩溃日志", 12, ACCENT, true);
            copy.setPadding(dp(2), dp(6), dp(2), dp(6));
            copy.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    try {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("arco crash", sp.getString("lastCrash", "")));
                        toast("已复制，粘到聊天窗口发我");
                    } catch (Exception e) { toast("复制失败：" + e); }
                }
            });
            c.addView(copy);
            gap(4);
        }
        final TextView log = tv("", 11, SUB, false);
        Button go = btn("上传并重启 Klipper", 0xFFFFFFFF, ACCENT, ACCENT);
        go.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        go.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                new AlertDialog.Builder(MainActivity.this)
                    .setTitle("上传配置")
                    .setMessage("会覆盖机器上的三个文件：\nbeep.cfg（蜂鸣器唱歌）\naddon.cfg（校准左右 Z，网床校准前先回零）\nprinter_gcode_macro.cfg（修复自动调平）\n\n原文件先备份成 xxx-时间.cfg.bak；printer.cfg 补两行 include；最后重启 Klipper。打印中的机器不要做。")
                    .setPositiveButton("开始", new DialogInterface.OnClickListener() {
                        public void onClick(DialogInterface d, int w) { runUploadCfg(log); }
                    })
                    .setNegativeButton("取消", null)
                    .show();
            }
        });
        c.addView(go);
        if (log.getParent() == null) c.addView(log);
        addCard(c);
    }

    void runUploadCfg(final TextView log) {
        final String b = base();
        if (b == null) { toast("先选一台机器"); return; }
        log.setText("");
        busy = true;          // 上传期间停掉每秒轮询，别跟上传抢同一条隧道
        keepScreen(true);     // 别让屏幕熄灭把进程带走
        new Thread(new Runnable() {
            public void run() {
                try {
                    String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
                    byte[] beep = rawRes(R.raw.beep);
                    byte[] addon = rawRes(R.raw.addon);
                    byte[] macro = rawRes(R.raw.printer_gcode_macro);

                    stepLog(log, "1/5 检查机器现状");
                    byte[] cfgBytes = download(b + "/server/files/config/printer.cfg");
                    String patched = patchIncludes(new String(cfgBytes, "UTF-8"));
                    boolean needBeep = !cfgLanded(b, "beep.cfg", beep.length);
                    boolean needAddon = !cfgLanded(b, "addon.cfg", addon.length);
                    boolean needPrinter = patched != null;
                    boolean needMacro = !cfgLanded(b, "printer_gcode_macro.cfg", macro.length);
                    if (!needBeep && !needAddon && !needPrinter && !needMacro) {
                        stepLog(log, "三项都已就位，无需重传");
                        stepLog(log, "重启 Klipper");
                        httpPost(b + "/printer/firmware_restart", "{}");
                        stepLog(log, "完成：Klipper 已重启");
                        return;
                    }
                    stepLog(log, "待办：" + (needBeep ? "beep " : "") + (needAddon ? "addon " : "")
                            + (needPrinter ? "printer.cfg两行 " : "") + (needMacro ? "宏文件" : ""));

                    stepLog(log, "2/5 备份（服务端直接复制，不下载）");
                    if (needBeep) backupIfExists(b, "beep.cfg", ts);
                    if (needAddon) backupIfExists(b, "addon.cfg", ts);
                    if (needPrinter) backupCfg(b, "printer.cfg", ts, cfgBytes);
                    if (needMacro) backupIfExists(b, "printer_gcode_macro.cfg", ts);

                    stepLog(log, "3/5 上传 beep.cfg、addon.cfg");
                    if (needBeep) upFile(log, b, "beep.cfg", beep);
                    if (needAddon) upFile(log, b, "addon.cfg", addon);

                    stepLog(log, "4/5 上传 printer_gcode_macro.cfg");
                    if (needMacro) {
                        upFile(log, b, "printer_gcode_macro.cfg", macro);
                    } else {
                        stepLog(log, "宏文件已就位，跳过");
                    }

                    stepLog(log, "5/5 检查 printer.cfg 的 include");
                    if (needPrinter) {
                        upFile(log, b, "printer.cfg", patched.getBytes("UTF-8"));
                        stepLog(log, "printer.cfg 已补上 include");
                    } else {
                        stepLog(log, "两行 include 都在，printer.cfg 不动");
                    }

                    stepLog(log, "重启 Klipper");
                    httpPost(b + "/printer/firmware_restart", "{}");
                    stepLog(log, "完成：配置已生效，Klipper 已重启");
                    try { Thread.sleep(4000); } catch (Exception ignore) { }
                } catch (Throwable e) {
                    stepLog(log, "失败：" + shortErr(e) + "；再点一次会跳过已完成的步骤");
                } finally {
                    busy = false;
                    keepScreen(false);
                    new Thread(new Runnable() { public void run() { pollOnce(); } }).start();
                }
            }
        }).start();
    }

    void keepScreen(final boolean on) {
        runOnUiThread(new Runnable() {
            public void run() {
                try {
                    if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                } catch (Throwable ignore) { }
            }
        });
    }

    /** 追加一行到 files/upload.log，方便事后查卡在哪一步 */
    void trace(String s) {
        try {
            FileWriter w = new FileWriter(new File(getFilesDir(), "upload.log"), true);
            w.write(new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date()) + " " + s + "\n");
            w.close();
        } catch (Throwable ignore) { }
    }

    /** 上传一个文件：失败重试；回包异常但文件已经落盘（大小对得上）也算成功 */
    void upFile(final TextView log, String b, String name, byte[] data) throws Exception {
        Exception last = null;
        for (int i = 0; i < 3; i++) {
            try {
                uploadCfg(b, name, data);
                return;
            } catch (Throwable e) {
                last = new Exception(shortErr(e));
                if (cfgLanded(b, name, data.length)) {
                    stepLog(log, name + " 回包异常，但文件已落盘（" + data.length + " 字节），继续");
                    return;
                }
                stepLog(log, name + " 第 " + (i + 1) + " 次失败：" + shortErr(e) + "，重试");
                try { Thread.sleep(1500); } catch (Exception ignore) { }
            }
        }
        throw last;
    }

    boolean cfgLanded(String b, String name, int size) {
        try {
            JSONArray a = new JSONObject(http(b + "/server/files/list?root=config", "GET")).getJSONArray("result");
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                if (name.equals(o.optString("path")) && o.optInt("size") == size) return true;
            }
        } catch (Throwable ignore) { }
        return false;
    }

    String shortErr(Throwable e) {
        String m = String.valueOf(e);
        if (m.indexOf("Exception: ") >= 0) m = m.substring(m.indexOf("Exception: ") + 11);
        if (m.length() > 120) m = m.substring(0, 120) + "…";
        return m;
    }

    void installCrashLog() {
        try {
            final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
            Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
                public void uncaughtException(Thread t, Throwable e) {
                    try {
                        StringWriter sw = new StringWriter();
                        e.printStackTrace(new PrintWriter(sw));
                        String s = sw.toString();
                        if (s.length() > 6000) s = s.substring(0, 6000);
                        sp.edit().putString("lastCrash", s).commit();
                    } catch (Throwable ignore) { }
                    if (prev != null) prev.uncaughtException(t, e);
                }
            });
        } catch (Throwable ignore) { }
    }

    String firstLines(String s, int n) {
        String[] a = s.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length && i < n; i++) {
            if (sb.length() > 0) sb.append("\n");
            sb.append(a[i]);
        }
        return sb.toString();
    }

    void stepLog(final TextView log, final String s) {
        try { sp.edit().putString("uploadLast", s).commit(); } catch (Throwable ignore) { }
        trace(s);
        ui.post(new Runnable() {
            public void run() {
                log.setText(log.getText().length() == 0 ? s : log.getText() + "\n" + s);
            }
        });
    }

    byte[] rawRes(int id) throws Exception {
        InputStream is = getResources().openRawResource(id);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) bo.write(buf, 0, n);
        is.close();
        return bo.toByteArray();
    }

    String bakName(String name, String ts) {
        if (name.endsWith(".cfg")) return name.substring(0, name.length() - 4) + "-" + ts + ".cfg.bak";
        return name + "-" + ts + ".bak";
    }

    void backupCfg(String b, String name, String ts, byte[] known) throws Exception {
        String dest = bakName(name, ts);
        if (copyOnServer(b, name, dest)) return;
        byte[] d = known != null ? known : download(b + "/server/files/config/" + name);
        uploadCfg(b, dest, d);
    }

    void backupIfExists(String b, String name, String ts) throws Exception {
        String dest = bakName(name, ts);
        if (copyOnServer(b, name, dest)) return;
        try {
            byte[] d = download(b + "/server/files/config/" + name);
            uploadCfg(b, dest, d);
        } catch (Throwable e) {
            String m = String.valueOf(e.getMessage());
            if (String.valueOf(e).indexOf("404") >= 0 || m.indexOf("404") >= 0) return;
            throw e;
        }
    }

    boolean copyOnServer(String b, String path, String dest) {
        try {
            httpPost(b + "/server/files/copy",
                    "{\"root\":\"config\",\"path\":\"" + path + "\",\"dest\":\"" + dest + "\"}");
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Moonraker 上传：multipart，root=config */
    String uploadCfg(String b, String name, byte[] data) throws Exception {
        String boundary = "arco" + System.currentTimeMillis();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bo.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"root\"\r\n\r\nconfig\r\n").getBytes("UTF-8"));
        bo.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name + "\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes("UTF-8"));
        bo.write(data);
        bo.write(("\r\n--" + boundary + "--\r\n").getBytes("UTF-8"));

        HttpURLConnection c = open(b + "/server/files/upload");
        c.setConnectTimeout(10000);
        c.setReadTimeout(90000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        c.setFixedLengthStreamingMode(bo.size());
        OutputStream os = c.getOutputStream();
        os.write(bo.toByteArray());
        os.close();
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String s = is == null ? "" : readAll(is);
        if (code >= 400) throw new Exception(httpFail(code) + " " + s);
        return s;
    }

    /** 只补 include，已有的一行都不动；不需要改就返回 null */
    String patchIncludes(String src) {
        boolean crlf = src.indexOf("\r\n") >= 0;
        String t = src.replace("\r\n", "\n");
        String[] lines = t.split("\n", -1);
        boolean hasG = false, hasB = false, hasA = false;
        for (String ln : lines) {
            String x = ln.trim().toLowerCase(Locale.US);
            if (x.indexOf("[include") == 0) {
                if (x.indexOf("printer_gcode_macro.cfg") >= 0) hasG = true;
                if (x.indexOf("beep.cfg") >= 0) hasB = true;
                if (x.indexOf("addon.cfg") >= 0) hasA = true;
            }
        }
        if (hasG && hasB && hasA) return null;

        int last = -1;
        for (int i = 0; i < lines.length && i < 40; i++) {
            if (lines[i].trim().toLowerCase(Locale.US).indexOf("[include") == 0) last = i;
        }
        ArrayList<String> add = new ArrayList<String>();
        if (!hasG) add.add("[include printer_gcode_macro.cfg]");
        if (!hasB) add.add("[include beep.cfg]");
        if (!hasA) add.add("[include addon.cfg]");

        int at = last < 0 ? Math.min(2, lines.length) : last + 1;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i == at) for (int k = 0; k < add.size(); k++) sb.append(add.get(k)).append('\n');
            sb.append(lines[i]);
            if (i < lines.length - 1) sb.append('\n');
        }
        String joined = sb.toString();
        return crlf ? joined.replace("\n", "\r\n") : joined;
    }

    // ---------- 调平页 ----------
    void levelingPage() {
        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(tv("调平", 18, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView rf = tv("刷新", 12, SUB, false);
        rf.setPadding(dp(10), dp(6), 0, dp(6));
        rf.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { fetchMesh(); }
        });
        hd.addView(rf);
        content.addView(hd);
        content.addView(tv(printers.get(idx).optString("name", "Arco"), 12, SUB, false));
        gap(12);

        LinearLayout c1 = card();
        c1.addView(tv("床网调平", 12, SUB, false));
        gap(8);
        Button g28 = btn("回原点 (G28)", TXT, CARD2, LINEC);
        g28.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirm("回原点", "执行 G28，三轴全部归位。", "gcode:G28", "已回原点");
            }
        });
        c1.addView(g28);

        Button bm = btn("开始自动调平", 0xFFFFFFFF, ACCENT, ACCENT);
        bm.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                confirm("自动调平",
                        "执行 BED_MESH_CALIBRATE：逐点探测后生成床网并应用。建议热床先预热到打印温度，热胀会影响基准。",
                        "gcode:BED_MESH_CALIBRATE", "已开始自动调平");
            }
        });
        c1.addView(bm);
        c1.addView(tv("调平过程中不要碰机器，震动会把探针读数带偏。", 11, SUB, false));
        addCard(c1);

        LinearLayout c2 = card();
        c2.addView(tv("床网数据", 12, SUB, false));
        gap(6);
        meshInfo = tv("读取中…", 12, SUB, false);
        c2.addView(meshInfo);
        meshRange = tv("—", 12, SUB, false);
        c2.addView(meshRange);
        gap(10);

        meshView = new BedMeshView(this);
        c2.addView(meshView, new LinearLayout.LayoutParams(-1, dp(300)));
        c2.addView(tv("蓝＝低、绿＝接近基准、红＝高；格内数字是探测点实际高度（mm）。", 11, SUB, false));
        c2.addView(tv("方位：屏幕下方＝机身前方（Y 小），上方＝后方（Y 大）；左＝X 小，右＝X 大。坐标轴刻度单位 mm。", 11, SUB, false));
        addCard(c2);

        startMesh();
        fetchMesh();
    }

    void startMesh() {
        stopMesh();
        if (base() == null) return;
        meshSched = Executors.newSingleThreadScheduledExecutor();
        meshSched.scheduleWithFixedDelay(new Runnable() {
            public void run() { fetchMesh(); }
        }, 0, 3, TimeUnit.SECONDS);
    }

    void stopMesh() {
        if (meshSched != null) { meshSched.shutdownNow(); meshSched = null; }
    }

    void fetchMesh() {
        final String b = base();
        if (b == null) return;
        new Thread(new Runnable() {
            public void run() {
                JSONObject bmo = null;
                String err = null;
                try {
                    bmo = new JSONObject(http(b + "/printer/objects/query?bed_mesh", "GET"))
                            .getJSONObject("result").getJSONObject("status").getJSONObject("bed_mesh");
                } catch (Exception e) { err = e.getMessage(); }

                final JSONObject fbm = bmo;
                final String ferr = err;
                ui.post(new Runnable() {
                    public void run() {
                        if (meshInfo == null) return;
                        if (fbm == null) {
                            meshInfo.setText("读取失败：" + ferr);
                            return;
                        }
                        JSONArray pm = fbm.optJSONArray("probed_matrix");
                        double[][] data = parseMatrix(pm);
                        if (data == null) {
                            meshInfo.setText("还没有床网数据，先点上面的「开始自动调平」");
                            meshRange.setText("—");
                            meshView.setData(null, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
                            return;
                        }
                        int rows = data.length, cols = data[0].length;
                        String prof = fbm.optString("profile_name", "");
                        JSONArray mnA = fbm.optJSONArray("mesh_min");
                        JSONArray mxA = fbm.optJSONArray("mesh_max");
                        double gx0 = Double.NaN, gx1 = Double.NaN, gy0 = Double.NaN, gy1 = Double.NaN;
                        if (mnA != null && mnA.length() >= 2 && mxA != null && mxA.length() >= 2) {
                            gx0 = mnA.optDouble(0, Double.NaN);
                            gy0 = mnA.optDouble(1, Double.NaN);
                            gx1 = mxA.optDouble(0, Double.NaN);
                            gy1 = mxA.optDouble(1, Double.NaN);
                        }
                        boolean geo = !Double.isNaN(gx0) && !Double.isNaN(gx1)
                                && !Double.isNaN(gy0) && !Double.isNaN(gy1);
                        meshInfo.setText("探测阵列 " + cols + " × " + rows
                                + (geo ? String.format(Locale.US, "　·　X %.0f–%.0f mm / Y %.0f–%.0f mm",
                                        gx0, gx1, gy0, gy1) : "")
                                + (prof.length() > 0 ? "　·　profile：" + prof : ""));
                        final double fgx0 = gx0, fgx1 = gx1, fgy0 = gy0, fgy1 = gy1;

                        double mn = Double.MAX_VALUE, mx = -Double.MAX_VALUE;
                        for (double[] row : data) {
                            for (double v : row) {
                                if (Double.isNaN(v)) continue;
                                if (v < mn) mn = v;
                                if (v > mx) mx = v;
                            }
                        }
                        if (mx == -Double.MAX_VALUE) {
                            meshRange.setText("数据无效");
                            meshView.setData(null, Double.NaN, Double.NaN, Double.NaN, Double.NaN);
                            return;
                        }
                        meshRange.setText(String.format(Locale.US,
                                "最低 %.3f mm　·　最高 %.3f mm　·　极差 %.3f mm", mn, mx, mx - mn));
                        meshView.setData(data, fgx0, fgx1, fgy0, fgy1);
                    }
                });
            }
        }).start();
    }

    double[][] parseMatrix(JSONArray pm) {
        if (pm == null || pm.length() == 0) return null;
        int rows = pm.length();
        int cols = 0;
        for (int r = 0; r < rows; r++) {
            JSONArray line = pm.optJSONArray(r);
            if (line != null && line.length() > cols) cols = line.length();
        }
        if (cols == 0) return null;
        double[][] d = new double[rows][cols];
        for (int r = 0; r < rows; r++) {
            JSONArray line = pm.optJSONArray(r);
            for (int c = 0; c < cols; c++) {
                if (line == null || c >= line.length() || line.isNull(c)) d[r][c] = Double.NaN;
                else d[r][c] = line.optDouble(c, Double.NaN);
            }
        }
        return d;
    }


    // ---------- G-code 预览页 ----------
    void previewPage(final String path) {
        stopPreviewFollow();
        gpPreview = null;
        content.removeAllViews();
        lastCard = null;
        tab = TAB_DEVICE;
        if (navD != null) {
            navD.setTextColor(ACCENT);
            navC.setTextColor(SUB);
            navL.setTextColor(SUB);
            navS.setTextColor(SUB);
        }

        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = tv("‹ 设备", 14, SUB, false);
        back.setPadding(0, dp(4), dp(12), dp(4));
        back.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setTab(TAB_DEVICE); }
        });
        hd.addView(back);
        hd.addView(tv("G-code 预览", 18, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        content.addView(hd);
        gap(10);

        LinearLayout c = card();
        TextView fn = tv(path, 12, SUB, false);
        fn.setSingleLine(true);
        fn.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        c.addView(fn);
        pvStatus = tv("准备中…", 11, SUB, false);
        pvStatus.setPadding(0, dp(6), 0, 0);
        c.addView(pvStatus);
        gap(8);

        pvView = new PreviewView(this);
        pvView.setBackground(bgdc(0xFFFFF7FA, 12, LINEC));
        pvView.setClipToOutline(true);
        c.addView(pvView, new LinearLayout.LayoutParams(-1, dp(400)));
        gap(10);

        layerTxt = tv("第 0 / 0 层", 13, TXT, true);
        c.addView(layerTxt);
        layerSeek = new SeekBar(this);
        layerSeek.setMax(0);
        c.addView(layerSeek, new LinearLayout.LayoutParams(-1, dp(42)));
        layerSeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar sb, int p2, boolean fromUser) {
                if (!fromUser || pvView == null) return;
                pvView.setUpTo(p2);
                updateLayerText();
            }
            public void onStartTrackingTouch(SeekBar sb) { }
            public void onStopTrackingTouch(SeekBar sb) {
                if (followLayer) setFollow(false);
            }
        });

        LinearLayout fRow = new LinearLayout(this);
        fRow.setOrientation(LinearLayout.HORIZONTAL);
        fRow.setGravity(Gravity.CENTER_VERTICAL);
        fRow.setPadding(0, dp(6), 0, 0);
        fRow.addView(tv("跟随打印进度", 12, SUB, false), new LinearLayout.LayoutParams(0, -2, 1f));
        followChip = tv(followLayer ? "开" : "关", 12, followLayer ? ACCENT : SUB, true);
        followChip.setGravity(Gravity.CENTER);
        followChip.setPadding(dp(16), dp(7), dp(16), dp(7));
        followChip.setBackground(followLayer ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
        followChip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { setFollow(!followLayer); }
        });
        fRow.addView(followChip);
        c.addView(fRow);

        c.addView(tv("等轴投影：左右拖动画面可旋转。灰线是当前层以下的路径，粉色是当前层；拖动滑块换层。", 11, SUB, false));
        addCard(c);

        loadPreview(path);
    }

    void loadPreview(final String path) {
        final String b = base();
        if (b == null) return;
        pvStatus.setText("下载并解析中…");
        new Thread(new Runnable() {
            public void run() {
                GPreview g = null;
                String err = null;
                try {
                    String txt = httpText(b + "/server/files/gcodes/" + enc(path));
                    g = parseGcode(txt);
                } catch (Exception e) { err = e.getMessage(); }
                final GPreview fg = g;
                final String fe = err;
                ui.post(new Runnable() {
                    public void run() {
                        if (pvStatus == null || pvView == null) return;
                        if (fe != null) { pvStatus.setText("读取失败：" + fe); return; }
                        if (fg == null || fg.layers.isEmpty()) {
                            pvStatus.setText("这个文件里没有挤出路径（可能还没切片）");
                            return;
                        }
                        gpPreview = fg;
                        pvView.setPreview(fg);
                        layerSeek.setMax(fg.layers.size() - 1);
                        layerSeek.setProgress(0);
                        pvView.setUpTo(0);
                        updateLayerText();
                        pvStatus.setText("共 " + fg.layers.size() + " 层　·　" + fg.segCount + " 段路径");
                        if (followLayer) startPreviewFollow();
                    }
                });
            }
        }).start();
    }

    void updateLayerText() {
        if (gpPreview == null || layerTxt == null || pvView == null) return;
        int L = gpPreview.layers.size();
        int i = Math.min(pvView.upTo, L - 1);
        layerTxt.setText("第 " + (i + 1) + " / " + L + " 层　·　Z "
                + String.format(Locale.US, "%.2f", gpPreview.layers.get(i).z) + " mm");
    }

    void setFollow(boolean on) {
        followLayer = on;
        if (followChip != null) {
            followChip.setText(on ? "开" : "关");
            followChip.setTextColor(on ? ACCENT : SUB);
            followChip.setBackground(on ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
        }
        if (on) startPreviewFollow();
        else stopPreviewFollow();
    }

    void startPreviewFollow() {
        stopPreviewFollow();
        if (base() == null) return;
        pvSched = Executors.newSingleThreadScheduledExecutor();
        pvSched.scheduleWithFixedDelay(new Runnable() {
            public void run() { fetchPreviewProgress(); }
        }, 0, 2, TimeUnit.SECONDS);
    }

    void stopPreviewFollow() {
        if (pvSched != null) { pvSched.shutdownNow(); pvSched = null; }
    }

    void fetchPreviewProgress() {
        final String b = base();
        if (b == null) return;
        try {
            JSONObject st = new JSONObject(http(b
                    + "/printer/objects/query?virtual_sdcard&print_stats&display_status", "GET"))
                    .getJSONObject("result").getJSONObject("status");
            double p2 = st.has("display_status") ? st.getJSONObject("display_status").optDouble("progress", 0) : 0;
            if (p2 <= 0.02 && st.has("virtual_sdcard")) {
                p2 = st.getJSONObject("virtual_sdcard").optDouble("progress", 0);
            }
            final double fp = p2 < 0 ? 0 : (p2 > 1 ? 1 : p2);
            ui.post(new Runnable() {
                public void run() {
                    if (!followLayer || gpPreview == null || layerSeek == null || pvView == null) return;
                    int L = gpPreview.layers.size();
                    int li = (int) Math.round(fp * (L - 1));
                    if (li < 0) li = 0;
                    if (li > L - 1) li = L - 1;
                    layerSeek.setProgress(li);
                    pvView.setUpTo(li);
                    updateLayerText();
                    if (pvStatus != null)
                        pvStatus.setText("共 " + L + " 层　·　已打印到第 " + (li + 1)
                                + " 层（" + Math.round(fp * 100) + "%）");
                }
            });
        } catch (Exception ignore) { }
    }

    String httpText(String url) throws Exception {
        HttpURLConnection c = open(url);
        c.setConnectTimeout(8000);
        c.setReadTimeout(40000);
        c.setRequestProperty("Accept", "*/*");
        int code = c.getResponseCode();
        if (code >= 400) throw new Exception(httpFail(code));
        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String l;
        while ((l = br.readLine()) != null) sb.append(l).append('\n');
        br.close();
        return sb.toString();
    }

    void ensureSlice() {
        if (sliceView != null) return;
        try {
            sliceView = com.arco.slicer.SlicerTab.create(this);
            sliceHost.addView(sliceView, new FrameLayout.LayoutParams(-1, -1));
        } catch (Throwable e) {
            toast("切片页加载失败：" + e);
        }
    }

    // ---------- 设置页 ----------
    void toggleLanFirst(TextView b) {
        lanFirst = !lanFirst;
        sp.edit().putBoolean("lanFirst", lanFirst).apply();
        lanOk = true;
        b.setText(lanFirst ? "优先内网：已开启" : "优先内网：已关闭");
        b.setTextColor(lanFirst ? 0xFFFFFFFF : SUB);
        b.setBackground(lanFirst ? bgd(ACCENT, ACCENT) : bgdc(CARD2, 12, LINEC));
        refreshNetTag();
    }

    void settingsPage() {
        LinearLayout cloudCard = card();
        LinearLayout cloudRow = new LinearLayout(this);
        cloudRow.setOrientation(LinearLayout.HORIZONTAL);
        cloudRow.setGravity(Gravity.CENTER_VERTICAL);
        cloudRow.addView(tv("Phrozen 官方云（试验）", 14, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        cloudRow.addView(tv("打开 ›", 13, ACCENT, true));
        cloudCard.addView(cloudRow);
        cloudCard.addView(tv("用 PhrozenGO 账号登录并扫码绑定；绑定后在设备页打开「官方服务器」开关，就能看官方云的状态 / 实时画面 / 截图，并做暂停 / 继续 / 停止。", 11, SUB, false));
        cloudCard.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, CloudActivity.class));
            }
        });
        addCard(cloudCard);

        LinearLayout cLf = card();
        cLf.addView(tv("线路", 12, SUB, false));
        gap(4);
        final TextView lfBtn = tv(lanFirst ? "优先内网：已开启" : "优先内网：已关闭", 14, lanFirst ? 0xFFFFFFFF : SUB, true);
        lfBtn.setGravity(Gravity.CENTER);
        lfBtn.setPadding(0, dp(14), 0, dp(14));
        lfBtn.setBackground(lanFirst ? bgd(ACCENT, ACCENT) : bgdc(CARD2, 12, LINEC));
        lfBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleLanFirst((TextView) v); }
        });
        cLf.addView(lfBtn);
        gap(6);
        cLf.addView(tv("开着时：每 3 秒探一次内网地址，通了走内网、断了立刻退回外网地址，恢复后自动切回。关掉就一直用外网地址。", 11, SUB, false));
        addCard(cLf);

        LinearLayout hd = new LinearLayout(this);
        hd.setOrientation(LinearLayout.HORIZONTAL);
        hd.setGravity(Gravity.CENTER_VERTICAL);
        hd.addView(tv("打印机", 18, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        content.addView(hd);
        gap(12);

        for (int i = 0; i < printers.size(); i++) {
            final int fi = i;
            LinearLayout row = card();
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.addView(tv(printers.get(i).optString("name"), 15, TXT, true));
            TextView u = tv(printers.get(i).optString("host"), 11, SUB, false);
            u.setSingleLine(true);
            u.setEllipsize(TextUtils.TruncateAt.END);
            texts.addView(u);
            String ln = printers.get(i).optString("lan", "");
            if (ln.length() > 0) {
                TextView lv = tv("内网 " + ln, 11, INFO, false);
                lv.setSingleLine(true);
                lv.setEllipsize(TextUtils.TruncateAt.END);
                texts.addView(lv);
            }
            String au = printers.get(i).optString("user", "");
            if (au.length() > 0) {
                TextView av = tv("账号 " + au + "　（访问口令已启用）", 11, ACCENT, false);
                av.setSingleLine(true);
                texts.addView(av);
            }
            line.addView(texts, new LinearLayout.LayoutParams(0, -2, 1f));

            TextView ed = tv("编辑", 12, SUB, true);
            ed.setPadding(dp(10), dp(6), dp(10), dp(6));
            ed.setBackground(bgd(CARD2, LINEC));
            ed.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { editDialog(fi); }
            });
            line.addView(ed);

            TextView st = tv(i == idx ? "当前" : "切换", 12, i == idx ? ACCENT : SUB, true);
            st.setPadding(dp(10), dp(6), dp(10), dp(6));
            st.setBackground(bgd(CARD2, LINEC));
            st.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    idx = fi; savePrefs(); setTab(TAB_SETTINGS);
                }
            });
            line.addView(st);

            TextView del = tv("删除", 12, ERRC, false);
            del.setPadding(dp(10), dp(6), 0, dp(6));
            del.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    printers.remove(fi);
                    if (idx >= printers.size()) idx = 0;
                    savePrefs();
                    if (printers.isEmpty()) { nav.setVisibility(View.GONE); showSetup(); }
                    else setTab(TAB_SETTINGS);
                }
            });
            line.addView(del);

            row.addView(line);
            addCard(row);
        }

        Button add = btn("+ 添加打印机", TXT, CARD2, LINEC);
        add.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { addDialog(); }
        });
        content.addView(add);

        gap(6);
        LinearLayout keep = card();
        keep.addView(tv("后台保活（通知进度不掉线）", 13, SUB, false));
        keep.addView(tv(aliveStatus(), 12, batteryIgnored() ? SUB : WARN, false));
        keep.addView(tv("已内置：前台服务 + 唤醒锁 + 15 分钟闹钟 + 系统定时任务 + 开机自启。"
                + "系统层面还需要放行电池优化和自启动，否则后台会被冻结。", 11, SUB, false));
        Button k1 = btn("放行电池优化", TXT, CARD2, LINEC);
        k1.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { askBattery(); }
        });
        keep.addView(k1);
        Button k2 = btn("自启动 / 后台运行（" + brand() + "）", TXT, CARD2, LINEC);
        k2.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openAutoStart(); }
        });
        keep.addView(k2);
        addCard(keep);

        gap(6);
        LinearLayout alertCard = card();
        LinearLayout alRow = new LinearLayout(this);
        alRow.setOrientation(LinearLayout.HORIZONTAL);
        alRow.setGravity(Gravity.CENTER_VERTICAL);
        alRow.addView(tv("打印完成时提醒", 13, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        final boolean doneOn = sp.getBoolean("doneAlert", true);
        TextView doneChip = tv(doneOn ? "声音 + 震动" : "静音", 12, doneOn ? ACCENT : SUB, doneOn);
        doneChip.setPadding(dp(10), dp(6), dp(10), dp(6));
        doneChip.setBackground(doneOn ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
        doneChip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                sp.edit().putBoolean("doneAlert", !doneOn).apply();
                setTab(TAB_SETTINGS);
            }
        });
        alRow.addView(doneChip);
        alertCard.addView(alRow);
        alertCard.addView(tv("打印完成、取消或出错时，用系统提示音与震动提醒；进度通知本身保持安静，不会一直响。", 11, SUB, false));
        addCard(alertCard);

        gap(6);
        LinearLayout stat = card();
        stat.addView(tv("使用统计", 12, SUB, false));
        gap(6);
        LinearLayout sr1 = new LinearLayout(this);
        sr1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout sr2 = new LinearLayout(this);
        sr2.setOrientation(LinearLayout.HORIZONTAL);
        statTime = tile(sr1, "累计打印");
        statFil = tile(sr1, "累计用料");
        statJobs = tile(sr2, "任务次数");
        statLong = tile(sr2, "最长单次");
        LinearLayout.LayoutParams srp = new LinearLayout.LayoutParams(-1, -2);
        srp.bottomMargin = dp(6);
        stat.addView(sr1, srp);
        stat.addView(sr2);
        stat.addView(tv("数据来自 Moonraker 历史库，换固件或清库会归零。", 11, SUB, false));
        addCard(stat);
        loadStats();

        gap(6);
        LinearLayout info = card();
        info.addView(tv("说明", 13, SUB, false));
        info.addView(tv("地址填网页端入口，只到端口：端口用机器转发出来的那个（frpc 里配的，比如 8808），不用带 / 后面的路径。多台机器各填各的端口。\n账号密码填服务器那层访问口令，留空表示不需要。服务器没开口令时留空即可。\n摄像头地址留空时自动使用 /webcam 默认路径，并沿用同一组凭据。", 12, SUB, false));
        addCard(info);

        gap(6);
        LinearLayout qrCard = card();
        TextView qrTxt = tv("支持一下作者，请我喝杯奶茶吧", 13, ACCENT, true);
        qrTxt.setGravity(Gravity.CENTER);
        qrCard.addView(qrTxt);
        ImageView qv = new ImageView(this);
        qv.setImageResource(R.drawable.qr_support);
        qv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(196), dp(196));
        qlp.gravity = Gravity.CENTER_HORIZONTAL;
        qlp.topMargin = dp(10);
        qrCard.addView(qv, qlp);
        TextView qrTip = tv("微信扫码", 11, SUB, false);
        qrTip.setGravity(Gravity.CENTER);
        qrTip.setPadding(0, dp(8), 0, 0);
        qrCard.addView(qrTip);
        addCard(qrCard);

        gap(6);
        LinearLayout repoCard = card();
        LinearLayout rpRow = new LinearLayout(this);
        rpRow.setOrientation(LinearLayout.HORIZONTAL);
        rpRow.setGravity(Gravity.CENTER_VERTICAL);
        rpRow.addView(tv("GitHub 仓库", 13, TXT, true), new LinearLayout.LayoutParams(0, -2, 1f));
        rpRow.addView(tv("打开 ↗", 12, ACCENT, true));
        repoCard.addView(rpRow);
        TextView repoUrl = tv("github.com/d-dgif/PhrozenArco", 11, SUB, false);
        repoCard.addView(repoUrl);
        repoCard.addView(tv("源码和更新记录都在里面，装新版本前可以先看一眼更新记录。", 11, SUB, false));
        repoCard.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { openRepo(); }
        });
        addCard(repoCard);
    }

    static final String REPO_URL = "https://github.com/d-dgif/PhrozenArco";

    void openRepo() {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable e) {
            toast("没有可用的浏览器");
        }
    }

    void loadStats() {
        final String b = base();
        if (b == null) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    JSONObject t = new JSONObject(http(b + "/server/history/totals", "GET"))
                            .getJSONObject("result").getJSONObject("job_totals");
                    final double sec = t.optDouble("total_print_time", 0);
                    final double fil = t.optDouble("total_filament_used", 0);
                    final int jobs = t.optInt("total_jobs", 0);
                    final double lng = t.optDouble("longest_print", 0);
                    ui.post(new Runnable() {
                        public void run() {
                            int hh = (int) (sec / 3600), mm2 = (int) ((sec % 3600) / 60);
                            if (statTime != null) statTime.setText(hh + " 时 " + mm2 + " 分");
                            if (statFil != null) statFil.setText(String.format(Locale.US, "%.1f m", fil / 1000.0));
                            if (statJobs != null) statJobs.setText(jobs + " 次");
                            if (statLong != null) statLong.setText(hm(lng));
                        }
                    });
                } catch (Exception e) { }
            }
        }).start();
    }

    void addDialog() { printerDialog(-1); }

    void editDialog(int i) { printerDialog(i); }

    void printerDialog(final int edit) {
        JSONObject old = (edit >= 0 && edit < printers.size()) ? printers.get(edit) : null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), 0);
        box.addView(tv("名称", 12, SUB, false));
        final EditText n1 = input();
        n1.setHint("客厅 Arco");
        if (old != null) n1.setText(old.optString("name", ""));
        box.addView(n1);
        gap(10);
        box.addView(tv("外网地址", 12, SUB, false));
        final EditText n2 = input();
        n2.setHint("http://外网地址");
        n2.setText(old == null ? "http://" : old.optString("host", ""));
        box.addView(n2);
        gap(10);
        box.addView(tv("内网地址（可选，优先走内网，连不上自动退回外网）", 12, SUB, false));
        final EditText n6 = input();
        n6.setHint("内网填这里");
        if (old != null) n6.setText(old.optString("lan", ""));
        box.addView(n6);
        gap(10);
        box.addView(tv("账号密码（服务器开了访问口令才用得上，可留空）", 12, SUB, false));
        final EditText n4 = input();
        n4.setHint("用户名");
        n4.setInputType(InputType.TYPE_CLASS_TEXT);
        if (old != null) n4.setText(old.optString("user", ""));
        box.addView(n4);
        final EditText n5 = input();
        n5.setHint("密码");
        n5.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        if (old != null) n5.setText(old.optString("pass", ""));
        box.addView(n5);
        gap(10);
        box.addView(tv("摄像头地址（可留空）", 12, SUB, false));
        final EditText n3 = input();
        n3.setHint("留空即自动");
        if (old != null) n3.setText(old.optString("cam", ""));
        box.addView(n3);

        TextView test = tv("测试连接", 12, ACCENT, true);
        test.setGravity(Gravity.CENTER);
        test.setPadding(0, dp(10), 0, dp(6));
        test.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                final String host = normHost(n2.getText().toString());
                if (host.length() == 0) { toast("地址不能为空"); return; }
                final String u = n4.getText().toString().trim();
                final String p = n5.getText().toString();
                toast("正在连接…");
                new Thread(new Runnable() {
                    public void run() {
                        String msg;
                        try { probe(host, u, p); msg = "连通了"; }
                        catch (Exception e) { msg = e.toString().replace("java.lang.Exception: ", ""); }
                        final String fm = msg;
                        ui.post(new Runnable() { public void run() { toast(fm); } });
                    }
                }).start();
            }
        });
        box.addView(test);

        new AlertDialog.Builder(this)
            .setTitle(edit < 0 ? "添加打印机" : "编辑打印机")
            .setView(box)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    String host = normHost(n2.getText().toString());
                    String lan = normHost(n6.getText().toString());
                    String cam = normHost(n3.getText().toString());
                    if (host.length() == 0) { toast("地址不能为空"); return; }
                    try {
                        JSONObject o = old == null ? new JSONObject() : new JSONObject(old.toString());
                        String nm = n1.getText().toString().trim();
                        o.put("name", nm.length() == 0 ? "Arco" : nm);
                        o.put("host", host);
                        if (lan.length() > 0) o.put("lan", lan); else o.remove("lan");
                        o.put("user", n4.getText().toString().trim());
                        o.put("pass", n5.getText().toString());
                        if (cam.length() > 0) o.put("cam", cam); else o.remove("cam");
                        if (old == null) {
                            printers.add(o);
                            idx = printers.size() - 1;
                        } else {
                            printers.set(edit, o);
                        }
                        savePrefs();
                    } catch (Exception e) { }
                    nav.setVisibility(View.VISIBLE);
                    setTab(TAB_SETTINGS);
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    void confirmRestartCam() {
        new AlertDialog.Builder(this)
            .setTitle("重启摄像头服务")
            .setMessage("会在这台机器上执行 crowsnest 重启，约 10 秒后自动重连画面。")
            .setPositiveButton("重启", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) { restartCamService(); }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    void restartCamService() {
        final String b = base();
        if (b == null) return;
        toast("正在重启摄像头服务…");
        new Thread(new Runnable() {
            public void run() {
                String msg;
                try {
                    String r = httpPost(b + "/machine/services/restart?service=crowsnest", "{}");
                    if (r.contains("\"result\"") && r.contains("ok")) msg = "摄像头服务已重启";
                    else {
                        // 老固件里服务名可能不是 crowsnest
                        r = httpPost(b + "/machine/services/restart?service=mjpg-streamer", "{}");
                        msg = (r.contains("ok")) ? "已重启 mjpg-streamer" : ("返回：" + r);
                    }
                } catch (Exception e) {
                    msg = "重启失败：" + e;
                }
                final String fm = msg;
                ui.post(new Runnable() {
                    public void run() {
                        toast(fm);
                        ui.postDelayed(new Runnable() {
                            public void run() { camStart(); }
                        }, 10000);
                    }
                });
            }
        }).start();
    }

    // ---------- 摄像头管理 ----------
    void camDialog(final int edit) {
        JSONObject p = cur();
        if (p == null) return;
        // 编辑时用「存下来的原始数组」，不是 camsOf 的解析结果，
        // 否则自动模式（auto）会被解析成某条线路的具体地址再写回去
        final JSONArray a = new JSONArray();
        JSONArray st = p.optJSONArray("cams");
        if (st != null) for (int i = 0; i < st.length(); i++) {
            JSONObject c = st.optJSONObject(i);
            if (c != null) { try { a.put(new JSONObject(c.toString())); } catch (Exception ignore) { } }
        }
        JSONObject old = edit >= 0 ? a.optJSONObject(edit) : null;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), 0);
        box.addView(tv("名称", 12, SUB, false));
        final EditText n1 = input();
        n1.setHint("主机位");
        n1.setText(old == null ? ("摄像头" + (a.length() + 1)) : old.optString("name", ""));
        box.addView(n1);
        gap(10);
        box.addView(tv("地址（填到 /webcam/ 这一段就行）", 12, SUB, false));
        final EditText n2 = input();
        n2.setHint("http://你的服务器IP:8808/webcam/");
        n2.setText(old == null ? "" : old.optString("url", ""));
        box.addView(n2);
        box.addView(tv("留空＝自动：用这台机器自己的 /webcam/，跟着当前线路走（在家走内网、出门走外网），线路一变自动重连。要借用另一台机器的画面再填地址。", 11, SUB, false));

        AlertDialog.Builder b = new AlertDialog.Builder(this)
            .setTitle(edit < 0 ? "添加摄像头" : "编辑摄像头")
            .setView(box)
            .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    String nm = n1.getText().toString().trim();
                    String url = normCam(n2.getText().toString());
                    try {
                        JSONObject o = new JSONObject();
                        o.put("name", nm.length() == 0 ? ("摄像头" + (a.length() + 1)) : nm);
                        // 留空＝自动跟随线路，存 auto 标记，不存具体地址
                        if (url.length() == 0) o.put("auto", true);
                        else o.put("url", url);
                        if (edit < 0) {
                            a.put(o);
                            p.put("camIdx", a.length() - 1);
                        } else {
                            a.put(edit, o);
                        }
                        p.put("cams", a);
                        p.remove("cam");
                        p.remove("nocam");
                        savePrefs();
                    } catch (Exception e) { }
                    setTab(TAB_DEVICE);
                }
            })
            .setNegativeButton("取消", null);
        if (edit >= 0) {
            b.setNeutralButton("删除", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    try {
                        a.remove(edit);
                        p.put("cams", a);
                        p.remove("cam");
                        p.put("camIdx", 0);
                        savePrefs();
                    } catch (Exception e) { }
                    setTab(TAB_DEVICE);
                }
            });
        }
        b.show();
    }

    // ---------- 摄像头 ----------
    void setCamMode(boolean live) {
        camLiveMode = live;
        if (camLive != null) {
            camLive.setTextColor(live ? TXT : SUB);
            camLive.setBackground(live ? bgd(0x22E8466F, 0x80E8466F) : bgd(CARD2, LINEC));
            camLite.setTextColor(live ? SUB : TXT);
            camLite.setBackground(live ? bgd(CARD2, LINEC) : bgd(0x22E8466F, 0x80E8466F));
        }
        camStart();
    }

    void camFailTick() {
        camFail++;
        long now = System.currentTimeMillis();
        if (camFail >= 3 && now - camAutoAt > 300000L) {
            camAutoAt = now;
            camFail = 0;
            ui.post(new Runnable() {
                public void run() {
                    if (tab != TAB_DEVICE || camImg == null) return;
                    postCamStatus("连续 3 次连不上，自动重启摄像头服务…");
                    restartCamService();
                }
            });
        }
    }

    void camStart() {
        camStop();
        if (camImg == null || base() == null) return;
        if (camUrl(camLiveMode) == null) {
            camImg.setImageDrawable(null);
            if (camStatus != null) {
                camStatus.setText("这台还没添加摄像头\n点右上角的＋添加一个");
                camStatus.setVisibility(View.VISIBLE);
            }
            return;
        }
        if (camStatus != null) {
            camStatus.setText("连接中…");
            camStatus.setVisibility(View.VISIBLE);
        }
        camRunning = true;
        final int ses = ++camSession;
        final boolean live = camLiveMode;
        final String url = camUrl(live);
        JSONObject cc = curCam();
        final boolean autoCam = cc != null && cc.optBoolean("auto", false);
        camThread = new Thread(new Runnable() {
            public void run() {
                while (camRunning && ses == camSession) {
                    try {
                        // 自动摄像头每轮都现算地址：内网断了会自动换成外网那条
                        String u = autoCam ? camUrl(live) : url;
                        if (u == null) break;
                        if (live) streamLoop(u, ses);
                        else snapshotLoop(u, ses);
                    } catch (Exception e) { camFailTick(); }
                    if (!camRunning) break;
                    postCamStatus("重连中…");
                    try { Thread.sleep(1800); } catch (InterruptedException ie) { break; }
                }
            }
        });
        camThread.setDaemon(true);
        camThread.start();
    }

    void camStop() {
        camRunning = false;
        camSession++;
        java.net.HttpURLConnection c = camConn;
        camConn = null;
        if (c != null) { try { c.disconnect(); } catch (Exception ignore) { } }
        if (camThread != null) { camThread.interrupt(); camThread = null; }
    }

    void snapshotLoop(String url, int ses) throws Exception {
        while (camRunning && ses == camSession) {
            byte[] jpg = download(url);
            if (ses != camSession) break;
            if (jpg != null && jpg.length > 0) postJpeg(jpg, ses);
            else camFailTick();
            Thread.sleep(1500);
        }
    }

    void streamLoop(String url, int ses) throws Exception {
        HttpURLConnection c = open(url);
        camConn = c;
        c.setConnectTimeout(5000);
        c.setReadTimeout(20000);
        c.setRequestProperty("Accept", "multipart/x-mixed-replace,image/jpeg");
        int code = c.getResponseCode();
        if (code >= 400) {
            postCamStatus(code == 502 ? "摄像头服务没启动（502）" : httpFail(code));
            camFailTick();
            c.disconnect();
            if (camConn == c) camConn = null;
            return;
        }
        InputStream in = c.getInputStream();
        byte[] buf = new byte[8192];
        ByteArrayOutputStream frame = new ByteArrayOutputStream(16384);
        int prev = 0;
        long lastPost = 0;
        while (camRunning && ses == camSession) {
            int n = in.read(buf);
            if (n < 0) break;
            for (int i = 0; i < n; i++) {
                int v = buf[i] & 0xFF;
                if (prev == 0xFF && v == 0xD8) {
                    frame.reset();
                    frame.write(0xFF);
                    frame.write(0xD8);
                } else if (frame.size() > 0) {
                    frame.write(v);
                    if (prev == 0xFF && v == 0xD9) {
                        byte[] jpg = frame.toByteArray();
                        frame.reset();
                        long now = System.currentTimeMillis();
                        if (now - lastPost >= 90) { lastPost = now; postJpeg(jpg, ses); }
                    }
                }
                prev = v;
            }
        }
        in.close();
        c.disconnect();
        if (camConn == c) camConn = null;
        if (ses == camSession && camRunning) camFailTick();
    }

    byte[] download(String url) throws Exception {
        HttpURLConnection c = open(url);
        c.setConnectTimeout(5000);
        c.setReadTimeout(8000);
        c.setRequestProperty("Cache-Control", "no-cache");
        int code = c.getResponseCode();
        if (code >= 400) throw new Exception(httpFail(code));
        InputStream in = c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[4096];
        int n;
        while ((n = in.read(b)) > 0) bo.write(b, 0, n);
        in.close();
        return bo.toByteArray();
    }

    void postJpeg(final byte[] jpg, final int ses) {
        if (ses != camSession) return;
        camFail = 0;
        final Bitmap bmp = BitmapFactory.decodeByteArray(jpg, 0, jpg.length);
        if (bmp == null) return;
        ui.post(new Runnable() {
            public void run() {
                if (camImg != null && ses == camSession) {
                    camImg.setImageBitmap(bmp);
                    if (camStatus != null) camStatus.setVisibility(View.GONE);
                }
            }
        });
    }

    void postCamStatus(final String s) {
        ui.post(new Runnable() {
            public void run() {
                if (camStatus != null) { camStatus.setText(s); camStatus.setVisibility(View.VISIBLE); }
            }
        });
    }

    // ---------- 轮询 ----------
    void startPolling() {
        stopPolling();
        if (base() == null) return;
        sched = Executors.newSingleThreadScheduledExecutor();
        sched.scheduleWithFixedDelay(new Runnable() {
            public void run() { pollOnce(); }
        }, 0, 2, TimeUnit.SECONDS);
    }

    void stopPolling() {
        if (sched != null) { sched.shutdownNow(); sched = null; }
    }

    void pollOnce() {
        if (busy) return;
        final String b = base();
        if (b == null) return;
        try {
            String json = http(b + "/printer/objects/query?print_stats&heater_bed&extruder&display_status&virtual_sdcard&gcode_move&motion_report", "GET");
            JSONObject st = new JSONObject(json).getJSONObject("result").getJSONObject("status");
            final JSONObject ps = st.optJSONObject("print_stats");
            final JSONObject ex = st.optJSONObject("extruder");
            final JSONObject hb = st.optJSONObject("heater_bed");
            final JSONObject vs = st.optJSONObject("virtual_sdcard");
            final JSONObject ds = st.optJSONObject("display_status");
            final JSONObject gm = st.optJSONObject("gcode_move");
            final JSONObject mr = st.optJSONObject("motion_report");
            ui.post(new Runnable() {
                public void run() { apply(ps, ex, hb, vs, ds, gm, mr); }
            });
        } catch (Exception e) {
            ui.post(new Runnable() {
                public void run() {
                    if (fileNow != null && chip != null) fileNow.setText("连接中断，正在重试…");
                }
            });
        }
    }

    boolean batteryIgnored() {
        try {
            if (android.os.Build.VERSION.SDK_INT < 23) return true;
            android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Exception e) { return false; }
    }

    String aliveStatus() {
        return batteryIgnored()
                ? "电池优化：已放行 ✅ 后台可正常更新"
                : "电池优化：未放行 ⚠️ 后台可能被冻结";
    }

    void askBattery() {
        try {
            Intent it = new Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            it.setData(Uri.parse("package:" + getPackageName()));
            startActivity(it);
            toast("在弹出的系统页面里选「允许」");
        } catch (Exception e) {
            toast("系统不支持直接申请，请到 设置→电池→应用 里手动放行");
        }
    }

    /** 当前手机品牌，用来给按钮和提示起个对的名字 */
    String brand() {
        String m = (Build.MANUFACTURER + " " + Build.BRAND + " " + Build.MODEL).toLowerCase(Locale.US);
        if (m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")) return "小米";
        if (m.contains("honor") || m.contains("hihonor")) return "荣耀";
        if (m.contains("huawei")) return "华为";
        if (m.contains("oneplus")) return "一加";
        if (m.contains("realme")) return "realme";
        if (m.contains("oppo") || m.contains("oplus")) return "OPPO";
        if (m.contains("iqoo")) return "iQOO";
        if (m.contains("vivo")) return "vivo";
        if (m.contains("meizu")) return "魅族";
        if (m.contains("samsung")) return "三星";
        if (m.contains("asus")) return "华硕";
        if (m.contains("lenovo") || m.contains("zuk")) return "联想";
        if (m.contains("nubia") || m.contains("zte")) return "努比亚";
        if (m.contains("motorola") || m.contains("moto")) return "摩托罗拉";
        if (m.contains("google") || m.contains("pixel")) return "原生安卓";
        String mf = Build.MANUFACTURER;
        return mf == null || mf.length() == 0 ? "本机" : mf;
    }

    /** 各家「自启动 / 后台联网」页面：能打开就打开，打不开退到应用详情页 */
    void openAutoStart() {
        String b = brand();
        String[][] cands;
        if ("小米".equals(b)) cands = new String[][]{
                {"com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"},
                {"com.miui.securitycenter", "com.miui.powercenter.PowerSettings"}};
        else if ("华为".equals(b)) cands = new String[][]{
                {"com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"},
                {"com.huawei.systemmanager", "com.huawei.systemmanager.appcontrol.activity.StartupAppControlActivity"}};
        else if ("荣耀".equals(b)) cands = new String[][]{
                {"com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"},
                {"com.hihonor.systemmanager", "com.hihonor.systemmanager.optimize.process.ProtectActivity"}};
        else if ("OPPO".equals(b)) cands = new String[][]{
                {"com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"},
                {"com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"},
                {"com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"},
                {"com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"}};
        else if ("一加".equals(b)) cands = new String[][]{
                {"com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"},
                {"com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"}};
        else if ("realme".equals(b)) cands = new String[][]{
                {"com.realme.securitycheck", "com.realme.securitycheck.activity.StartupAppListActivity"},
                {"com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"}};
        else if ("vivo".equals(b) || "iQOO".equals(b)) cands = new String[][]{
                {"com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"},
                {"com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"},
                {"com.vivo.abe", "com.vivo.applicationbehaviorengine.ui.ExcessivePowerManagerActivity"}};
        else if ("魅族".equals(b)) cands = new String[][]{
                {"com.meizu.safe", "com.meizu.safe.permission.SmartBGActivity"},
                {"com.meizu.safe", "com.meizu.safe.security.SHOW_APPSEC"}};
        else if ("三星".equals(b)) cands = new String[][]{
                {"com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"},
                {"com.samsung.android.sm", "com.samsung.android.sm.ui.battery.BatteryActivity"}};
        else if ("华硕".equals(b)) cands = new String[][]{
                {"com.asus.mobilemanager", "com.asus.mobilemanager.powersaver.PowerSaverSettings"}};
        else if ("联想".equals(b)) cands = new String[][]{
                {"com.lenovo.powersetting", "com.lenovo.powersetting.PowerSettingActivity"}};
        else if ("摩托罗拉".equals(b)) cands = new String[][]{
                {"com.motorola.motocare", "com.motorola.motocare.performance.PhonePerformanceActivity"}};
        else cands = new String[0][];

        for (String[] c : cands) {
            try {
                Intent it = new Intent();
                it.setComponent(new ComponentName(c[0], c[1]));
                if (getPackageManager().resolveActivity(it, 0) == null) continue;
                startActivity(it);
                toast("在「" + b + "」页面里把本应用的自启动 / 后台运行设为允许");
                return;
            } catch (Exception ignore) { }
        }

        // 兜底：各家系统都有的「应用详情」页，里面能改自启动、后台活动和省电策略
        try {
            Intent it = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            it.setData(Uri.parse("package:" + getPackageName()));
            startActivity(it);
            toast("没找到「" + b + "」的专项页，已打开应用信息页：把自启动、后台活动都设为允许");
            return;
        } catch (Exception ignore) { }

        toast("请到 设置→应用→本应用 里手动允许自启动与后台运行");
    }

    void startPrintNotify() {
        if (printers.isEmpty()) return;
        try {
            JSONArray a = new JSONArray();
            for (JSONObject o : printers) {
                String h = o.optString("host", "");
                if (h.length() == 0) continue;
                JSONObject q = new JSONObject();
                q.put("name", o.optString("name", "Arco"));
                q.put("host", h);
                a.put(q);
            }
            if (a.length() == 0) return;
            Intent it = new Intent(this, PrintService.class);
            it.putExtra("printers", a.toString());
            startService(it);
        } catch (Exception ignore) { }
    }

    void stopPrintNotify() {
        try { stopService(new Intent(this, PrintService.class)); } catch (Exception ignore) { }
    }

    void maybeLoadEstimate(final String fn) {
        if (fn == null || fn.length() == 0) return;
        if (fn.equals(estFile)) return;
        estFile = fn;
        estSec = 0;
        final String b = base();
        if (b == null) return;
        new Thread(new Runnable() {
            public void run() {
                try {
                    String enc = URLEncoder.encode(fn, "UTF-8").replace("+", "%20");
                    JSONObject r = new JSONObject(http(b + "/server/files/metadata?filename=" + enc, "GET")).getJSONObject("result");
                    final double est = r.optDouble("estimated_time", 0);
                    final String filType = r.optString("filament_type", "");
                    double sliceFlow = 0;
                    try {
                        String tail = httpRange(b + "/server/files/gcodes/" + enc, "bytes=-26000");
                        java.util.regex.Matcher mt = java.util.regex.Pattern
                                .compile("max_volumetric_speed[^0-9]*([0-9]+(?:\\.[0-9]+)?)").matcher(tail);
                        if (mt.find()) {
                            double v = Double.parseDouble(mt.group(1));
                            if (v > 1 && v < 40) sliceFlow = v;
                        }
                    } catch (Exception e2) { }
                    final double fs = sliceFlow;
                    ui.post(new Runnable() {
                        public void run() {
                            estSec = est;
                            sliceFil = filType;
                            if (fs > 0) {
                                maxFlow = Math.round(fs * 10) / 10.0;
                                flowFromSlice = true;
                                sp.edit().putFloat("maxFlow", (float) maxFlow).apply();
                            } else {
                                flowFromSlice = false;   // 切片没写上限就保持“无上限”，不套预设
                            }
                            refreshMatChips();
                            refreshFlowText();
                            refreshSliceLabel();
                        }
                    });
                } catch (Exception e) { }
            }
        }).start();
    }

    void apply(JSONObject ps, JSONObject ex, JSONObject hb, JSONObject vs, JSONObject ds, JSONObject gm, JSONObject mr) {
        if (ring == null || chip == null || fileNow == null || btnPause == null) return;
        if (gm != null) {
            speedFactor = gm.optDouble("speed_factor", 1.0);
            if (speedTxt != null) {
                int sp = (int) Math.round(speedFactor * 100);
                speedTxt.setText(sp + "%");
                speedTxt.setTextColor(sp == 100 ? TXT : ACCENT);
            }
        }
        String state = ps == null ? "standby" : ps.optString("state", "standby");
        String cn = "待机";
        int chipBg = CARD2, chipFg = SUB, chipStroke = LINEC;
        if ("printing".equals(state)) { cn = "打印中"; chipBg = ACCENT; chipFg = 0xFFFFFFFF; chipStroke = ACCENT; }
        else if ("paused".equals(state)) { cn = "已暂停"; chipBg = WARN; chipFg = 0xFFFFFFFF; chipStroke = WARN; }
        else if ("complete".equals(state)) { cn = "已完成"; chipBg = INFO; chipFg = Color.WHITE; chipStroke = INFO; }
        else if ("error".equals(state)) { cn = "出错"; chipBg = ERRC; chipFg = Color.WHITE; chipStroke = ERRC; }
        else if ("cancelled".equals(state)) { cn = "已取消"; }
        chip.setText(cn);
        chip.setTextColor(chipFg);
        chip.setBackground(bgd(chipBg, chipStroke));

        String fn = ps == null ? "" : ps.optString("filename", "");
        fileNow.setText(fn.length() > 0 ? fn : ("standby".equals(state) ? "未在打印" : cn));

        double dur = ps == null ? 0 : ps.optDouble("print_duration", 0);
        maybeLoadEstimate(fn);

        if (liveTxt != null)
            liveTxt.setText(mr == null ? "—"
                    : String.format(Locale.US, "%.0f mm/s", mr.optDouble("live_velocity", 0)));

        // 进度优先级：切片自己的 M73 百分比 > 已打时间/切片预估 > 文件字节位置
        double pSlice = ds == null ? 0 : ds.optDouble("progress", 0);
        double pByte = vs == null ? 0 : vs.optDouble("progress", 0);
        double pTime = (estSec > 0 && dur > 0) ? dur / estSec : 0;
        double p;
        if (pSlice > 0.02) p = pSlice;
        else if (pTime > 0) p = pTime;
        else p = pByte;
        if (p < 0) p = 0;
        if (p > 1) p = 1;
        ring.setProgress((float) p);

        // 打印中/暂停 → 起前台服务（会把所有机器都轮一遍，各给一条进度通知）
        if ("printing".equals(state) || "paused".equals(state)) startPrintNotify();

        elapsed.setText(hm(dur));
        if (estSec > 0 && dur > 0) left.setText(hm(Math.max(0, estSec - dur)));
        else left.setText(p > 0.01 ? hm(dur * (1 - p) / p) : "—");

        double fil = ps == null ? 0 : ps.optDouble("filament_used", 0);
        filament.setText(fil > 0 ? String.format(Locale.US, "%.1f m", fil / 1000.0) : "—");
        msg.setText(cn);

        // 结束提醒条：同一次任务点过「知道了」就不再出现
        boolean endedNow = "complete".equals(state) || "cancelled".equals(state) || "error".equals(state);
        String jk = endedNow ? PrintService.jobKey(ps) : "";
        String hb2 = base();
        boolean acked = endedNow && jk.length() > 0 && hb2 != null
                && jk.equals(sp.getString("doneAck_" + hb2, ""));
        if (doneBar != null) {
            if (endedNow && jk.length() > 0 && !acked) {
                doneKey = jk;
                doneTxt.setText(("complete".equals(state) ? "打印完成" : ("error".equals(state) ? "打印出错" : "打印已取消"))
                        + " · 点「知道了」停止重复提醒");
                doneBar.setVisibility(View.VISIBLE);
            } else {
                doneBar.setVisibility(View.GONE);
            }
        }

        if (sleepImg != null && sleepTxt != null) {
            boolean busy = "printing".equals(state) || "paused".equals(state);
            sleepImg.setImageResource(busy ? R.drawable.sagiri_awake : R.drawable.sagiri_sleep);
            sleepTxt.setText(busy ? "打印机忙着，我帮主人盯着～" : "主人不在，我先睡一会儿～");
        }

        double tn = ex == null ? 0 : ex.optDouble("temperature", 0);
        double ttn = ex == null ? 0 : ex.optDouble("target", 0);
        double tb = hb == null ? 0 : hb.optDouble("temperature", 0);
        double ttb = hb == null ? 0 : hb.optDouble("target", 0);
        tNoz.setText(String.format(Locale.US, "%.0f°C", tn));
        tgNoz.setText("目标 " + (int) ttn + "°");
        tBed.setText(String.format(Locale.US, "%.0f°C", tb));
        tgBed.setText("目标 " + (int) ttb + "°");

        // 实时体积流量（按耗料速率换算，1.75mm 线材截面 2.405mm²）
        if ("printing".equals(state) && ps != null) {
            double filNow = ps.optDouble("filament_used", 0);
            long now = System.currentTimeMillis();
            double inst = -1;
            if (mr != null) inst = mr.optDouble("live_extruder_velocity", -1) * 2.405;
            if (inst >= 0) {
                flowNow = flowNow <= 0 ? inst : flowNow * 0.65 + inst * 0.35;   // 平滑，避免采样抖动
            } else if (lastFilTs > 0 && now > lastFilTs && filNow >= lastFil) {
                double dt = (now - lastFilTs) / 1000.0;
                if (dt >= 0.9) flowNow = (filNow - lastFil) / dt * 2.405;
            }
            lastFil = filNow;
            lastFilTs = now;
            refreshFlowText();

            // 超过上限 5% 才介入，6 秒内不重复调整，避免来回震荡
            if (autoFlow && maxFlow > 0 && flowNow > maxFlow * 1.05 && now - lastFlowAdjust > 6000 && speedFactor > 0.25) {
                int target = (int) Math.max(20, Math.round(speedFactor * maxFlow / flowNow * 95));
                int cur = (int) Math.round(speedFactor * 100);
                if (target < cur - 3) {
                    lastFlowAdjust = now;
                    gcode("M220 S" + target, "流量超限 " + (int) flowNow + "mm³/s，已降到 " + target + "%");
                }
            }
        } else {
            lastFilTs = 0;
            flowNow = 0;
            refreshFlowText();
        }

        // 打印结束（完成/取消/报错）时自动把速度复位到 100%
        boolean justEnded = ("complete".equals(state) || "cancelled".equals(state) || "error".equals(state))
                && ("printing".equals(lastPrintState) || "paused".equals(lastPrintState));
        if (justEnded) autoResetSpeed();
        lastPrintState = state;

        boolean canOp = "printing".equals(state) || "paused".equals(state);
        btnPause.setEnabled(canOp);
        btnStop.setEnabled(canOp);
        btnPause.setAlpha(canOp ? 1f : 0.45f);
        btnStop.setAlpha(canOp ? 1f : 0.45f);
        btnPause.setText("paused".equals(state) ? "继续打印" : "暂停打印");
    }

    void autoResetSpeed() {
        if (resettingSpeed) return;
        final String b = base();
        if (b == null) return;
        resettingSpeed = true;
        new Thread(new Runnable() {
            public void run() {
                try {
                    gscript(b, "M220 S100");
                    ui.post(new Runnable() {
                        public void run() { toast("打印结束，速度已复位 100%"); }
                    });
                } catch (Exception e) { }
                finally { resettingSpeed = false; }
            }
        }).start();
    }

    double parseSliceFlow(String txt) {
        if (txt == null) return 0;
        double best = 0;
        java.util.regex.Matcher mt = java.util.regex.Pattern
                .compile("filament_max_volumetric_speed\\s*=\\s*[\\\"']?([0-9.,;\\s-]+)").matcher(txt);
        while (mt.find()) {
            String v = mt.group(1).replace(";", " ");
            for (String piece : v.split("[,\\s]+")) {
                if (piece.length() == 0) continue;
                try {
                    double d = Double.parseDouble(piece);
                    if (d > 1 && d < 60 && (best == 0 || d < best)) best = d;
                } catch (Exception e) { }
            }
        }
        if (best > 0) return best;
        java.util.regex.Matcher mt2 = java.util.regex.Pattern
                .compile("max_volumetric_speed\\s*=\\s*[\\\"']?([0-9]+(?:\\.?[0-9]+)?)").matcher(txt);
        while (mt2.find()) {
            double d = Double.parseDouble(mt2.group(1));
            if (d > 1 && d < 60 && (best == 0 || d < best)) best = d;
        }
        return best;
    }

    String matchMaterial(String t) {
        if (t == null) return "";
        String u = t.toUpperCase();
        if (u.contains("PLA")) return "PLA";
        if (u.contains("PETG") || u.contains("PET")) return "PETG";
        if (u.contains("ABS") || u.contains("ASA")) return "ABS";
        if (u.contains("TPU") || u.contains("FLEX")) return "TPU";
        return "";
    }

    void refreshMatChips() {
        String[] mats = {"PLA", "PETG", "ABS", "TPU"};
        for (int k = 0; k < 4 && k < matChips.length; k++) {
            if (matChips[k] == null) continue;
            boolean on = mats[k].equals(material);
            matChips[k].setText(mats[k] + " " + String.format(Locale.US, "%.0f", presetFlow(mats[k])));
            matChips[k].setTextColor(on ? ACCENT : SUB);
            matChips[k].setBackground(on ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
        }
        if (capChip != null) {
            boolean on = maxFlow <= 0;
            capChip.setTextColor(on ? ACCENT : SUB);
            capChip.setBackground(on ? bgd(0x22E8466F, 0x80E8466F) : bgdc(CARD2, 10, LINEC));
        }
    }

    void refreshSliceLabel() {
        if (sliceTxt == null) return;
        if (flowFromSlice) sliceTxt.setText("切片设定 " + String.format(Locale.US, "%.1f", maxFlow) + " · 已采用");
        else if (maxFlow > 0) sliceTxt.setText("参考上限 " + String.format(Locale.US, "%.1f", maxFlow)
                + " mm³/s · 仅告警，不自动限速");
        else if (sliceFil.length() > 0) sliceTxt.setText("切片材料 " + sliceFil + " · 无上限（只显示流量）");
        else sliceTxt.setText("无上限：只显示实时流量，不告警、不降速");
    }

    String httpRange(String url, String range) throws Exception {
        HttpURLConnection c = open(url);
        c.setConnectTimeout(6000);
        c.setReadTimeout(10000);
        c.setRequestProperty("Range", range);
        int code = c.getResponseCode();
        if (code >= 400) throw new Exception(httpFail(code));
        InputStream in = c.getInputStream();
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toString("UTF-8");
    }

    double presetFlow(String m) {
        if ("PLA".equals(m)) return 15.0;
        if ("ABS".equals(m)) return 12.0;
        if ("TPU".equals(m)) return 6.0;
        return 10.0;   // PETG 较黏，常规 0.4 喷嘴按 10
    }

    void refreshFlowText() {
        if (flowTxt == null) return;
        String now = "printing".equals(lastPrintState) || flowNow > 0
                ? String.format(Locale.US, "%.1f", flowNow) : "—";
        if (maxFlow <= 0) {
            flowTxt.setText(now + " mm³/s · 不限");
            flowTxt.setTextColor(TXT);
            return;
        }
        flowTxt.setText(now + " / " + String.format(Locale.US, "%.1f", maxFlow) + " mm³/s");
        flowTxt.setTextColor(flowNow > maxFlow ? WARN : TXT);
    }

    void setMaxFlow(double delta) {
        // 无上限时按当前实测流量起步，上限最多放到 200，不再固定 30
        double base = maxFlow > 0 ? maxFlow : (flowNow > 1 ? Math.round(flowNow) : 20.0);
        double v = base + delta;
        if (v < 1) v = 1;
        if (v > 200) v = 200;
        maxFlow = Math.round(v * 10) / 10.0;
        sp.edit().putFloat("maxFlow", (float) maxFlow).apply();
        refreshFlowText();
        refreshSliceLabel();
        toast("流量上限 " + String.format(Locale.US, "%.1f", maxFlow) + " mm³/s");
    }

    void changeSpeed(int delta) {
        int cur = (int) Math.round(speedFactor * 100);
        int target = cur + delta;
        if (target < 20) target = 20;
        if (target > 300) target = 300;
        if (target == cur) { toast("已达" + (delta > 0 ? "上限 300%" : "下限 20%")); return; }
        gcode("M220 S" + target, "速度 " + target + "%");
    }

    void op(final String path, final String okText) {
        busy = true;
        final String b = base();
        new Thread(new Runnable() {
            public void run() {
                String err = null;
                try { http(b + path, "POST"); } catch (Exception e) { err = e.getMessage(); }
                final String ferr = err;
                ui.post(new Runnable() {
                    public void run() {
                        busy = false;
                        toast(ferr == null ? okText : ("操作失败：" + ferr));
                        new Thread(new Runnable() { public void run() { pollOnce(); } }).start();
                    }
                });
            }
        }).start();
    }

    // path 为 "cancel" 或 "gcode:xxx"
    void confirm(String title, String msgText, final String path, final String okText) {
        final String p = path;
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msgText)
            .setPositiveButton("确定", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    if (p.startsWith("gcode:")) gcode(p.substring(6), okText);
                    else op("/printer/print/cancel", okText);
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }

    // ---------- 文件 ----------
    void loadFiles() {
        if (fileBox == null) return;
        fileBox.removeAllViews();
        fileBox.addView(tv("加载中…", 12, SUB, false));
        final String b = base();
        if (b == null) return;
        new Thread(new Runnable() {
            public void run() {
                final ArrayList<JSONObject> list = new ArrayList<JSONObject>();
                String err = null;
                try {
                    JSONArray a = new JSONObject(http(b + "/server/files/list?root=gcodes", "GET")).getJSONArray("result");
                    for (int i = 0; i < a.length(); i++) list.add(a.getJSONObject(i));
                } catch (Exception e) { err = e.getMessage(); }
                final String ferr = err;
                ui.post(new Runnable() {
                    public void run() {
                        if (fileBox == null) return;
                        fileBox.removeAllViews();
                        if (ferr != null) { fileBox.addView(tv("读取失败：" + ferr, 12, ERRC, false)); return; }
                        java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {
                            public int compare(JSONObject x, JSONObject y) {
                                return Double.compare(y.optDouble("modified", 0), x.optDouble("modified", 0));
                            }
                        });
                        int n = 0;
                        for (JSONObject f : list) {
                            if (n++ >= 20) break;
                            final String path = f.optString("path", "");
                            double mb = f.optDouble("size", 0) / 1048576.0;
                            LinearLayout row = new LinearLayout(MainActivity.this);
                            row.setOrientation(LinearLayout.HORIZONTAL);
                            row.setGravity(Gravity.CENTER_VERTICAL);
                            row.setPadding(0, dp(10), 0, dp(10));

                            ImageView thumb = new ImageView(MainActivity.this);
                            thumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
                            thumb.setBackground(bgdc(CARD2, 10, LINEC));
                            thumb.setPadding(dp(3), dp(3), dp(3), dp(3));
                            LinearLayout.LayoutParams thp = new LinearLayout.LayoutParams(dp(58), dp(58));
                            thp.rightMargin = dp(11);
                            row.addView(thumb, thp);

                            LinearLayout txt = new LinearLayout(MainActivity.this);
                            txt.setOrientation(LinearLayout.VERTICAL);
                            TextView nm = tv(path, 13, TXT, false);
                            nm.setSingleLine(true);
                            nm.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                            txt.addView(nm);
                            TextView meta = tv(String.format(Locale.US, "%.1f MB", mb), 11, SUB, false);
                            txt.addView(meta);
                            row.addView(txt, new LinearLayout.LayoutParams(0, -2, 1f));

                            TextView pvBtn = tv("预览", 12, SUB, false);
                            pvBtn.setPadding(dp(10), dp(7), dp(10), dp(7));
                            pvBtn.setBackground(bgdc(CARD2, 10, LINEC));
                            pvBtn.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) { previewPage(path); }
                            });
                            LinearLayout.LayoutParams pvp = new LinearLayout.LayoutParams(-2, -2);
                            pvp.rightMargin = dp(6);
                            row.addView(pvBtn, pvp);

                            TextView go = tv("打印", 12, TXT, true);
                            go.setPadding(dp(13), dp(7), dp(13), dp(7));
                            go.setBackground(bgd(CARD2, LINEC));
                            go.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) {
                                    startPrint(path);
                                }
                            });
                            row.addView(go);
                            fileBox.addView(row);
                            loadThumb(b, path, thumb, meta);
                        }
                        if (n == 0) fileBox.addView(tv("还没有 gcode 文件", 12, SUB, false));
                    }
                });
            }
        }).start();
    }

    void loadThumb(final String b, final String path, final ImageView iv, final TextView meta) {
        final String key = b + "|" + path;
        Bitmap cached = thumbCache.get(key);
        if (cached != null) {
            iv.setImageBitmap(cached);
            iv.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { showPreview(cached); }
            });
            return;
        }
        thumbPool.execute(new Runnable() {
            public void run() {
                try {
                    JSONObject m = new JSONObject(http(b + "/server/files/metadata?filename=" + enc(path), "GET"))
                            .getJSONObject("result");
                    JSONArray ts = m.optJSONArray("thumbnails");
                    if (ts == null || ts.length() == 0) return;

                    JSONObject pick = ts.getJSONObject(0);
                    int best = -1;
                    for (int i = 0; i < ts.length(); i++) {
                        JSONObject o = ts.getJSONObject(i);
                        int w = o.optInt("width", 0);
                        if (w > best) { best = w; pick = o; }
                    }
                    String rel = pick.optString("relative_path", "");
                    if (rel.length() == 0) return;

                    byte[] png = download(b + "/server/files/gcodes/" + encPath(rel));
                    final Bitmap bmp = BitmapFactory.decodeByteArray(png, 0, png.length);
                    if (bmp == null) return;
                    thumbCache.put(key, bmp);

                    double est = m.optDouble("estimated_time", 0);
                    double lh = m.optDouble("layer_height", 0);
                    final String metaText = hm(est) + (lh > 0 ? String.format(Locale.US, " · %.2fmm", lh) : "");
                    ui.post(new Runnable() {
                        public void run() {
                            if (metaText.length() > 0 && !"—".equals(metaText)) {
                                String base0 = meta.getText().toString();
                                int dot = base0.indexOf(" MB");
                                meta.setText(dot > 0 ? base0.substring(0, dot + 3) + " · " + metaText : metaText);
                            }
                            iv.setImageBitmap(bmp);
                            iv.setOnClickListener(new View.OnClickListener() {
                                public void onClick(View v) { showPreview(bmp); }
                            });
                        }
                    });
                } catch (Exception e) { }
            }
        });
    }

    void showPreview(Bitmap bmp) {
        ImageView big = new ImageView(this);
        big.setScaleType(ImageView.ScaleType.FIT_CENTER);
        big.setBackgroundColor(0xFFFFF7FA);
        big.setImageBitmap(bmp);
        big.setAdjustViewBounds(true);
        new AlertDialog.Builder(this)
                .setTitle("模型预览")
                .setView(big)
                .setPositiveButton("关闭", null)
                .show();
    }

    String encPath(String rel) {
        StringBuilder sb = new StringBuilder();
        String[] parts = rel.split("/");
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(enc(parts[i]).replace("+", "%20"));
        }
        return sb.toString();
    }

    void startPrint(final String path) {
        new AlertDialog.Builder(this)
            .setTitle("开始打印")
            .setMessage(path)
            .setPositiveButton("开始", new DialogInterface.OnClickListener() {
                public void onClick(DialogInterface d, int w) {
                    final String b = base();
                    busy = true;
                    new Thread(new Runnable() {
                        public void run() {
                            String err = null;
                            try { httpPost(b + "/printer/gcode/script", "{\"script\":\"M220 S100\"}"); } catch (Exception ignore) { }
                            try { http(b + "/printer/print/start?filename=" + enc(path), "POST"); }
                            catch (Exception e) { err = e.getMessage(); }
                            final String ferr = err;
                            ui.post(new Runnable() {
                                public void run() {
                                    busy = false;
                                    toast(ferr == null ? "已下发打印指令" : ("失败：" + ferr));
                                }
                            });
                        }
                    }).start();
                }
            })
            .setNegativeButton("取消", null)
            .show();
    }


    // ---------- 灯光控制 ----------
    class Light {
        String obj;     // output_pin.caselight
        String name;    // caselight
        String kind;    // pin / led
        TextView chip;
        boolean on;
    }

    void loadLights() {
        if (lightBox == null) return;
        lightBox.removeAllViews();
        lightBox.addView(tv("读取中…", 12, SUB, false));
        final String b = base();
        if (b == null) return;
        new Thread(new Runnable() {
            public void run() {
                final ArrayList<String[]> defs = new ArrayList<String[]>();
                String err = null;
                try {
                    JSONArray objs = new JSONObject(http(b + "/printer/objects/list", "GET"))
                            .getJSONObject("result").getJSONArray("objects");
                    for (int i = 0; i < objs.length(); i++) {
                        // Moonraker 的对象名是 "类型 名字"（空格分隔），不是点号
                        String o = objs.getString(i);
                        int sep = o.indexOf(' ');
                        if (sep < 0) sep = o.indexOf('.');
                        if (sep <= 0) continue;
                        String type = o.substring(0, sep);
                        String nm = o.substring(sep + 1);
                        String kind = null;
                        if ("output_pin".equals(type)) kind = "pin";
                        else if ("neopixel".equals(type) || "led_strip".equals(type)
                                || "dotstar".equals(type)) kind = "led";
                        else if ("gcode_macro".equals(type)
                                && nm.toUpperCase(Locale.US).indexOf("LIGHT") >= 0) kind = "macro";
                        if (kind == null) continue;
                        String low = nm.toLowerCase(Locale.US);
                        if (low.contains("fan") || low.contains("pump") || low.contains("heat")
                                || low.contains("bed") || low.contains("motor")
                                || low.contains("probe") || low.contains("beep")) continue;
                        defs.add(new String[]{o, nm, kind});
                    }
                } catch (Exception e) { err = e.getMessage(); }
                final String fe = err;
                ui.post(new Runnable() {
                    public void run() {
                        if (lightBox == null) return;
                        lightBox.removeAllViews();
                        lights.clear();
                        if (fe != null) { lightBox.addView(tv("读取失败：" + fe, 12, ERRC, false)); return; }
                        if (defs.isEmpty()) {
                            lightBox.addView(tv("没检测到可控灯光。需要 printer.cfg 里有 output_pin / neopixel / led_strip 段，"
                                    + "或带 LIGHT 的 gcode_macro（如 TOGGLE_LIGHT）。", 11, SUB, false));
                            return;
                        }
                        for (String[] d : defs) buildLightRow(d[0], d[1], d[2]);
                        new Thread(new Runnable() { public void run() { readLightStates(); } }).start();
                    }
                });
            }
        }).start();
    }

    void buildLightRow(String obj, String name, String kind) {
        Light l = new Light();
        l.obj = obj;
        l.name = name;
        l.kind = kind;
        String label = "macro".equals(kind) ? "机箱灯" : name;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(7), 0, dp(7));
        row.addView(tv(label, 13, TXT, false), new LinearLayout.LayoutParams(0, -2, 1f));
        TextView ch = tv("关", 12, SUB, true);
        ch.setGravity(Gravity.CENTER);
        ch.setPadding(dp(16), dp(7), dp(16), dp(7));
        ch.setBackground(bgdc(CARD2, 10, LINEC));
        l.chip = ch;
        row.addView(ch);
        ch.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { toggleLight(l); }
        });
        lights.add(l);
        lightBox.addView(row);
    }

    void toggleLight(final Light l) {
        if ("macro".equals(l.kind)) {
            l.chip.setText("…");
            gcode(l.name, "灯光已切换");
            ui.postDelayed(new Runnable() {
                public void run() {
                    new Thread(new Runnable() {
                        public void run() { readLightState(l); }
                    }).start();
                }
            }, 1500);
            return;
        }
        final boolean on = !l.on;
        l.on = on;
        l.chip.setText(on ? "开" : "关");
        l.chip.setTextColor(on ? 0xFFFFFFFF : SUB);
        l.chip.setBackground(on ? bgd(ACCENT, ACCENT) : bgdc(CARD2, 10, LINEC));
        String script;
        if ("pin".equals(l.kind)) {
            script = "SET_PIN PIN=" + l.name + " VALUE=" + (on ? "1" : "0");
        } else {
            int v = on ? 1 : 0;
            script = "SET_LED LED=" + l.name + " RED=" + v + " GREEN=" + v + " BLUE=" + v;
        }
        gcode(script, on ? "灯光已开" : "灯光已关");
    }

    void readLightStates() {
        final String b = base();
        if (b == null) return;
        for (final Light l : lights) readLightState(l);
    }

    void readLightState(final Light l) {
        final String b = base();
        if (b == null) return;
        try {
                String q = l.obj.replace(" ", "%20").replace(".", "%20");
                JSONObject st = new JSONObject(http(b + "/printer/objects/query?" + q, "GET"))
                        .getJSONObject("result").getJSONObject("status");
                boolean on = false;
                java.util.Iterator<String> it = st.keys();
                while (it.hasNext()) {
                    String k2 = it.next();
                    if (!k2.contains(l.name)) continue;
                    JSONObject o = st.optJSONObject(k2);
                    if (o == null) continue;
                    if ("pin".equals(l.kind)) {
                        on = o.optDouble("value", 0) > 0.4;
                    } else if ("macro".equals(l.kind)) {
                        on = o.optInt("toggle_state", 0) != 0;
                    } else {
                        JSONArray cd = o.optJSONArray("color_data");
                        if (cd == null) continue;
                        for (int i = 0; i < cd.length() && !on; i++) {
                            JSONArray px = cd.optJSONArray(i);
                            if (px == null) continue;
                            for (int j = 0; j < px.length(); j++) {
                                if (px.optDouble(j, 0) > 0.05) { on = true; break; }
                            }
                        }
                    }
                }
                final boolean fon = on;
                ui.post(new Runnable() {
                    public void run() {
                        l.on = fon;
                        l.chip.setText(fon ? "开" : "关");
                        l.chip.setTextColor(fon ? 0xFFFFFFFF : SUB);
                        l.chip.setBackground(fon ? bgd(ACCENT, ACCENT) : bgdc(CARD2, 10, LINEC));
                    }
                });
        } catch (Exception ignore) { }
    }

    // ---------- 网络 ----------
    /** 请求打到局域网却连不上时，把地址换成外网的同一个路径，并标记局域网已断 */
    String fallbackUrl(String url) {
        JSONObject o = cur();
        if (o == null) return null;
        String lan = o.optString("lan", "");
        String wan = o.optString("host", "");
        if (lan.length() == 0 || wan.length() == 0 || !url.startsWith(lan)) return null;
        lanOk = false;
        refreshNetTag();
        return wan + url.substring(lan.length());
    }

    String http(String url, String method) throws Exception {
        try {
            return httpOnce(url, method);
        } catch (java.io.IOException io) {
            String fb = fallbackUrl(url);
            if (fb == null) throw io;
            return httpOnce(fb, method);
        }
    }

    String httpPost(String url, String json) throws Exception {
        try {
            return httpPostOnce(url, json);
        } catch (java.io.IOException io) {
            String fb = fallbackUrl(url);
            if (fb == null) throw io;
            return httpPostOnce(fb, json);
        }
    }

    String httpOnce(String url, String method) throws Exception {
        HttpURLConnection c = open(url);
        c.setConnectTimeout(5000);
        c.setReadTimeout(9000);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/json");
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (is == null) throw new Exception(httpFail(code));
        String s = readAll(is);
        if (code >= 400) throw new Exception(errMsg(s, code));
        return s;
    }

    String httpPostOnce(String url, String json) throws Exception {
        HttpURLConnection c = open(url);
        c.setConnectTimeout(5000);
        c.setReadTimeout(9000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        byte[] body = (json == null ? "{}" : json).getBytes("UTF-8");
        c.setFixedLengthStreamingMode(body.length);
        OutputStream os = c.getOutputStream();
        os.write(body);
        os.close();
        int code = c.getResponseCode();
        InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String s = is == null ? "" : readAll(is);
        if (code >= 400) throw new Exception(errMsg(s, code));
        return s;
    }

    String readAll(InputStream is) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String l;
        while ((l = br.readLine()) != null) sb.append(l);
        br.close();
        return sb.toString();
    }

    String errMsg(String body, int code) {
        try {
            JSONObject o = new JSONObject(body);
            JSONObject e = o.optJSONObject("error");
            if (e != null && e.has("message")) return e.optString("message");
            if (o.has("result")) return o.optString("result");
        } catch (Exception ignored) { }
        return httpFail(code);
    }

    // ---------- 小组件 ----------
    TextView tv(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setLineSpacing(dp(3), 1f);
        return t;
    }

    TextView navItem(String s) {
        TextView t = tv(s, 13, SUB, true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(9), 0, dp(4));
        return t;
    }

    LinearLayout card() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(15), dp(16), dp(16));
        l.setBackground(bgdc(CARD, 16, LINEC));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(14);
        l.setLayoutParams(p);
        lastCard = l;
        return l;
    }

    TextView tile(LinearLayout parent, String key) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(13), dp(11), dp(13), dp(11));
        box.setBackground(bgdc(CARD2, 12, LINEC));
        box.addView(tv(key, 11, SUB, false));
        TextView v = tv("—", 17, TXT, true);
        v.setPadding(0, dp(4), 0, 0);
        box.addView(v);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1f);
        p.rightMargin = dp(5);
        p.leftMargin = dp(5);
        parent.addView(box, p);
        return v;
    }

    LinearLayout tempTile(String label) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        box.setBackground(bgdc(CARD2, 12, LINEC));
        TextView tg = tv("目标 —", 11, SUB, false);
        TextView num = tv("—", 21, TXT, true);
        num.setPadding(0, dp(3), 0, 0);
        box.addView(tg);
        box.addView(num);
        box.addView(tv(label, 11, SUB, false));
        return box;
    }

    Button btn(String text, int fg, int bgColor, int stroke) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        b.setTextColor(fg);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(bgdc(bgColor, 12, stroke));
        b.setPadding(0, dp(12), 0, dp(12));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(12);
        b.setLayoutParams(p);
        return b;
    }

    EditText input() {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        e.setTextColor(TXT);
        e.setHintTextColor(0xFFB49AA4);
        e.setBackground(bgdc(0xFFFFFFFF, 10, LINEC));
        e.setPadding(dp(12), dp(11), dp(12), dp(11));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(6);
        e.setLayoutParams(p);
        return e;
    }

    GradientDrawable bgdc(int color, int radiusDp, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) d.setStroke(dp(1), strokeColor);
        return d;
    }

    GradientDrawable bgd(int color, int strokeColor) {
        return bgdc(color, 12, strokeColor);
    }

    void addCard(View v) {
        lastCard = null;
        content.addView(v);
    }

    void gap(int dpVal) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(dpVal)));
        if (lastCard != null) lastCard.addView(v);
        else content.addView(v);
    }

    int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    void toast(final String s) {
        if (android.os.Looper.myLooper() == null) {
            ui.post(new Runnable() {
                public void run() { Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show(); }
            });
            return;
        }
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    String normHost(String h) {
        h = h == null ? "" : h.trim();
        if (h.length() == 0) return "";
        if (!h.toLowerCase().startsWith("http")) h = "http://" + h;
        while (h.endsWith("/")) h = h.substring(0, h.length() - 1);
        return h;
    }

    String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    String esc(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
    }

    String hm(double sec) {
        if (sec <= 0) return "—";
        int s = (int) sec;
        int h = s / 3600, m = s % 3600 / 60;
        if (h > 0) return h + "h " + m + "m";
        return m + "m";
    }

    // ---------- 床网热力图 ----------
    class BedMeshView extends View {
        double[][] d;
        double vmin, vmax;
        double gx0 = Double.NaN, gx1 = Double.NaN, gy0 = Double.NaN, gy1 = Double.NaN;
        Paint cellPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint numPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint subPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        BedMeshView(Context c) {
            super(c);
            numPaint.setColor(0xFF2B1E24);
            numPaint.setTextAlign(Paint.Align.CENTER);
            numPaint.setFakeBoldText(true);
            subPaint.setColor(0xFF8A7C83);
            subPaint.setTextAlign(Paint.Align.CENTER);
            subPaint.setFakeBoldText(true);
            linePaint.setColor(0xFFC9B7BF);
            linePaint.setStyle(Paint.Style.STROKE);
            linePaint.setStrokeWidth(dp(1));
        }

        void setData(double[][] data, double x0, double x1, double y0, double y1) {
            d = data;
            gx0 = x0; gx1 = x1; gy0 = y0; gy1 = y1;
            vmin = Double.MAX_VALUE;
            vmax = -Double.MAX_VALUE;
            if (data != null) {
                for (double[] r : data) {
                    for (double v : r) {
                        if (Double.isNaN(v)) continue;
                        if (v < vmin) vmin = v;
                        if (v > vmax) vmax = v;
                    }
                }
            }
            invalidate();
        }

        boolean hasGeo() {
            return !Double.isNaN(gx0) && !Double.isNaN(gx1)
                    && !Double.isNaN(gy0) && !Double.isNaN(gy1)
                    && gx1 > gx0 && gy1 > gy0;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            if (d == null || d.length == 0 || d[0].length == 0) {
                cellPaint.setColor(0xFFE3D9DD);
                canvas.drawRect(0, 0, w, h, cellPaint);
                return;
            }
            int rows = d.length, cols = d[0].length;
            float left = dp(40), top = dp(18);
            float gw = w - left - dp(12);
            float gh = h - top - dp(44);
            boolean axes = true;
            if (gw < dp(60) || gh < dp(60)) {
                axes = false;
                left = 0; top = 0; gw = w; gh = h;
            }
            float cw = gw / cols, ch = gh / rows;
            float span = (float) (vmax - vmin);
            if (span < 0.0001f) span = 0.0001f;

            numPaint.setTextSize(Math.max(dp(8), Math.min(dp(11), cw / 4.6f)));
            float baseY = numPaint.getTextSize() / 2.6f;

            for (int r = 0; r < rows; r++) {
                // r=0 是 Y 最小的一行（机身前方），画在底部；屏幕向上＝Y 增大
                float y = top + gh - (r + 1) * ch;
                for (int c = 0; c < cols; c++) {
                    double v = d[r][c];
                    float x = left + c * cw;
                    if (Double.isNaN(v)) {
                        cellPaint.setColor(0xFFEDE5E8);
                        canvas.drawRect(x + dp(1), y + dp(1), x + cw - dp(1), y + ch - dp(1), cellPaint);
                        continue;
                    }
                    float n = (float) ((v - vmin) / span);
                    float hue = 210f * (1f - n);
                    cellPaint.setColor(Color.HSVToColor(new float[]{hue, 0.62f, 0.92f}));
                    canvas.drawRect(x + dp(1), y + dp(1), x + cw - dp(1), y + ch - dp(1), cellPaint);
                    if (cw >= dp(32)) {
                        paintText(canvas, String.format(Locale.US, "%.2f", v), x + cw / 2f, y + ch / 2f + baseY);
                    }
                }
            }

            if (axes) drawAxes(canvas, left, top, gw, gh, rows, cols);
        }

        void drawAxes(Canvas canvas, float left, float top, float gw, float gh, int rows, int cols) {
            canvas.drawRect(left, top, left + gw, top + gh, linePaint);
            numPaint.setTextSize(dp(9));
            final int n = 4;
            for (int i = 0; i <= n; i++) {
                float fx = left + gw * i / n;
                canvas.drawLine(fx, top + gh, fx, top + gh + dp(3), linePaint);
                numPaint.setTextAlign(Paint.Align.CENTER);
                canvas.drawText(tickLabel(true, i, n, cols), fx, top + gh + dp(15), numPaint);

                float fy = top + gh - gh * i / n;
                canvas.drawLine(left - dp(3), fy, left, fy, linePaint);
                numPaint.setTextAlign(Paint.Align.RIGHT);
                canvas.drawText(tickLabel(false, i, n, rows), left - dp(5), fy + dp(3), numPaint);
            }
            numPaint.setTextAlign(Paint.Align.CENTER);

            subPaint.setTextSize(dp(11));
            canvas.drawText("后", left + gw / 2f, top - dp(5), subPaint);
            float ry = top + gh + dp(33);
            subPaint.setTextAlign(Paint.Align.LEFT);
            canvas.drawText("左", left, ry, subPaint);
            subPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("前", left + gw / 2f, ry, subPaint);
            subPaint.setTextAlign(Paint.Align.RIGHT);
            canvas.drawText("右", left + gw, ry, subPaint);
            subPaint.setTextAlign(Paint.Align.CENTER);
        }

        String tickLabel(boolean isX, int i, int n, int count) {
            if (hasGeo()) {
                double lo = isX ? gx0 : gy0;
                double hi = isX ? gx1 : gy1;
                return String.format(Locale.US, "%.0f", lo + (hi - lo) * i / n);
            }
            return "#" + Math.round((count - 1) * i / (float) n);
        }

        void paintText(Canvas canvas, String t2, float cx, float cy) {
            numPaint.setColor(0xFF2B1E24);
            numPaint.setTextAlign(Paint.Align.CENTER);
            canvas.drawText(t2, cx, cy + dp(1), numPaint);
            canvas.drawText(t2, cx, cy, numPaint);
        }
    }

    // ---- GPreviewBegin ----
    static class MeshLayer {
        float z;
        float[] seg = new float[1024];
        int n = 0;

        void add(float x0, float y0, float x1, float y1) {
            if (n + 4 > seg.length) {
                float[] t2 = new float[seg.length * 2];
                System.arraycopy(seg, 0, t2, 0, n);
                seg = t2;
            }
            seg[n++] = x0;
            seg[n++] = y0;
            seg[n++] = x1;
            seg[n++] = y1;
        }
    }

    static class GPreview {
        ArrayList<MeshLayer> layers = new ArrayList<MeshLayer>();
        float minx = Float.MAX_VALUE, maxx = -Float.MAX_VALUE;
        float miny = Float.MAX_VALUE, maxy = -Float.MAX_VALUE;
        float maxz = 0;
        int segCount = 0;
    }

    static GPreview parseGcode(String text) {
        GPreview gp = new GPreview();
        MeshLayer cur = null;
        float x = 0, y = 0, z = 0;
        double e = 0;
        boolean absPos = true, absE = true;
        String[] lines = text.split("\n");
        for (String raw : lines) {
            if (raw == null) continue;
            int sc = raw.indexOf(';');
            String ln = (sc >= 0 ? raw.substring(0, sc) : raw).trim();
            if (ln.length() < 2) continue;
            char c0 = Character.toUpperCase(ln.charAt(0));
            if (c0 != 'G' && c0 != 'M') continue;

            float[] v = new float[26];
            boolean[] hv = new boolean[26];
            int code = -1;
            char cmdLetter = 0;
            int i = 0;
            boolean first = true;
            while (i < ln.length()) {
                char ch = ln.charAt(i);
                if (!Character.isLetter(ch)) { i++; continue; }
                char up = Character.toUpperCase(ch);
                i++;
                int st = i;
                if (i < ln.length() && (ln.charAt(i) == '-' || ln.charAt(i) == '+')) i++;
                while (i < ln.length()) {
                    char cd = ln.charAt(i);
                    if (Character.isDigit(cd) || cd == '.') i++;
                    else break;
                }
                String num = ln.substring(st, i);
                if (first) {
                    cmdLetter = up;
                    if (num.length() > 0) {
                        try { code = (int) Float.parseFloat(num); } catch (Exception ex) { code = -1; }
                    }
                    first = false;
                } else if (num.length() > 0) {
                    try {
                        int k2 = up - 'A';
                        if (k2 >= 0 && k2 < 26) { v[k2] = Float.parseFloat(num); hv[k2] = true; }
                    } catch (Exception ex) { }
                }
            }

            if (cmdLetter == 'M') {
                if (code == 82) absE = true;
                else if (code == 83) absE = false;
                continue;
            }
            if (code == 90) { absPos = true; continue; }
            if (code == 91) { absPos = false; continue; }
            if (code == 92) { e = 0; continue; }
            if (code == 28) continue;
            if (code != 0 && code != 1 && code != 2 && code != 3) continue;

            float nx = x, ny = y, nz = z;
            if (hv['X' - 'A']) nx = absPos ? v['X' - 'A'] : x + v['X' - 'A'];
            if (hv['Y' - 'A']) ny = absPos ? v['Y' - 'A'] : y + v['Y' - 'A'];
            if (hv['Z' - 'A']) nz = absPos ? v['Z' - 'A'] : z + v['Z' - 'A'];

            boolean ext = false;
            if (hv['E' - 'A']) {
                if (absE) { ext = v['E' - 'A'] > e + 0.0001; e = v['E' - 'A']; }
                else { ext = v['E' - 'A'] > 0.0001; e += v['E' - 'A']; }
            }

            if (Math.abs(nz - z) > 0.0005) {
                z = nz;
                cur = null;
            }

            if (ext) {
                if (cur == null) {
                    cur = new MeshLayer();
                    cur.z = z;
                    gp.layers.add(cur);
                    if (z > gp.maxz) gp.maxz = z;
                }
                if (Math.abs(nx - x) > 0.0005 || Math.abs(ny - y) > 0.0005) {
                    cur.add(x, y, nx, ny);
                    gp.segCount++;
                    if (nx < gp.minx) gp.minx = nx;
                    if (nx > gp.maxx) gp.maxx = nx;
                    if (ny < gp.miny) gp.miny = ny;
                    if (ny > gp.maxy) gp.maxy = ny;
                    if (x < gp.minx) gp.minx = x;
                    if (x > gp.maxx) gp.maxx = x;
                    if (y < gp.miny) gp.miny = y;
                    if (y > gp.maxy) gp.maxy = y;
                    if (gp.segCount > 800000) break;
                }
            }
            x = nx;
            y = ny;
        }
        if (gp.segCount == 0) {
            gp.minx = 0; gp.maxx = 100; gp.miny = 0; gp.maxy = 100;
        } else {
            float pad = 3f;
            gp.minx -= pad; gp.maxx += pad; gp.miny -= pad; gp.maxy += pad;
        }
        return gp;
    }
    // ---- GPreviewEnd ----

    // ---------- G-code 预览视图 ----------
    class PreviewView extends View {
        GPreview gp;
        int upTo = 0;
        float rot = 30f;
        float downX = -1;
        Matrix mtx = new Matrix();
        float[] mv = new float[9];
        Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint pCur = new Paint(Paint.ANTI_ALIAS_FLAG);
        Paint pBg = new Paint();

        PreviewView(Context c) {
            super(c);
            pLine.setColor(0xFFCDB4BF);
            pCur.setColor(ACCENT);
            pBg.setColor(0x00FFFFFF);
        }

        void setPreview(GPreview g) { gp = g; upTo = 0; invalidate(); }

        void setUpTo(int i) { upTo = i; invalidate(); }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_DOWN) { downX = e.getX(); return true; }
            if (e.getAction() == MotionEvent.ACTION_MOVE && downX >= 0) {
                rot += (e.getX() - downX) * 0.8f;
                downX = e.getX();
                invalidate();
                return true;
            }
            if (e.getAction() == MotionEvent.ACTION_UP) { downX = -1; return true; }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            canvas.drawRect(0, 0, w, h, pBg);
            if (gp == null || gp.layers.isEmpty()) return;

            float cosT = 0.55f;
            float cx = (gp.minx + gp.maxx) / 2f;
            float cy = (gp.miny + gp.maxy) / 2f;
            float a = (float) Math.cos(Math.toRadians(rot));
            float si = (float) Math.sin(Math.toRadians(rot));

            float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
            float minY = Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
            for (int ix = 0; ix < 2; ix++) {
                for (int iy = 0; iy < 2; iy++) {
                    for (int iz = 0; iz < 2; iz++) {
                        float px = ix == 0 ? gp.minx : gp.maxx;
                        float py = iy == 0 ? gp.miny : gp.maxy;
                        float pz = iz == 0 ? 0 : gp.maxz;
                        float X = (px - cx) * a - (py - cy) * si;
                        float Y = -((px - cx) * si + (py - cy) * a) * cosT - pz;
                        if (X < minX) minX = X;
                        if (X > maxX) maxX = X;
                        if (Y < minY) minY = Y;
                        if (Y > maxY) maxY = Y;
                    }
                }
            }
            float bw = Math.max(1f, maxX - minX);
            float bh = Math.max(1f, maxY - minY);
            float k = Math.min((w - dp(18)) / bw, (h - dp(18)) / bh);
            float ox = (w - bw * k) / 2f - minX * k;
            float oy = (h - bh * k) / 2f - minY * k;

            int L = Math.min(upTo, gp.layers.size() - 1);
            float e0 = ox - k * a * cx + k * si * cy;
            float f0 = oy + k * cosT * (si * cx + a * cy);
            pLine.setStrokeWidth(1f / k);
            pCur.setStrokeWidth(1.8f / k);

            mv[0] = k * a;  mv[1] = -k * si; mv[2] = e0;
            mv[3] = -k * cosT * si; mv[4] = -k * cosT * a;
            mv[6] = 0; mv[7] = 0; mv[8] = 1;

            for (int i = 0; i <= L; i++) {
                MeshLayer ml = gp.layers.get(i);
                if (ml.n == 0) continue;
                mv[5] = f0 - k * ml.z;
                mtx.setValues(mv);
                canvas.save();
                canvas.concat(mtx);
                canvas.drawLines(ml.seg, 0, ml.n, i == L ? pCur : pLine);
                canvas.restore();
            }
        }
    }

    // ---------- 进度环 ----------
    class RingView extends View {
        Paint pBg, pArc, pTxt, pSub;
        float pct = 0f;

        RingView(Context c) {
            super(c);
            pBg = new Paint(Paint.ANTI_ALIAS_FLAG);
            pBg.setStyle(Paint.Style.STROKE);
            pBg.setStrokeWidth(dp(14));
            pBg.setColor(0xFFFFE1E9);

            pArc = new Paint(Paint.ANTI_ALIAS_FLAG);
            pArc.setStyle(Paint.Style.STROKE);
            pArc.setStrokeWidth(dp(14));
            pArc.setColor(ACCENT);
            pArc.setStrokeCap(Paint.Cap.ROUND);

            pTxt = new Paint(Paint.ANTI_ALIAS_FLAG);
            pTxt.setColor(TXT);
            pTxt.setTextAlign(Paint.Align.CENTER);
            pTxt.setFakeBoldText(true);
            pTxt.setTextSize(dp(42));

            pSub = new Paint(Paint.ANTI_ALIAS_FLAG);
            pSub.setColor(SUB);
            pSub.setTextAlign(Paint.Align.CENTER);
            pSub.setTextSize(dp(11));
        }

        void setProgress(float p) {
            pct = p;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) / 2f - dp(14);
            RectF rt = new RectF(cx - r, cy - r, cx + r, cy + r);
            canvas.drawArc(rt, 0, 360, false, pBg);
            if (pct > 0.001f) canvas.drawArc(rt, -90, 360 * pct, false, pArc);
            String s = Math.round(pct * 100) + "%";
            canvas.drawText(s, cx, cy + pTxt.getTextSize() / 3f, pTxt);
        }
    }
}
