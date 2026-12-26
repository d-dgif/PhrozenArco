package com.arco.handy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.tutk.IOTC.AVAPIs
import com.tutk.IOTC.IOTCAPIs
import com.tutk.IOTC.LogLevel
import com.tutk.IOTC.NebulaAPIs
import com.tutk.IOTC.NebulaAbort
import com.tutk.IOTC.St_AVClientStartInConfig
import com.tutk.IOTC.St_AVClientStartOutConfig
import com.tutk.IOTC.St_LogAttr
import com.tutk.IOTC.St_SInfoEx
import com.tutk.IOTC.TUTKGlobalAPIs
import com.tutk.IOTC.TUTKRegion
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Phrozen 官方云实时画面（TUTK / Kalay Nebula P2P）会话 —— ARCO 打印机实际使用的通道。
 * 之前走的 WebRTC（/start_webrtc + /webrtc 信令）在这台机器上打印机从不出现在房间，官方 App 能看画面
 * 是因为它走的是 TUTK：协议来自对 PhrozenGO 2.6.0 的静态分析（decompiled JS 里的 fun#42624 / PhrozenTutkView）。
 *
 * 流程：
 *   1) 连 Socket.IO 命名空间 /mobile（auth.token）：服务端会按设备推送 {type:"live", udid, pinCode, sn, w, h}
 *   2) POST /mobile/devices/{id}/live {"region":"cn"} 触发服务端下发上面的 live 事件（偶尔先推 liveError 999，会自动重试）
 *   3) TUTK SDK（PhrozenGO 内置的 libIOTCAPIs/libAVAPIs/libNebulaAPIs/libTUTKGlobalAPIs）：
 *        TUTK_SDK_Set_License_Key → TUTK_SDK_Set_Region(CN) → Nebula_Initialize → IOTC_Initialize2 → avInitialize
 *        Nebula_Client_New(udid) → Nebula_Client_Bind(ctx, pinCode, outCredential, 5s)
 *        IOTC_Client_Connect_By_Nebula(ctx, amToken, "phrozen", 5s)
 *        avClientStartEx(sid, ch0) → avSendJSONCtrlRequest(startVideo) → avRecvFrameData2 收帧
 *   4) 按帧头自动识别编码：H.264 交给 MediaCodec 输出到 SurfaceView；MJPEG 逐帧画到 TextureView。
 */
class CloudLive(context: Context) {
    interface Callback {
        fun onStatus(text: String)
        fun onConnected()
        fun onScreenshot(bitmap: Bitmap?, error: String?)
    }

    private val appCtx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("cloud-live").also { it.start() }
    private val h = Handler(thread.looper)

    @Volatile private var stopped = false
    @Volatile private var running = false
    private var cb: Callback? = null
    private var view: TutkCamView? = null
    private var token = ""
    private var deviceId = ""
    private var sn = ""
    private var attempt = 0
    private var lanIp = ""
    private var lanTried = 0
    @Volatile private var lanCall: okhttp3.Call? = null
    @Volatile private var lanThread: Thread? = null
    private var ws: WebSocket? = null
    @Volatile private var wsReady = false
    private var http: OkHttpClient? = null
    private var tutkThread: Thread? = null
    private var abort: NebulaAbort? = null
    private var liveRequested = false
    private var liveTry = 0
    private var tutkStarted = false
    private var phase = "启动中"
    private var liveResp = ""
    private val diag = ArrayDeque<String>()

    /** 屏幕诊断用的短日志（最多 7 条），帮助定位卡在哪一步 */
    private fun diagLine(entry: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        synchronized(diag) {
            diag.addLast("$t $entry")
            while (diag.size > 7) diag.removeFirst()
        }
    }

    private fun diagText(): String = synchronized(diag) { diag.joinToString("\n") }

    /** 开始连接：device 是官方 /mobile/devices 返回的那台设备（用列表里的 id 和 sn） */
    fun start(token: String, device: JSONObject, view: TutkCamView, cb: Callback) {
        stopped = false
        this.token = token
        this.cb = cb
        this.view = view
        this.sn = str(device, "sn")
        this.deviceId = str(device, "id")
        if (deviceId.isEmpty()) {
            val dev = device.optJSONObject("device")
            deviceId = if (dev != null) str(dev, "id") else ""
        }
        this.lanIp = str(device, "ip").trim()
        // 这台 ARCO 的摄像头画面需要转 180° 才是正的（和官方 App 对 ARCO 传 rotateDegree=180、本地连接页“翻转”默认开一致）
        try { view.rotateDegree = 180 } catch (_: Throwable) {}
        h.post { startCloud() }
    }

    // ———————————————————— 0. 打印机局域网摄像头（MJPEG over HTTP:81，和官方 App 同网时走这条） ————————————————————
    private fun startCloud() {
        if (stopped) return
        attempt = 0
        lanTried = 0
        setPhase("连接官方云通知通道")
        setStatus("正在连接官方云通知通道…")
        connectMobileSocket()
    }

    /** 开始一次官方云开流：先 /stoplive 清掉残留会话 → 再 /live，等 live 事件 → TUTK */
    private fun beginCloudAttempt() {
        if (stopped) return
        attempt++
        liveRequested = false
        tutkStarted = false
        liveTry = 0
        liveResp = ""
        setPhase("官方云开流（第 $attempt 次）")
        diagLine("attempt $attempt")
        setStatus(if (attempt == 1) "正在请求官方云开流…" else "正在重试官方云开流（第 $attempt 次）…")
        val tk = token
        val did = deviceId
        Thread({
            try { if (tk.isNotEmpty() && did.isNotEmpty()) CloudApi.stopLiveRaw(tk, did) } catch (_: Throwable) {}
            try { Thread.sleep(1000) } catch (_: InterruptedException) {}
            h.post {
                if (stopped) return@post
                if (wsReady) {
                    requestLive()
                } else {
                    setStatus("通知通道还没连上，正在重连…")
                    connectMobileSocket()
                }
            }
        }, "cloud-stoplive").start()
    }

    /** 失败时：未超过次数就稍等后整轮重来（stoplive → live → TUTK），否则提示失败 */
    private fun failOrRetry(msg: String) {
        if (stopped) return
        Log.w(TAG, "attempt $attempt failed: $msg")
        if (attempt < MAX_ATTEMPTS) {
            setStatus("$msg\n正在自动重试（$attempt/$MAX_ATTEMPTS）…")
            h.postDelayed({ if (!stopped) beginCloudAttempt() }, 2500)
        } else if (lanIp.isNotEmpty() && lanTried < 1) {
            lanTried++
            setStatus("$msg\n官方云通道暂时没连上，改为尝试局域网摄像头…")
            startLanFallback()
        } else {
            fail("$msg\n已自动重试 $MAX_ATTEMPTS 次")
        }
    }

    /** 云通道整轮失败后兜底：探一下打印机 81 端口的局域网摄像头（和本地连接页同一条 MJPEG 流） */
    private fun startLanFallback() {
        if (stopped) return
        setPhase("局域网摄像头（兜底）")
        val th = Thread({
            val ok = probeLanCamera()
            h.post {
                if (stopped) return@post
                if (ok) {
                    runLanMjpeg()
                } else {
                    Log.i(TAG, "LAN camera not reachable ($lanIp)")
                    fail("官方云通道没连上，局域网也没探测到打印机摄像头")
                }
            }
        }, "lan-probe")
        lanThread = th
        th.start()
    }

    private fun probeLanCamera(): Boolean {
        var conn: java.net.HttpURLConnection? = null
        try {
            conn = java.net.URL("http://$lanIp:81/webcam/?action=snapshot").openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 1500
            conn.readTimeout = 2500
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "ARCO3D-Cloud/1.0")
            val code = conn.responseCode
            if (code != 200) return false
            val ins = conn.inputStream
            val sig = ByteArray(3)
            var n = 0
            while (n < 3) {
                val r = ins.read(sig, n, 3 - n)
                if (r < 0) break
                n += r
            }
            try { ins.close() } catch (_: Throwable) {}
            val ok = n >= 3 && (sig[0].toInt() and 255) == 0xFF && (sig[1].toInt() and 255) == 0xD8
            Log.i(TAG, "LAN camera probe http=$code jpeg=$ok")
            return ok
        } catch (t: Throwable) {
            Log.i(TAG, "LAN camera probe failed: " + (t.message ?: t.javaClass.simpleName))
            return false
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun runLanMjpeg() {
        if (stopped) return
        setPhase("局域网摄像头直连（MJPEG）")
        setStatus("已连上打印机局域网摄像头，正在接收画面…")
        val th = Thread({ lanMjpegLoop() }, "lan-mjpeg")
        lanThread = th
        th.start()
    }

    private fun lanMjpegLoop() {
        val v = view ?: return
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(2000, TimeUnit.MILLISECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .build()
            val req = Request.Builder()
                .url("http://$lanIp:81/webcam/?action=stream")
                .header("User-Agent", "ARCO3D-Cloud/1.0")
                .build()
            val call = client.newCall(req)
            lanCall = call
            var frameNo = 0
            call.execute().use { resp ->
                if (!resp.isSuccessful) throw java.io.IOException("HTTP " + resp.code())
                val body = resp.body() ?: throw java.io.IOException("empty body")
                val ins = body.byteStream()
                val buf = ByteArray(256 * 1024)
                var acc = ByteArray(512 * 1024)
                var accLen = 0
                var connectedNotified = false
                var lastDraw = 0L
                while (!stopped && !Thread.currentThread().isInterrupted) {
                    val r = ins.read(buf)
                    if (r < 0) break
                    if (r == 0) continue
                    if (accLen + r > acc.size) acc = acc.copyOf(Math.max(acc.size * 2, accLen + r))
                    System.arraycopy(buf, 0, acc, accLen, r)
                    accLen += r
                    while (true) {
                        val st = findJpegSoi(acc, accLen)
                        if (st < 0) {
                            // 没有找到帧头：保留最后 1KB 防止半个标记被截断
                            if (accLen > 1024) {
                                System.arraycopy(acc, accLen - 1024, acc, 0, 1024)
                                accLen = 1024
                            }
                            break
                        }
                        val end = findJpegEoi(acc, st + 2, accLen)
                        if (end < 0) {
                            if (st > 0) {
                                System.arraycopy(acc, st, acc, 0, accLen - st)
                                accLen -= st
                            }
                            break
                        }
                        val flen = end - st
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastDraw >= 40) { // 最多约 25fps
                            lastDraw = now
                            val got = handleLanJpeg(acc, st, flen, v)
                            if (got && !connectedNotified) {
                                connectedNotified = true
                                Log.i(TAG, "LAN first frame decoded (#$frameNo, $flen bytes)")
                                main.post { if (!stopped) cb?.onConnected() }
                            }
                        }
                        frameNo++
                        val remain = accLen - end
                        if (remain > 0) System.arraycopy(acc, end, acc, 0, remain)
                        accLen = remain
                    }
                }
            }
            Log.i(TAG, "LAN stream ended (stopped=$stopped, frames=$frameNo)")
        } catch (t: Throwable) {
            if (!stopped) Log.w(TAG, "LAN stream error: " + (t.message ?: t.javaClass.simpleName))
        } finally {
            lanCall = null
        }
        if (!stopped) {
            // 局域网流中断：回退到官方云通道
            Log.i(TAG, "LAN stream closed, fallback to official cloud")
            h.post {
                if (!stopped) {
                    setStatus("局域网摄像头已断开，改用官方云通道…")
                    connectMobileSocket()
                }
            }
        }
    }

    private fun findJpegSoi(b: ByteArray, len: Int): Int {
        var i = 0
        while (i + 2 < len) {
            if ((b[i].toInt() and 255) == 0xFF && (b[i + 1].toInt() and 255) == 0xD8 && (b[i + 2].toInt() and 255) == 0xFF) return i
            i++
        }
        return -1
    }

    /** 返回 EOI(FF D9) 之后的下标；没找到返回 -1 */
    private fun findJpegEoi(b: ByteArray, from: Int, len: Int): Int {
        var i = from
        while (i + 1 < len) {
            if ((b[i].toInt() and 255) == 0xFF && (b[i + 1].toInt() and 255) == 0xD9) return i + 2
            i++
        }
        return -1
    }

    private fun handleLanJpeg(buf: ByteArray, off: Int, len: Int, v: TutkCamView): Boolean {
        try {
            val opts = BitmapFactory.Options()
            opts.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(buf, off, len, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return false
            if (!v.usingMjpegTarget) {
                v.mjpegWidth = opts.outWidth
                v.mjpegHeight = opts.outHeight
                v.switchToMjpegTarget()
            }
            val o2 = BitmapFactory.Options()
            o2.inPreferredConfig = Bitmap.Config.RGB_565
            var s = 1
            while (opts.outWidth / (s * 2) >= 640) s *= 2
            o2.inSampleSize = s
            val bmp = BitmapFactory.decodeByteArray(buf, off, len, o2) ?: return false
            main.post {
                if (!stopped) v.drawMjpegFrame(bmp) else try { bmp.recycle() } catch (_: Throwable) {}
            }
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    private fun setPhase(p: String) {
        phase = p
        Log.i(TAG, "phase: $p")
    }

    private fun setStatus(s: String) {
        val d = diagText()
        val full = if (d.isEmpty()) s else "$s\n\n$d"
        main.post { if (!stopped) cb?.onStatus(full) }
    }

    private fun fail(msg: String) {
        Log.w(TAG, "FAIL " + msg)
        setStatus(msg + "\n点「重连」再试")
    }

    // ———————————————————— 1. Socket.IO /mobile ————————————————————

    private fun connectMobileSocket() {
        if (stopped || ws != null) return
        setPhase("连接 /mobile 通知通道")
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .pingInterval(15, TimeUnit.SECONDS)
                .build()
            http = client
            val req = Request.Builder()
                .url(SOCKET_URL)
                .header("User-Agent", "ARCO3D-Cloud/1.0")
                .build()
            val socket = client.newWebSocket(req, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.i(TAG, "mobile ws open: " + response.code())
                    h.post { diagLine("ws open ${response.code()}") }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    h.post { if (!stopped) handleEio(text) }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    h.post {
                        if (!stopped && ws === webSocket) {
                            diagLine("ws closed $code")
                            wsReady = false
                            liveRequested = false
                            setStatus("通知通道已断开（$code），正在重连…")
                            ws = null
                            h.postDelayed({ if (!stopped) connectMobileSocket() }, 2000)
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.w(TAG, "mobile ws failure: " + t.message)
                    h.post {
                        if (!stopped && ws === webSocket) {
                            diagLine("ws fail")
                            wsReady = false
                            liveRequested = false
                            ws = null
                            h.postDelayed({ if (!stopped) connectMobileSocket() }, 2500)
                        }
                    }
                }
            })
            ws = socket
        } catch (t: Throwable) {
            Log.e(TAG, "mobile socket failed", t)
            fail("连接官方云通知通道失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun handleEio(text: String) {
        if (text.isEmpty()) return
        when {
            text.startsWith("0") -> {
                // Engine.IO open → 发 Socket.IO connect 到 /mobile 命名空间
                try {
                    val payload = JSONObject().put("token", token).toString()
                    ws?.send("40/mobile,$payload")
                    Log.i(TAG, "sent 40/mobile connect")
                } catch (_: Throwable) {
                }
            }

            text == "2" -> ws?.send("3")

            text.startsWith("40/mobile") -> {
                Log.i(TAG, "mobile namespace connected")
                diagLine("ns connected")
                wsReady = true
                if (attempt == 0) {
                    beginCloudAttempt()
                } else if (!tutkStarted) {
                    setPhase("通知通道已重连，请求开流")
                    requestLive()
                }
            }

            text.startsWith("44/mobile") || text.startsWith("41/mobile") -> {
                Log.w(TAG, "mobile namespace error: " + text.take(160))
                if (liveTry == 0) fail("官方云通知通道被拒绝（登录可能已过期）：" + text.take(60))
            }

            text.startsWith("42/mobile,") -> {
                try {
                    val arr = JSONArray(text.substring("42/mobile,".length))
                    val evSn = arr.optString(0, "")
                    val body = arr.optJSONObject(1) ?: return
                    val type = body.optString("type", "")
                    if (evSn.isNotEmpty() && sn.isNotEmpty() && evSn != sn) return
                    when (type) {
                        "live" -> onLiveEvent(body)
                        "liveError" -> onLiveError(body)
                        else -> {}
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "bad mobile event: " + text.take(120), t)
                }
            }
        }
    }

    private fun requestLive() {
        if (stopped || liveRequested) return
        liveRequested = true
        liveTry++
        try {
            val r = CloudApi.startLiveRaw(token, deviceId, "cn")
            liveResp = "live→${r.httpCode}:${r.text.replace("\n", " ").take(60)}"
            Log.i(TAG, "POST /live ($deviceId) http=${r.httpCode} body=${r.text.take(300)}")
            diagLine("/live ${r.httpCode}")
            if (r.httpCode !in 200..299) {
                failOrRetry("官方云开流请求失败（HTTP ${r.httpCode}）")
                return
            }
            val st = r.json?.optInt("status", 0) ?: 0
            if (st != 0) {
                failOrRetry("官方云开流被拒（status=$st）")
                return
            }
            setStatus("官方云已受理开流，等待推送直播凭据…（第 $attempt/$MAX_ATTEMPTS 次）")
            scheduleLiveDeadline()
        } catch (t: Throwable) {
            Log.e(TAG, "requestLive failed", t)
            failOrRetry("开流请求失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun scheduleLiveDeadline() {
        h.postDelayed({
            if (stopped || tutkStarted || tutkThread != null) return@postDelayed
            Log.w(TAG, "no live event after 20s (liveTry=$liveTry)")
            if (liveTry < 2) {
                liveRequested = false
                requestLive()
            } else {
                failOrRetry("等了很久没收到官方云推送的直播凭据")
            }
        }, 20000)
    }

    private fun onLiveError(body: JSONObject) {
        val code = body.optInt("code", 0)
        Log.w(TAG, "liveError code=$code")
        diagLine("liveError $code")
        // 与官方网页端一致：收到 liveError 只等待，不重发 /live（服务端准备好后会推 live 事件）
        setStatus("官方云正在准备打印机的视频通道（code=$code）…")
    }

    private fun onLiveEvent(body: JSONObject) {
        val udid = body.optString("udid", "")
        val pin = body.optString("pinCode", "")
        val w = body.optInt("resolutionWidth", 1280)
        val hh = body.optInt("resolutionHeight", 720)
        Log.i(TAG, "live event: udid=${udid.length}ch pin=${pin.length}ch res=${w}x$hh")
        diagLine("live udid=${udid.length} pin=${pin.length}")
        if (udid.isEmpty() || pin.isEmpty()) {
            fail("官方云返回的直播凭据不完整（udid/pinCode 为空）")
            return
        }
        if (tutkStarted) return
        tutkStarted = true
        try {
            view?.mjpegWidth = if (w > 0) w else 1280
            view?.mjpegHeight = if (hh > 0) hh else 720
        } catch (_: Throwable) {
        }
        setStatus("已拿到直播凭据，正在连接打印机（TUTK）…")
        val th = Thread({
            // 上一次连接如果还在收尾（反初始化 TUTK SDK），等它结束再初始化，避免 SDK 状态打架
            try { lastTutkThread?.takeIf { it !== Thread.currentThread() }?.join(3000) } catch (_: InterruptedException) {}
            tutkConnect(udid, pin, w, hh)
        }, "tutk-live")
        tutkThread = th
        lastTutkThread = th
        th.start()
    }

    // ———————————————————— 2. TUTK 连接与收流 ————————————————————

    private fun tutkConnect(udid: String, pin: String, rw: Int, rh: Int) {
        var ctx = 0L
        var sid = -1
        var avIdx = -1
        try {
            if (stopped) return
            setPhase("初始化 TUTK SDK")
            setStatus("正在初始化 TUTK SDK…")
            val lic = TUTKGlobalAPIs.TUTK_SDK_Set_License_Key(LICENSE_KEY)
            Log.i(TAG, "TUTK_SDK_Set_License_Key=$lic")
            if (lic < 0) {
                failOrRetry("TUTK 授权失败（$lic）")
                return
            }
            val reg = TUTKGlobalAPIs.TUTK_SDK_Set_Region(TUTKRegion.REGION_CN)
            Log.i(TAG, "TUTK_SDK_Set_Region=$reg")
            if (reg < 0) {
                failOrRetry("TUTK 设置区域失败（$reg）")
                return
            }
            try {
                val dir = appCtx.getExternalFilesDir(null)?.absolutePath
                if (dir != null) {
                    val attr = St_LogAttr()
                    attr.log_level = LogLevel.LEVEL_INFO
                    attr.path = "$dir/log_global.txt"
                    TUTKGlobalAPIs.TUTK_Set_Log_Attr(attr)
                    attr.path = "$dir/log_iotc.txt"
                    IOTCAPIs.IOTC_Set_Log_Attr(attr)
                    attr.path = "$dir/log_avapi.txt"
                    AVAPIs.AV_Set_Log_Attr(attr)
                    attr.path = "$dir/log_nebula.txt"
                    NebulaAPIs.Nebula_Set_Log_Attr(attr)
                }
            } catch (_: Throwable) {
            }
            val ni = NebulaAPIs.Nebula_Initialize()
            Log.i(TAG, "Nebula_Initialize=$ni")
            if (ni < 0 && ni != -40032) {
                failOrRetry("Nebula_Initialize=$ni")
                return
            }
            val ii = IOTCAPIs.IOTC_Initialize2(0)
            Log.i(TAG, "IOTC_Initialize2=$ii")
            if (ii < 0 && ii != -3) {
                failOrRetry("IOTC_Initialize2=$ii")
                return
            }
            val ai = AVAPIs.avInitialize(32)
            Log.i(TAG, "avInitialize=$ai")
            if (ai < 0 && ai != -20031) {
                failOrRetry("avInitialize=$ai")
                return
            }

            if (stopped) return
            setPhase("TUTK 绑定设备")
            setStatus("TUTK 正在请求设备绑定…")
            val ctxArr = LongArray(1)
            val nb = NebulaAPIs.Nebula_Client_New(udid, ctxArr)
            Log.i(TAG, "Nebula_Client_New=$nb")
            if (nb < 0) {
                failOrRetry("Nebula_Client_New=$nb")
                return
            }
            ctx = ctxArr[0]
            // 绑定接口在 live 事件刚下发时会偶发 code 1006 "udid login expiration"（SDK 映射成 -40044 / -40042），
            // 实测用同一对 udid/pinCode 等 1~2 秒重试就能成功；所以这里原地重试绑定，而不是立刻放弃整轮开流。
            var bind = -1
            var bindTry = 0
            val bindStart = SystemClock.elapsedRealtime()
            while (true) {
                if (stopped) return
                bindTry++
                val ab = NebulaAbort()
                abort = ab
                val credOut = arrayOf("")
                bind = NebulaAPIs.Nebula_Client_Bind(ctx, pin, credOut, BIND_TIMEOUT_MS, ab)
                Log.i(TAG, "Nebula_Client_Bind#$bindTry=$bind")
                diagLine("bind#$bindTry=$bind")
                if (bind >= 0) break
                val retryable = bind == -40044 || bind == -40042 || bind == -40001
                val spent = SystemClock.elapsedRealtime() - bindStart
                if (!retryable || bindTry >= BIND_MAX_TRIES || spent > BIND_BUDGET_MS) break
                setStatus("绑定服务器还没同步到本次凭据（$bind），稍后重试（第 ${bindTry + 1}/$BIND_MAX_TRIES 次）…")
                try { if (ctx != 0L) NebulaAPIs.Nebula_Client_Delete(ctx) } catch (_: Throwable) {}
                ctx = 0L
                try { Thread.sleep(BIND_RETRY_GAP_MS) } catch (_: InterruptedException) { return }
                if (stopped) return
                val c2 = LongArray(1)
                val nr = NebulaAPIs.Nebula_Client_New(udid, c2)
                Log.i(TAG, "Nebula_Client_New(retry $bindTry)=$nr")
                if (nr < 0) {
                    bind = nr
                    break
                }
                ctx = c2[0]
            }
            if (bind < 0) {
                failOrRetry("Nebula_Client_Bind=$bind（${nebulaErrText(bind)}）")
                return
            }
            if (stopped) return

            setPhase("TUTK 连接打印机")
            setStatus("TUTK 正在连接打印机…")
            var connTry = 0
            while (true) {
                if (stopped) return
                connTry++
                val ab2 = NebulaAbort()
                abort = ab2
                sid = IOTCAPIs.IOTC_Client_Connect_By_Nebula(ctx, AM_TOKEN, RENT_REALM, CONNECT_TIMEOUT_MS, ab2)
                Log.i(TAG, "IOTC_Client_Connect_By_Nebula#$connTry=$sid")
                diagLine("connect#$connTry=$sid")
                // -40004 = 云网桥接口偶发 HTTP 非 2xx，-40001 = 请求超时，都可以原地再试一次
                val connRetryable = sid == -40004 || sid == -40001
                if (sid >= 0 || !connRetryable || connTry >= CONNECT_MAX_TRIES) break
                setStatus("连接打印机网关偶发错误（$sid），稍后重试（第 ${connTry + 1}/$CONNECT_MAX_TRIES 次）…")
                try { Thread.sleep(CONNECT_RETRY_GAP_MS) } catch (_: InterruptedException) { return }
            }
            if (sid < 0) {
                failOrRetry("TUTK 连接打印机失败（$sid）${nebulaErrText(sid)}")
                return
            }
            try {
                val info = St_SInfoEx()
                val chk = IOTCAPIs.IOTC_Session_Check_Ex(sid, info)
                Log.i(TAG, "IOTC_Session_Check_Ex=$chk mode=${info.Mode} relay=${info.RelayType} ip=${String(info.RemoteIP).trim()}")
            } catch (_: Throwable) {
            }

            if (stopped) return
            setPhase("TUTK 打开视频通道")
            setStatus("TUTK 已连上打印机，正在打开视频通道…")
            val inCfg = St_AVClientStartInConfig()
            inCfg.iotc_session_id = sid
            inCfg.iotc_channel_id = 0
            inCfg.timeout_sec = 5
            inCfg.account_or_identity = ""
            inCfg.password_or_token = ""
            inCfg.resend = 1
            inCfg.security_mode = 1
            inCfg.auth_type = 2
            val outCfg = St_AVClientStartOutConfig()
            avIdx = AVAPIs.avClientStartEx(inCfg, outCfg)
            Log.i(TAG, "avClientStartEx=$avIdx")
            diagLine("av=$avIdx")
            if (avIdx < 0) {
                failOrRetry("avClientStartEx=$avIdx")
                return
            }
            AVAPIs.avClientSetRecvBufMaxSize(avIdx, 3000)

            val resp = arrayOf("")
            val jc = AVAPIs.avSendJSONCtrlRequest(avIdx, "{\"func\":\"startVideo\",\"args\":{\"value\":true}}", resp, 10)
            Log.i(TAG, "avSendJSONCtrlRequest=$jc resp=${resp[0].take(120)}")
            diagLine("startVideo=$jc")
            if (jc != 0) {
                failOrRetry("startVideo 请求失败（$jc）")
                return
            }
            setPhase("等待视频帧")
            setStatus("已连接打印机，等待视频帧…")
            recvLoop(avIdx, rw, rh)
        } catch (t: Throwable) {
            Log.e(TAG, "tutkConnect error", t)
            if (!stopped) failOrRetry("TUTK 异常：" + (t.message ?: t.javaClass.simpleName))
        } finally {
            running = false
            try { if (avIdx >= 0) AVAPIs.avClientStop(avIdx) } catch (_: Throwable) {}
            try { if (sid >= 0) IOTCAPIs.IOTC_Session_Close(sid) } catch (_: Throwable) {}
            try { if (ctx != 0L) NebulaAPIs.Nebula_Client_Delete(ctx) } catch (_: Throwable) {}
            try {
                AVAPIs.avDeInitialize()
                IOTCAPIs.IOTC_DeInitialize()
                NebulaAPIs.Nebula_DeInitialize()
            } catch (_: Throwable) {
            }
            Log.i(TAG, "tutk thread exit")
        }
    }

    private fun nebulaErrText(code: Int): String = when (code) {
        -40004 -> "（官方云网关返回错误，可能是上一次会话没释放，已自动重试）"
        -40001 -> "（请求超时）"
        -40044 -> "（绑定服务器还没同步到本次凭据，已原地重试）"
        -40042 -> "（绑定请求被拒绝，已原地重试）"
        -13, -1 -> "（打印机没有应答：确认打印机已开机联网，并在屏幕上开启远程控制）"
        else -> ""
    }

    private fun recvLoop(avIdx: Int, rw: Int, rh: Int) {
        running = true
        val frameInfo = ByteArray(16)
        val videoBuf = ByteArray(VIDEO_BUF_SIZE)
        val outLen = IntArray(1)
        val infoLen = IntArray(1)
        val frameNo = IntArray(1)
        val lostNo = IntArray(1)
        var codec = 0
        var connectedNotified = false
        val decoder = H264Decoder(rw, rh)
        var lastMjpegDraw = 0L
        var noDataStreak = 0
        while (!stopped && running) {
            val ret = AVAPIs.avRecvFrameData2(avIdx, videoBuf, VIDEO_BUF_SIZE, outLen, infoLen, frameInfo, 16, frameNo, lostNo)
            if (ret == -20012) {
                // 暂时没数据
                noDataStreak++
                try { Thread.sleep(if (noDataStreak > 200) 50L else 30L) } catch (_: InterruptedException) { break }
                continue
            }
            if (ret == -20013 || ret == -20014) {
                try { Thread.sleep(15L) } catch (_: InterruptedException) { break }
                continue
            }
            if (ret == -20015 || ret == -20016 || ret == -20010) {
                Log.w(TAG, "recv loop end: $ret")
                fail("视频连接被打印机关闭（$ret）")
                break
            }
            if (ret < 0) {
                Log.w(TAG, "avRecvFrameData2 error $ret")
                fail("收视频帧出错（$ret）")
                break
            }
            if (ret == 0) continue
            noDataStreak = 0
            if (codec == 0) {
                codec = ((frameInfo[1].toInt() and 255) shl 8) or (frameInfo[0].toInt() and 255)
                Log.i(TAG, "codec auto-detected: 0x" + Integer.toHexString(codec) + " (" + codecName(codec) + ")")
                if (codec == 79) view?.switchToMjpegTarget()
            }
            try {
                if (codec == 79) {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastMjpegDraw >= 66) {
                        lastMjpegDraw = now
                        val drew = handleMjpeg(videoBuf, ret, rw, rh)
                        if (drew && !connectedNotified) {
                            connectedNotified = true
                            Log.i(TAG, "first mjpeg frame drawn")
                            setStatus("官方实时画面已连接")
                        }
                    }
                } else {
                    val got = decoder.handle(videoBuf, ret)
                    if (got && !connectedNotified) {
                        connectedNotified = true
                        Log.i(TAG, "first frame decoded")
                        main.post { if (!stopped) cb?.onConnected() }
                    }
                    if (decoder.stop) {
                        fail("H.264 解码器多次重启仍失败")
                        break
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "frame handle error", t)
            }
        }
        decoder.release()
        Log.i(TAG, "recvLoop exit (stopped=$stopped)")
    }

    private fun codecName(c: Int): String = when (c) {
        76 -> "MPEG4"
        77 -> "H263"
        78 -> "H264"
        79 -> "MJPEG"
        80 -> "HEVC"
        else -> "UNKNOWN"
    }

    private fun handleMjpeg(buf: ByteArray, len: Int, rw: Int, rh: Int): Boolean {
        val v = view ?: return false
        if (!v.usingMjpegTarget || !v.textureReady) return false
        try {
            val opts = BitmapFactory.Options()
            opts.inJustDecodeBounds = true
            BitmapFactory.decodeByteArray(buf, 0, len, opts)
            val o2 = BitmapFactory.Options()
            o2.inPreferredConfig = Bitmap.Config.RGB_565
            o2.inSampleSize = sampleSize(opts, if (rw > 0) rw else 1280, if (rh > 0) rh else 720)
            val bmp = BitmapFactory.decodeByteArray(buf, 0, len, o2) ?: return false
            main.post { if (!stopped) v.drawMjpegFrame(bmp) else try { bmp.recycle() } catch (_: Throwable) {} }
            return true
        } catch (_: Throwable) {
            return false
        }
    }

    private fun sampleSize(o: BitmapFactory.Options, reqW: Int, reqH: Int): Int {
        var s = 1
        if (reqW > 0 && reqH > 0 && (o.outHeight > reqH || o.outWidth > reqW)) {
            val hh = o.outHeight / 2
            val ww = o.outWidth / 2
            while (hh / s >= reqH && ww / s >= reqW) s *= 2
        }
        return s
    }

    /**
     * H.264 解码器：按官方 PhrozenTutkView 的做法——
     *   首帧先扫 00 00 00 01 起始码取 SPS/PPS → MediaCodec 配置 csd-0/csd-1 → 每次把整帧喂进去并把输出帧
     *   releaseOutputBuffer(..., true) 直接渲染到 SurfaceView。硬件解码 3 秒不出帧就退到软件解码（最多重启 5 次）。
     */
    private inner class H264Decoder(private val rw: Int, private val rh: Int) {
        private var codec: MediaCodec? = null
        private var sps: ByteArray? = null
        private var pps: ByteArray? = null
        private var preferSw = false
        private var resets = 0
        private var outputs = 0
        private var createdAt = 0L
        private var inputFull = 0
        private val info = MediaCodec.BufferInfo()
        @Volatile var stop = false

        fun release() {
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            codec = null
        }

        private fun resetCodec(switchToSw: Boolean) {
            if (switchToSw && outputs == 0) preferSw = true
            resets++
            release()
            sps = null
            pps = null
            createdAt = 0L
            inputFull = 0
            if (resets > 5) stop = true
            try { Thread.sleep(100L * resets) } catch (_: InterruptedException) {}
        }

        private fun createCodec(): MediaCodec? {
            if (preferSw) {
                for (name in arrayOf("c2.android.avc.decoder", "OMX.google.h264.decoder")) {
                    try {
                        val c = MediaCodec.createByCodecName(name)
                        Log.i(TAG, "MediaCodec sw: $name")
                        return c
                    } catch (_: Throwable) {
                    }
                }
            }
            return try {
                MediaCodec.createDecoderByType("video/avc")
            } catch (t: Throwable) {
                Log.w(TAG, "createDecoderByType failed", t)
                null
            }
        }

        private fun scanNals(buf: ByteArray, len: Int) {
            // 扫 4 字节 / 3 字节起始码，找 NAL type 7(SPS) / 8(PPS)
            var i = 0
            while (i + 4 < len) {
                val sc4 = buf[i].toInt() == 0 && buf[i + 1].toInt() == 0 && buf[i + 2].toInt() == 0 && buf[i + 3].toInt() == 1
                val sc3 = !sc4 && buf[i].toInt() == 0 && buf[i + 1].toInt() == 0 && buf[i + 2].toInt() == 1
                if (!sc4 && !sc3) {
                    i++
                    continue
                }
                val nalStart = if (sc4) i + 4 else i + 3
                if (nalStart >= len) break
                val type = buf[nalStart].toInt() and 0x1F
                // 找下一个起始码
                var j = nalStart + 1
                var end = len
                while (j + 3 < len) {
                    if (buf[j].toInt() == 0 && buf[j + 1].toInt() == 0 &&
                        ((buf[j + 2].toInt() == 0 && buf[j + 3].toInt() == 1) || buf[j + 2].toInt() == 1)
                    ) {
                        end = j
                        break
                    }
                    j++
                }
                val size = end - nalStart
                if (size > 0) {
                    if (type == 7) {
                        sps = buf.copyOfRange(nalStart, end)
                        Log.i(TAG, "SPS found: $size bytes")
                    } else if (type == 8) {
                        pps = buf.copyOfRange(nalStart, end)
                        Log.i(TAG, "PPS found: $size bytes")
                    }
                }
                i = if (end < len) end else len
            }
        }

        private fun ensureCodec(): Boolean {
            if (codec != null) return true
            val s = sps ?: return false
            val p = pps ?: return false
            val v = view ?: return false
            val surface = v.surface
            if (!v.surfaceReady || surface == null || !surface.isValid) return false
            val w: Int
            val h: Int
            if (rw >= rh) {
                w = if (rw > 0) rw else 1280
                h = if (rh > 0) rh else 720
            } else {
                w = if (rh > 0) rh else 1280
                h = if (rw > 0) rw else 720
            }
            try {
                val fmt = MediaFormat.createVideoFormat("video/avc", w, h)
                fmt.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(s))
                fmt.setByteBuffer("csd-1", java.nio.ByteBuffer.wrap(p))
                fmt.setInteger("max-input-size", w * h * 2)
                val c = createCodec() ?: return false
                c.configure(fmt, surface, null, 0)
                c.start()
                codec = c
                outputs = 0
                createdAt = System.currentTimeMillis()
                inputFull = 0
                Log.i(TAG, "MediaCodec started (${w}x${h}, sw=$preferSw)")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "MediaCodec init failed", t)
                try { codec?.release() } catch (_: Throwable) {}
                codec = null
                if (!preferSw) {
                    preferSw = true
                    Log.i(TAG, "switch to sw decoder after init failure")
                } else {
                    resets++
                    if (resets > 5) stop = true
                }
                return false
            }
        }

        /** 喂一帧；返回 true 表示这一轮解码出了可显示的画面 */
        fun handle(buf: ByteArray, len: Int): Boolean {
            if (codec == null) scanNals(buf, len)
            if (codec == null) {
                if (!ensureCodec()) return false
            }
            val c = codec ?: return false
            var produced = false
            try {
                val inIdx = c.dequeueInputBuffer(10000L)
                if (inIdx >= 0) {
                    val ib = c.getInputBuffer(inIdx)
                    if (ib != null) {
                        ib.clear()
                        if (len <= ib.remaining()) {
                            ib.put(buf, 0, len)
                            c.queueInputBuffer(inIdx, 0, len, System.nanoTime() / 1000, 0)
                        } else {
                            c.queueInputBuffer(inIdx, 0, 0, 0, 0)
                        }
                    }
                    inputFull = 0
                } else {
                    inputFull++
                    if (inputFull > 10) {
                        Log.w(TAG, "input buffer full, reset codec")
                        resetCodec(true)
                        return false
                    }
                }
                var oi = c.dequeueOutputBuffer(info, 0)
                while (oi >= 0) {
                    outputs++
                    produced = true
                    c.releaseOutputBuffer(oi, true)
                    oi = c.dequeueOutputBuffer(info, 0)
                }
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    var o2 = c.dequeueOutputBuffer(info, 10000)
                    while (o2 >= 0) {
                        outputs++
                        produced = true
                        c.releaseOutputBuffer(o2, true)
                        o2 = c.dequeueOutputBuffer(info, 0)
                    }
                }
                if (outputs == 0 && createdAt > 0 && System.currentTimeMillis() - createdAt > 3000) {
                    Log.w(TAG, "no output in 3s, reset codec")
                    resetCodec(true)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "codec feed error: " + t.message)
                if (outputs == 0) preferSw = true
                resetCodec(false)
            }
            return produced
        }
    }

    // ———————————————————— 3. 截图 / 停止 ————————————————————

    /** 从当前画面抓一张图（回调在主线程） */
    fun requestScreenshot() {
        main.post {
            if (stopped) {
                cb?.onScreenshot(null, "连接已关闭")
                return@post
            }
            val v = view
            if (v == null) {
                cb?.onScreenshot(null, "画面还没连接")
                return@post
            }
            v.capture { bmp, err -> cb?.onScreenshot(bmp, err) }
        }
    }

    fun stop() {
        stopped = true
        running = false
        cb = null
        try { lanCall?.cancel() } catch (_: Throwable) {}
        lanCall = null
        try { lanThread?.interrupt() } catch (_: Throwable) {}
        try { abort?.abort() } catch (_: Throwable) {}
        try { ws?.close(1000, "bye") } catch (_: Throwable) {}
        ws = null
        http = null
        try { h.removeCallbacksAndMessages(null) } catch (_: Throwable) {}
        try { thread.quitSafely() } catch (_: Throwable) {}
        try { tutkThread?.interrupt() } catch (_: Throwable) {}
        val tk = token
        val did = deviceId
        if (tk.isNotEmpty() && did.isNotEmpty()) {
            Thread({ try { CloudApi.stopLiveRaw(tk, did) } catch (_: Throwable) {} }, "cloud-stop").start()
        }
    }

    private fun str(o: JSONObject, key: String): String {
        val v = o.opt(key)
        if (v == null || v == JSONObject.NULL) return ""
        return v.toString()
    }

    companion object {
        private const val TAG = "CloudLive"
        private const val SOCKET_URL = "wss://device.phrozen3d.com/socket.io/?EIO=4&transport=websocket"
        private const val VIDEO_BUF_SIZE = 2_000_000
        private const val MAX_ATTEMPTS = 3
        // Nebula 绑定原地重试：绑定接口在 live 事件刚下发时会偶发 code 1006（-40044），1~2 秒后重试即成功
        private const val BIND_TIMEOUT_MS = 15000
        private const val BIND_MAX_TRIES = 5
        private const val BIND_BUDGET_MS = 45000L
        private const val BIND_RETRY_GAP_MS = 1500L
        // TUTK 连接偶发网关错误（-40004）/超时（-40001）时原地重试
        private const val CONNECT_TIMEOUT_MS = 15000
        private const val CONNECT_MAX_TRIES = 3
        private const val CONNECT_RETRY_GAP_MS = 2000L
        @Volatile private var lastTutkThread: Thread? = null

        // 官方 PhrozenGO 2.6.0 内置的 TUTK/Kalay 授权串与 amToken（静态分析自 APK 的 JS bundle）
        private const val LICENSE_KEY = "AQAAAHNZ4EtdZLb/0yvp1HkfyrRPs08SoXDu2RvN5g5244aCTyi/jJduP4/j0eChhByj62Uy20jPjE5NGhDulnqJqsZ5v8qZ6EH0Kfy9NxndHvMSWFHa+H0hEbsqUfKABrL/GO/mkjWAUPnYr6e96GQG5UBr0k4VE6x5JWOqas7hObh4assm1L5qaiNTwD0+//JCr4vFMXKuys3Hz3777wCDHQAb"
        private const val AM_TOKEN = "YlJGREI3ZnpFTjZ4OFp6Q3lMVnc2QWxNRk1NTHduaWU6N0UxZXZBN1FQajA0d3NTZ3hmYUlOOEN4Q2gxejJnN0pienpFWXVjYTd3RGNISEowV20xNjRYWUk3eTFiVXNaVzpwaHJvemVu"
        private const val RENT_REALM = "phrozen"
    }
}