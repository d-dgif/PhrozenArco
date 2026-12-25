package com.arco.handy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import io.socket.client.IO
import io.socket.client.Socket
import org.json.JSONArray
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import java.net.URI
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Phrozen 官方云实时画面（WebRTC）会话。
 * 协议来自对 PhrozenGO 2.6.0 的静态分析，属于未公开接口：
 *   1) POST /mobile/devices/{id}/start_webrtc 拿 ICE(TURN) 凭据，并通知打印机准备推流；
 *   2) Socket.IO（wss://device.phrozen3d.com/webrtc，namespace /webrtc，auth.token）做信令：
 *      join-room {roomId: "device-" + SN}，发 offer / 收 answer / 互发 ICE；
 *   3) 视频轨直接渲染；控制数据通道 "control" 用来发截图请求，打印机回 base64 图片。
 */
class CloudLive(context: Context) {
    interface Callback {
        fun onStatus(text: String)
        fun onVideoTrack(track: VideoTrack)
        fun onScreenshot(bitmap: Bitmap?, error: String?)
    }

    private val appCtx = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("cloud-live").also { it.start() }
    private val h = Handler(thread.looper)

    @Volatile private var stopped = false
    private var pc: PeerConnection? = null
    private var socket: Socket? = null
    private var dc: DataChannel? = null
    private var videoTrack: VideoTrack? = null
    private var cb: Callback? = null
    private var token = ""
    private var sn = ""
    private var roomId = ""
    private var dataOpen = false
    private var answered = false
    private var targetAttempt = 0
    private var waitStart = 0L
    private var sessionActive = false
    // —— 诊断信息（显示在状态文字里，方便排查“连不上”） ——
    private var startCands: List<String> = emptyList()
    private var startOkId = ""
    private var iceCount = 0
    private var iceFallback = false
    private var sigState = "未连接"
    private var offerCount = 0
    private var lastTarget = ""
    private var lastTargetId = ""
    private val pendingIce = ArrayList<String>()
    private var strategyIdx = 0
    private var lastJoinAt = 0L
    private var rxEvents = 0
    private var lastRx = ""
    private var gotRemoteOffer = false
    private var retriggered = false
    private var retriggerAtSec = -1
    private var myPeerId = ""
    private var joinPayload = ""
    private var respInfo = ""
    private var caps = ""
    private var devKeys = ""
    private val attempts = ArrayList<String>()
    private val evCounts = LinkedHashMap<String, Int>()
    private var shotSeq = 0
    private val shots = ConcurrentHashMap<String, Shot>()

    init {
        // WebRTC 工厂与 EGL 上下文在调用线程（主线程）先建好，后续会话线程直接复用
        try {
            ensureFactory()
        } catch (t: Throwable) {
            Log.e(TAG, "init webrtc failed", t)
        }
    }

    private class Shot {
        val chunks = HashMap<Int, String>()
        var total = 1
        var done = false
    }

    /** 在主线程调用一次即可：初始化 WebRTC 工厂与编解码器用的 EGL 上下文 */
    @Synchronized
    private fun ensureFactory(): PeerConnectionFactory {
        if (factory == null) {
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(appCtx).createInitializationOptions()
            )
            val e = factoryEgl ?: EglBase.create().also { factoryEgl = it }
            factory = PeerConnectionFactory.builder()
                .setVideoEncoderFactory(DefaultVideoEncoderFactory(e.eglBaseContext, true, true))
                .setVideoDecoderFactory(DefaultVideoDecoderFactory(e.eglBaseContext))
                .createPeerConnectionFactory()
        }
        return factory!!
    }

    /** 开始连接：device 是官方 /mobile/devices 返回的那台设备（需要 id / sn / device.moduleID） */
    fun start(token: String, device: JSONObject, cb: Callback) {
        stopped = false
        this.token = token
        this.cb = cb
        this.sn = str(device, "sn")
        this.roomId = "device-" + sn
        val dev = device.optJSONObject("device")
        val cands = ArrayList<String>()
        // 官方 App 的 start_webrtc 用的设备标识是 device.moduleID（不是列表的 id），所以优先用它
        (if (dev != null) str(dev, "moduleID") else "").takeIf { it.isNotEmpty() }?.let { cands.add(it) }
        str(device, "id").takeIf { it.isNotEmpty() && !cands.contains(it) }?.let { cands.add(it) }
        sn.takeIf { it.isNotEmpty() && !cands.contains(it) }?.let { cands.add(it) }
        startCands = cands
        caps = "webrtc=" + flag(dev, "withWebRTC") + " live=" + flag(dev, "withLive") + " shot=" + flag(dev, "withScreenshot")
        try {
            devKeys = "[" + device.keys().asSequence().joinToString(",") + "]"
            if (dev != null) devKeys += ".device[" + dev.keys().asSequence().joinToString(",") + "]"
        } catch (_: Throwable) {
        }
        h.post { doStart(cands) }
    }

    private fun doStart(cands: List<String>) {
        if (stopped) return
        try {
            setStatus("正在请求官方云开流…")
            val ice = JSONArray()
            val seen = HashSet<String>()
            var lastErr: String? = null
            attempts.clear()
            for (cid in cands) {
                val tag = cid.takeLast(6)
                try {
                    val r = CloudApi.startWebRtcRaw(token, cid)
                    val root = r.json
                    val data = root?.optJSONObject("data")
                    val st = data?.optInt("status", 0) ?: -1
                    val shortCid = tag
                    val preview = r.text.replace("\n", " ").take(110)
                    attempts.add(shortCid + "→" + r.httpCode + ":" + preview)
                    Log.i(TAG, "start_webrtc($cid) http=" + r.httpCode + " body=" + r.text.take(400))
                    if (r.httpCode !in 200..299) {
                        lastErr = "HTTP " + r.httpCode
                        continue
                    }
                    if (root == null) {
                        lastErr = "返回不是 JSON"
                        continue
                    }
                    val rootSt = root.optInt("status", root.optInt("code", 0))
                    if (rootSt != 0) {
                        lastErr = statusOf(rootSt)
                        continue
                    }
                    if (st != 0) {
                        lastErr = "开流被拒 status=$st"
                        continue
                    }
                    if (data == null || data.length() == 0) {
                        lastErr = "data 为空"
                        continue
                    }
                    startOkId = cid
                    respInfo = "data[" + data.keys().asSequence().joinToString(",") + "]"
                    val cfg = data.optJSONObject("config")
                    if (cfg != null) respInfo += " cfg[" + cfg.keys().asSequence().joinToString(",") + "]"
                    extractIce(data, ice, seen)
                    if (ice.length() > 0) break
                } catch (e: Exception) {
                    val em = e.message ?: e.javaClass.simpleName
                    lastErr = em
                    attempts.add(tag + "→异常:" + em.take(40))
                    Log.w(TAG, "start_webrtc($cid) failed: $lastErr")
                }
            }
            if (startOkId.isEmpty()) {
                setStatus("开流失败：" + (lastErr ?: "未知错误") + "\n" + attempts.joinToString("\n"))
                return
            }
            iceCount = ice.length()
            if (stopped) return
            waitStart = SystemClock.elapsedRealtime()
            sessionActive = true
            setStatus("已通知官方云开流（" + (if (iceCount > 0) "拿到中继" else "无中继") + "），打印机准备中（约 20–40 秒）…")
            setupPeer(ice)
            h.postDelayed({ if (!stopped) connectSignal() }, 1200)
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            setStatus("实时画面启动失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    /** 从 start_webrtc 返回里尽量找出 ICE 服务器（字段位置可能是 data/config 下的 iceServers / ice_servers 等） */
    private fun extractIce(data: JSONObject, out: JSONArray, seen: HashSet<String>) {
        val holders = ArrayList<JSONObject>()
        holders.add(data)
        data.optJSONObject("config")?.let { holders.add(it) }
        data.optJSONObject("config")?.optJSONObject("webrtc")?.let { holders.add(it) }
        data.optJSONObject("webrtc")?.let { holders.add(it) }
        for (h in holders) {
            for (k in arrayOf("iceServers", "ice_servers", "iceServersList", "ice")) {
                val v = h.opt(k) ?: continue
                if (v is JSONArray) {
                    for (i in 0 until v.length()) {
                        val o = v.optJSONObject(i) ?: continue
                        if (seen.add(o.toString())) out.put(o)
                    }
                } else if (v is JSONObject) {
                    if (seen.add(v.toString())) out.put(v)
                }
            }
        }
    }

    private fun flag(o: JSONObject?, key: String): String {
        if (o == null) return "-"
        val v = o.opt(key) ?: return "-"
        return when (v) {
            is Boolean -> if (v) "1" else "0"
            is Number -> if (v.toInt() != 0) "1" else "0"
            else -> {
                val t = v.toString().lowercase()
                if (t == "true" || t == "1") "1" else "0"
            }
        }
    }

    private fun connectSignal() {
        if (stopped || socket != null) return
        try {
            val opts = IO.Options()
            opts.transports = arrayOf("websocket")
            opts.auth = HashMap<String, String>().also { it["token"] = token }
            opts.reconnection = true
            opts.timeout = 10000
            val s = IO.socket(URI(SIGNAL_URL), opts)
            socket = s
            try {
                s.onAnyIncoming { args ->
                    try {
                        val first = args.firstOrNull()?.toString() ?: ""
                        val preview = (if (args.size > 1) args[1]?.toString() else first)?.replace("\n", " ")?.take(60) ?: ""
                        val label = if (args.size > 1) first else "pkt"
                        h.post {
                            rxEvents++
                            lastRx = label + (if (preview.isNotEmpty()) " " + preview else "")
                            evCounts[label] = (evCounts[label] ?: 0) + 1
                            Log.i(TAG, "rx " + label + " " + preview)
                        }
                    } catch (_: Throwable) {
                    }
                }
            } catch (_: Throwable) {
            }
            s.on(Socket.EVENT_CONNECT) {
                if (stopped) return@on
                sigState = "已连 /webrtc"
                try {
                    s.emit("join-room", JSONObject().put("roomId", roomId))
                    lastJoinAt = SystemClock.elapsedRealtime()
                } catch (_: Throwable) {
                }
                try {
                    synchronized(pendingIce) {
                        for (p in pendingIce) {
                            try {
                                s.emit("webrtc-ice-candidate", JSONObject(p))
                            } catch (_: Throwable) {
                            }
                        }
                    }
                } catch (_: Throwable) {
                }
                h.postDelayed({ if (!stopped && !answered) sendOffer() }, 300)
                h.removeCallbacks(waitTicker)
                h.post(waitTicker)
            }
            s.on(Socket.EVENT_DISCONNECT) {
                sigState = "已断开"
                if (!stopped) h.post { refreshWaiting("信令断开，正在重连…") }
            }
            s.on(Socket.EVENT_CONNECT_ERROR) { args ->
                sigState = "连接失败"
                if (!stopped) {
                    val em = (args.firstOrNull() as? JSONObject)?.optString("message", "")
                        ?: args.firstOrNull()?.toString() ?: ""
                    h.post { refreshWaiting("信令连接失败：" + em) }
                }
            }
            s.on("room-joined") { args ->
                try {
                    val o = args.firstOrNull() as? JSONObject
                    if (o != null) {
                        val pid = o.optString("peerId", "")
                        if (pid.isNotEmpty()) myPeerId = pid
                        joinPayload = o.toString().take(180)
                    }
                } catch (_: Throwable) {
                }
            }
            s.on("webrtc-answer") { args -> h.post { handleAnswer(args.firstOrNull()) } }
            s.on("webrtc-offer") { args -> h.post { handleRemoteOffer(args.firstOrNull()) } }
            s.on("webrtc-ice-candidate") { args -> h.post { handleRemoteIce(args.firstOrNull()) } }
            s.connect()
        } catch (t: Throwable) {
            Log.e(TAG, "signaling failed", t)
            setStatus("信令启动失败：" + (t.message ?: t.javaClass.simpleName))
        }
    }

    private fun setupPeerIfNeeded(iceServers: JSONArray) {
        if (pc != null) return
        val servers = ArrayList<PeerConnection.IceServer>()
        for (i in 0 until iceServers.length()) {
            val o = iceServers.optJSONObject(i) ?: continue
            val urls = ArrayList<String>()
            val uArr = o.optJSONArray("urls")
            if (uArr != null) {
                for (k in 0 until uArr.length()) uArr.optString(k, "").takeIf { it.isNotEmpty() }?.let { urls.add(it) }
            } else {
                str(o, "urls").takeIf { it.isNotEmpty() && !it.startsWith("[") }?.let { urls.add(it) }
                str(o, "url").takeIf { it.isNotEmpty() }?.let { urls.add(it) }
            }
            if (urls.isEmpty()) continue
            try {
                val b = PeerConnection.IceServer.builder(urls)
                str(o, "username").takeIf { it.isNotEmpty() }?.let { b.setUsername(it) }
                str(o, "credential").takeIf { it.isNotEmpty() }?.let { b.setPassword(it) }
                servers.add(b.createIceServer())
            } catch (t: Throwable) {
                Log.w(TAG, "bad ice server: " + o.toString(), t)
            }
        }
        if (servers.isEmpty()) {
            // 官方返回里没找到 ICE 服务器时的兜底：至少加个公共 STUN，能拿到公网候选
            try {
                servers.add(PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer())
                iceFallback = true
            } catch (_: Throwable) {
            }
        }
        val cfg = PeerConnection.RTCConfiguration(servers)
        cfg.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
        cfg.iceCandidatePoolSize = 10
        cfg.continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_CONTINUALLY

        val p: PeerConnection = ensureFactory().createPeerConnection(cfg, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}
            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                when (state) {
                    PeerConnection.IceConnectionState.CONNECTED, PeerConnection.IceConnectionState.COMPLETED ->
                        setStatus("已连接打印机画面")
                    PeerConnection.IceConnectionState.FAILED -> setStatus("视频连接失败，点「重连」再试")
                    PeerConnection.IceConnectionState.DISCONNECTED -> if (!stopped) setStatus("视频连接中断，正在恢复…")
                    else -> {}
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}
            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {}
            override fun onIceCandidate(candidate: IceCandidate?) {
                if (candidate == null || stopped) return
                try {
                    val c = JSONObject()
                        .put("candidate", candidate.sdp)
                        .put("sdpMid", candidate.sdpMid)
                        .put("sdpMLineIndex", candidate.sdpMLineIndex)
                    val payload = JSONObject()
                        .put("roomId", roomId)
                        .put("targetPeerId", currentTarget())
                        .put("candidate", c)
                    val s = socket
                    if (s == null || !s.connected()) {
                        // 信令还没连上：先把候选缓存起来，连上后补发，避免本地候选全丢
                        synchronized(pendingIce) { if (pendingIce.size < 40) pendingIce.add(payload.toString()) }
                        return
                    }
                    s.emit("webrtc-ice-candidate", payload)
                } catch (_: Throwable) {
                }
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}
            override fun onDataChannel(channel: DataChannel?) {}
            override fun onRenegotiationNeeded() {}

            override fun onTrack(transceiver: RtpTransceiver?) {
                val t = transceiver?.receiver?.track()
                if (t is VideoTrack) {
                    videoTrack = t
                    main.post { if (!stopped) cb?.onVideoTrack(t) }
                    setStatus("已收到打印机画面")
                }
            }
        }) ?: throw IllegalStateException("createPeerConnection 返回空")
        pc = p
        try {
            val init = RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
            p.addTransceiver(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO, init)
        } catch (t: Throwable) {
            Log.w(TAG, "addTransceiver", t)
        }
        val dc = p.createDataChannel("control", DataChannel.Init().also { it.ordered = true })
        this.dc = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}
            override fun onStateChange() {
                dataOpen = dc.state() == DataChannel.State.OPEN
            }

            override fun onMessage(buffer: DataChannel.Buffer?) {
                if (buffer == null) return
                val data: ByteBuffer = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val text = String(bytes, Charsets.UTF_8)
                h.post { handleDcMessage(text) }
            }
        })
        createOffer(p)
    }

    private fun setupPeer(iceServers: JSONArray) {
        setupPeerIfNeeded(iceServers)
    }

    private fun createOffer(p: PeerConnection) {
        val constraints = MediaConstraints()
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "false"))
        constraints.mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", "true"))
        p.createOffer(object : SdpObserver {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null || stopped) return
                p.setLocalDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onSetSuccess() {
                        h.post { if (!stopped && !answered) sendOffer() }
                    }

                    override fun onCreateFailure(p0: String?) {}
                    override fun onSetFailure(p0: String?) {
                        setStatus("本地 SDP 设置失败：" + p0)
                    }
                }, desc)
            }

            override fun onSetSuccess() {}
            override fun onCreateFailure(p0: String?) {
                setStatus("创建 offer 失败：" + p0)
            }

            override fun onSetFailure(p0: String?) {}
        }, constraints)
    }

    private fun currentTarget(): String = lastTargetId

    private fun elapsedSec(): Int = ((SystemClock.elapsedRealtime() - waitStart) / 1000).toInt()

    private fun sendOffer() {
        if (stopped || answered) return
        val p = pc ?: return
        val s = socket ?: return
        if (!s.connected()) return
        val local = p.localDescription ?: return
        try {
            val offer = JSONObject().put("type", "offer").put("sdp", local.description)
            val payload = JSONObject().put("roomId", roomId)
            // 三种发送方式轮着试：目标=SN / 目标=device-SN / 不带目标（广播给房间内对端）
            when (strategyIdx % 3) {
                0 -> {
                    lastTargetId = sn
                    lastTarget = "SN"
                    payload.put("targetPeerId", lastTargetId)
                }
                1 -> {
                    lastTargetId = roomId
                    lastTarget = "房间号"
                    payload.put("targetPeerId", lastTargetId)
                }
                else -> {
                    lastTargetId = ""
                    lastTarget = "广播"
                }
            }
            strategyIdx++
            payload.put("offer", offer)
            s.emit("webrtc-offer", payload)
            offerCount++
            try {
                synchronized(pendingIce) {
                    for (pi in pendingIce) {
                        try {
                            val po = JSONObject(pi)
                            if (lastTargetId.isNotEmpty()) po.put("targetPeerId", lastTargetId) else po.remove("targetPeerId")
                            s.emit("webrtc-ice-candidate", po)
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        } catch (t: Throwable) {
            Log.w(TAG, "emit offer", t)
        }
        h.removeCallbacks(retryOffer)
        h.postDelayed(retryOffer, 4000)
    }

    // 打印机上线慢（官方 App 也要等 20–40 秒）：每 4 秒重发 offer（SN / 房间号 / 广播 轮流试）；
    // 15 秒还没动静就再发一次 start_webrtc 把打印机重新叫醒
    private val retryOffer = Runnable {
        if (stopped || answered) return@Runnable
        val sec = elapsedSec()
        if (sec > MAX_WAIT_SEC) {
            refreshWaiting("等了 " + sec + " 秒打印机还没推流，点「重连」再试，或确认打印机已开机并开启远程控制")
            return@Runnable
        }
        if (!retriggered && sec >= 15) {
            retriggered = true
            retriggerAtSec = sec
            retriggerStart()
        }
        sendOffer()
    }

    private fun retriggerStart() {
        val ids = startCands
        if (ids.isEmpty()) return
        try {
            for (cid in ids) {
                try {
                    val r = CloudApi.startWebRtcRaw(token, cid)
                    val d = r.json?.optJSONObject("data")
                    if (r.httpCode in 200..299 && d != null && d.length() > 0) break
                } catch (_: Exception) {
                }
            }
            Log.i(TAG, "start_webrtc retriggered")
        } catch (_: Throwable) {
        }
    }

    // 信令连上后：每 3 秒刷新等待状态；每 12 秒补一次 join-room
    private val waitTicker = object : Runnable {
        override fun run() {
            if (stopped || answered) return
            val s = socket ?: return
            val sec = elapsedSec()
            if (!s.connected()) {
                h.postDelayed(this, 3000)
                return
            }
            val now = SystemClock.elapsedRealtime()
            if (now - lastJoinAt > 12000) {
                try {
                    s.emit("join-room", JSONObject().put("roomId", roomId))
                    lastJoinAt = now
                } catch (_: Throwable) {
                }
            }
            if (sec > MAX_WAIT_SEC) {
                refreshWaiting("等了 " + sec + " 秒打印机还没推流，点「重连」再试，或确认打印机已开机并开启远程控制")
                return
            }
            refreshWaiting("等待打印机推流…（已等 " + sec + " 秒，官方 App 一般也要 20–40 秒）")
            h.postDelayed(this, 3000)
        }
    }

    private fun statusOf(st: Int): String = when (st) {
        1 -> "账号不存在"
        2 -> "密码错误"
        5 -> "登录过期"
        6 -> "没找到设备（不在线/未开远程控制）"
        10 -> "推送服务不可用"
        else -> "status=$st"
    }

    private fun refreshWaiting(head: String) {
        val sb = StringBuilder(head)
        sb.append("\n开流id:").append(if (startOkId.isEmpty()) "无" else startOkId.takeLast(8))
            .append(" 中继:").append(if (iceFallback) "0+stun" else iceCount.toString())
            .append(" 能力:").append(caps)
        if (respInfo.isNotEmpty()) sb.append(" 返回:").append(respInfo)
        if (devKeys.isNotEmpty()) sb.append("\n设备键:").append(devKeys)
        if (attempts.isNotEmpty()) sb.append("\n开流原始返回:").append(attempts.joinToString(" | "))
        sb.append("\n信令:").append(sigState)
        if (myPeerId.isNotEmpty()) sb.append(" 我:").append(myPeerId)
        sb.append("\n房间:").append(roomId).append(" join:")
            .append(if (lastJoinAt == 0L) "未" else ((SystemClock.elapsedRealtime() - lastJoinAt) / 1000).toString() + "s前")
        sb.append("\noffer:").append(offerCount).append(" 上次目标:").append(lastTarget)
        if (retriggerAtSec > 0) sb.append(" 重开流:").append(retriggerAtSec).append("s")
        sb.append("\n事件:").append(rxEvents)
        if (evCounts.isNotEmpty()) {
            sb.append(" ")
            var k = 0
            for ((n, c) in evCounts) {
                if (k > 0) sb.append(" ")
                sb.append(n).append("×").append(c)
                if (++k >= 4) break
            }
        }
        if (joinPayload.isNotEmpty()) sb.append("\njoined:").append(joinPayload)
        setStatus(sb.toString())
    }

    private fun handleAnswer(arg: Any?) {
        if (stopped) return
        val obj = toJson(arg) ?: return
        val ans = obj.optJSONObject("answer") ?: obj
        val sdp = ans.optString("sdp", "")
        if (sdp.isEmpty()) return
        val p = pc ?: return
        if (p.signalingState() != PeerConnection.SignalingState.HAVE_LOCAL_OFFER) return
        answered = true
        h.removeCallbacks(retryOffer)
        h.removeCallbacks(waitTicker)
        p.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                setStatus("已收到应答，等待视频…")
            }

            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(p0: String?) {
                setStatus("应答处理失败：" + p0)
            }
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }

    private fun handleRemoteIce(arg: Any?) {
        if (stopped) return
        val obj = toJson(arg) ?: return
        val cObj = obj.optJSONObject("candidate")
        val sdp: String
        val mid: String
        val idx: Int
        if (cObj != null) {
            sdp = cObj.optString("candidate", "")
            mid = cObj.optString("sdpMid", "")
            idx = cObj.optInt("sdpMLineIndex", 0)
        } else {
            sdp = obj.optString("candidate", "")
            mid = obj.optString("sdpMid", "")
            idx = obj.optInt("sdpMLineIndex", 0)
        }
        if (sdp.isEmpty()) return
        try {
            pc?.addIceCandidate(IceCandidate(mid, idx, sdp))
        } catch (_: Throwable) {
        }
    }

    // 打印机也可能主动发 offer 过来（官方 App 同样会应答它）
    private fun handleRemoteOffer(arg: Any?) {
        if (stopped || answered) return
        val obj = toJson(arg) ?: return
        val offerObj = obj.optJSONObject("offer") ?: obj
        val sdp = offerObj.optString("sdp", "")
        if (sdp.isEmpty()) return
        val fromPeer = obj.optString("fromPeerId", "")
        gotRemoteOffer = true
        val p = pc ?: return
        val state = p.signalingState()
        if (state == PeerConnection.SignalingState.HAVE_LOCAL_OFFER) {
            // 我们已经发过 offer：先 rollback 再收对端的 offer（Unified Plan 支持）
            try {
                p.setLocalDescription(object : SdpObserver {
                    override fun onCreateSuccess(p0: SessionDescription?) {}
                    override fun onSetSuccess() {
                        applyRemoteOffer(p, sdp, fromPeer)
                    }

                    override fun onCreateFailure(p0: String?) {}
                    override fun onSetFailure(p0: String?) {
                        Log.w(TAG, "rollback failed: $p0")
                    }
                }, SessionDescription(SessionDescription.Type.ROLLBACK, ""))
            } catch (t: Throwable) {
                Log.w(TAG, "rollback", t)
            }
        } else {
            applyRemoteOffer(p, sdp, fromPeer)
        }
    }

    private fun applyRemoteOffer(p: PeerConnection, sdp: String, fromPeer: String) {
        if (stopped) return
        p.setRemoteDescription(object : SdpObserver {
            override fun onCreateSuccess(p0: SessionDescription?) {}
            override fun onSetSuccess() {
                setStatus("收到打印机的应答请求，正在建立视频…")
                val constraints = MediaConstraints()
                p.createAnswer(object : SdpObserver {
                    override fun onCreateSuccess(desc: SessionDescription?) {
                        if (desc == null || stopped) return
                        p.setLocalDescription(object : SdpObserver {
                            override fun onCreateSuccess(p0: SessionDescription?) {}
                            override fun onSetSuccess() {
                                answered = true
                                h.removeCallbacks(retryOffer)
                                h.removeCallbacks(waitTicker)
                                val local = p.localDescription ?: return
                                val s = socket ?: return
                                try {
                                    val payload = JSONObject()
                                        .put("roomId", roomId)
                                        .put("targetPeerId", if (fromPeer.isEmpty()) roomId else fromPeer)
                                        .put("answer", JSONObject().put("type", "answer").put("sdp", local.description))
                                    s.emit("webrtc-answer", payload)
                                    setStatus("已回应打印机，等待视频…")
                                } catch (t: Throwable) {
                                    Log.w(TAG, "emit answer", t)
                                }
                            }

                            override fun onCreateFailure(p0: String?) {}
                            override fun onSetFailure(p0: String?) {
                                setStatus("本地应答设置失败：" + p0)
                            }
                        }, desc)
                    }

                    override fun onSetSuccess() {}
                    override fun onCreateFailure(p0: String?) {
                        setStatus("创建应答失败：" + p0)
                    }

                    override fun onSetFailure(p0: String?) {}
                }, constraints)
            }

            override fun onCreateFailure(p0: String?) {}
            override fun onSetFailure(p0: String?) {
                setStatus("处理打印机请求失败：" + p0)
            }
        }, SessionDescription(SessionDescription.Type.OFFER, sdp))
    }

    private fun handleDcMessage(text: String) {
        try {
            val obj = JSONObject(text)
            if (obj.optString("type", "") != "screenshot-response") return
            val rid = obj.optString("requestId", "")
            val shot = shots[rid] ?: return
            if (shot.done) return
            if (!obj.optBoolean("success", true)) {
                shot.done = true
                shots.remove(rid)
                deliver(null, "打印机截图失败：" + obj.optString("error", "未知原因"))
                return
            }
            val data = obj.optString("data", "")
            val total = obj.optInt("totalChunks", 1).coerceAtLeast(1)
            shot.total = total
            if (total <= 1) {
                shot.done = true
                shots.remove(rid)
                deliver(decodeShot(data), null)
            } else {
                shot.chunks[obj.optInt("chunkIndex", 0)] = data
                if (shot.chunks.size >= total) {
                    shot.done = true
                    shots.remove(rid)
                    val sb = StringBuilder()
                    for (i in 0 until total) sb.append(shot.chunks[i] ?: "")
                    deliver(decodeShot(sb.toString()), null)
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "bad dc message", t)
        }
    }

    private fun decodeShot(b64: String): Bitmap? {
        var s = b64.trim()
        val comma = s.indexOf(",")
        if (s.startsWith("data:") && comma > 0) s = s.substring(comma + 1)
        return try {
            val bytes = Base64.decode(s, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Throwable) {
            null
        }
    }

    /** 通过数据通道向打印机要一张截图（回调在主线程） */
    fun requestScreenshot() {
        h.post {
            if (stopped) {
                deliver(null, "连接已关闭")
                return@post
            }
            val ch = dc
            if (ch == null || !dataOpen) {
                deliver(null, "实时画面还没连上，稍等几秒再点截图")
                return@post
            }
            val rid = "screenshot-" + System.currentTimeMillis() + "-" + (++shotSeq)
            val shot = Shot()
            shots[rid] = shot
            try {
                val req = JSONObject()
                    .put("type", "screenshot-request")
                    .put("requestId", rid)
                    .put("timestamp", System.currentTimeMillis() / 1000.0)
                val bytes = req.toString().toByteArray(Charsets.UTF_8)
                val ok = ch.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
                if (!ok) {
                    shots.remove(rid)
                    deliver(null, "截图请求发送失败")
                    return@post
                }
            } catch (t: Throwable) {
                shots.remove(rid)
                deliver(null, "截图请求发送失败：" + (t.message ?: "错误"))
                return@post
            }
            h.postDelayed({
                val s = shots.remove(rid)
                if (s != null && !s.done) {
                    s.done = true
                    deliver(null, "截图超时（15 秒），打印机没有回应")
                }
            }, 15000)
        }
    }

    private fun deliver(bmp: Bitmap?, err: String?) {
        main.post { cb?.onScreenshot(bmp, err) }
    }

    private fun setStatus(s: String) {
        main.post { if (!stopped) cb?.onStatus(s) }
    }

    fun stop() {
        stopped = true
        cb = null
        try {
            socket?.let { s ->
                try {
                    s.off()
                    s.disconnect()
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
        socket = null
        try {
            h.removeCallbacksAndMessages(null)
            h.post { cleanup() }
            thread.quitSafely()
        } catch (_: Throwable) {
        }
    }

    private fun cleanup() {
        try {
            dc?.unregisterObserver()
            dc?.close()
            dc?.dispose()
        } catch (_: Throwable) {
        }
        dc = null
        try {
            pc?.dispose()
        } catch (_: Throwable) {
        }
        pc = null
        videoTrack = null
        dataOpen = false
        for (s in shots.values) s.done = true
        shots.clear()
    }

    private fun toJson(arg: Any?): JSONObject? = when (arg) {
        null -> null
        is JSONObject -> arg
        is String -> try {
            JSONObject(arg)
        } catch (_: Throwable) {
            null
        }

        else -> null
    }

    private fun str(o: JSONObject, key: String): String {
        val v = o.opt(key)
        if (v == null || v == JSONObject.NULL) return ""
        return v.toString()
    }

    companion object {
        private const val TAG = "CloudLive"
        private const val SIGNAL_URL = "wss://device.phrozen3d.com/webrtc"
        private const val MAX_WAIT_SEC = 180

        @Volatile private var factory: PeerConnectionFactory? = null
        @Volatile private var factoryEgl: EglBase? = null
    }
}