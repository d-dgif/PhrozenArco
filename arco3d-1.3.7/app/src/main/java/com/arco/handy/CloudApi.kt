package com.arco.handy

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Phrozen 官方云（PhrozenGO）的最小客户端。
 * 只做：登录 / 拉设备列表 / 扫码绑定 / 暂停 / 继续 / 停止。
 * 接口来自对 PhrozenGO 2.6.0 APK 的静态分析，属于未公开接口，随时可能变动。
 */
object CloudApi {
    const val BASE = "https://device.phrozen3d.com"

    class ApiException(val httpCode: Int, val bizStatus: Int, message: String) : Exception(message)

    fun login(email: String, password: String): String {
        val body = JSONObject()
        body.put("email", email)
        body.put("password", password)
        val obj = call("POST", "/mobile/login", null, body)
        val token = obj.optString("access_token", "")
        if (token.isEmpty()) throw ApiException(200, -999, "登录成功但没拿到 token")
        return token
    }

    /** 注册前发邮箱验证码：POST /mobile/getVerifyCode {"email"}（官方 App 注册页同款接口） */
    fun getVerifyCode(email: String): JSONObject {
        val body = JSONObject().put("email", email)
        return callNoAuth("/mobile/getVerifyCode", body)
    }

    /**
     * 注册 PhrozenGO 账号：POST /mobile/regist {"userName","email","password","verifyCode"}。
     * 成功返回 status=0；status=3 验证码错误、status=4 邮箱已注册等与登录接口同一套状态码。
     */
    fun register(userName: String, email: String, password: String, verifyCode: String): JSONObject {
        val body = JSONObject()
            .put("userName", userName)
            .put("email", email)
            .put("password", password)
            .put("verifyCode", verifyCode)
        return callNoAuth("/mobile/regist", body)
    }

    /** 不用 token 的 POST（登录 / 注册 / 发验证码）：2xx 且 status==0 才算成功，其余按 status 或校验信息报错 */
    private fun callNoAuth(path: String, body: JSONObject): JSONObject {
        val (code, text) = callRaw("POST", path, null, body)
        val obj: JSONObject? = try {
            JSONObject(text)
        } catch (e: Exception) {
            null
        }
        if (obj == null) {
            if (code == 429) throw ApiException(code, 429, "请求太频繁，请稍后再试")
            if (code == 404) throw ApiException(code, 404, "官方接口不存在（可能已调整）")
            throw ApiException(code, -1, "服务器返回异常（HTTP $code）")
        }
        val st = obj.optInt("status", -1)
        if (code in 200..299 && st == 0) return obj
        if (st > 0) throw ApiException(code, st, statusText(st))
        // NestJS 参数校验错误：{"message":["email must be an email"],"error":"Bad Request","statusCode":400}
        val arr = obj.optJSONArray("message")
        val msg = arr?.optString(0, "")?.takeIf { it.isNotEmpty() } ?: obj.optString("message", "")
        if (msg.isNotEmpty()) throw ApiException(code, -1, validationText(msg))
        if (code == 429) throw ApiException(code, 429, "请求太频繁，请稍后再试")
        throw ApiException(code, st, "操作失败（HTTP $code）")
    }

    private fun validationText(msg: String): String {
        val m = msg.lowercase()
        return when {
            m.contains("email") -> "邮箱格式不对"
            m.contains("password") -> "密码需为 8-16 位"
            m.contains("verifycode") || m.contains("verify_code") -> "请填写邮箱验证码"
            m.contains("username") || m.contains("user_name") -> "请填写用户名"
            m.contains("code") && m.contains("verif") -> "验证码不正确或已过期"
            else -> "提交的信息有误：" + msg
        }
    }

    /** 返回云端的设备数组，每个元素含 id / sn / name / state / currentLayer / totalLayer / ... */
    fun devices(token: String): List<JSONObject> {
        val obj = call("GET", "/mobile/devices?offset=0&count=50", token, null)
        val arr: JSONArray = obj.optJSONArray("devices") ?: return emptyList()
        val out = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) {
            val d = arr.optJSONObject(i) ?: continue
            out.add(d)
        }
        return out
    }

    /** 绑定：请求体就是打印机屏幕二维码里的 JSON 原文 */
    fun bind(token: String, payload: JSONObject): JSONObject =
        call("POST", "/mobile/bindDevices", token, payload)

    /** action = pause / resume / stop；路径里用的是设备的 id（不是 sn） */
    fun control(token: String, deviceId: String, action: String): JSONObject =
        call("POST", "/mobile/devices/" + deviceId + "/" + action, token, null)

    /**
     * 官方云控制指令：path 是 /mobile/devices/{id}/ 后面的部分，例如
     *   control/toolhead/move（{axis,offset,speed,sequence}）、control/toolhead/home（{axisArray,sequence}）、
     *   control/extruder/temperature（{temperature,sequence}）、control/heater_bed/temperature、
     *   control/part_fan/speed（{speed:0-100,sequence}）、control/case_light（{enable,sequence}）、
     *   control/speed（{speed:50-120,sequence}）、control/toolhead/stop（{sequence}）。
     * 接口来自对官方 App JS bundle 的静态分析 + 实测（各字段的含义均用 fdmStatus 回读验证过）。
     */
    fun cloudCmd(token: String, deviceId: String, path: String, body: JSONObject): JSONObject =
        call("POST", "/mobile/devices/" + deviceId + "/" + path, token, body)

    /** start_webrtc 的原始返回：HTTP 状态码 + 原始文本 + 解析后的 JSON（可能为空） */
    class RawResp(val httpCode: Int, val text: String, val json: JSONObject?)

    /**
     * 让官方云为这台设备开启 WebRTC 推流（实时画面 / 截图都走这条连接）。
     * 返回完整 root JSON，里面 data.config.iceServers 是 TURN/STUN 凭据；data.status != 0 表示机器拒绝开流。
     * 注意：data 可能是空对象，这里不做默认成功，交给调用方按原始响应判断。
     */
    fun startWebRtcRaw(token: String, deviceId: String): RawResp {
        val (code, text) = callRaw("POST", "/mobile/devices/" + deviceId + "/start_webrtc", token, JSONObject())
        val obj: JSONObject? = try {
            JSONObject(text)
        } catch (e: Exception) {
            null
        }
        return RawResp(code, text, obj)
    }

    /**
     * 让官方云为这台设备开启 TUTK/Kalay 直播（实时画面的真正通道）。
     * 返回 201 {"status":0} 表示服务端已受理；真正的 udid/pinCode 会通过 /mobile 命名空间的
     * Socket.IO 事件 {type:"live", udid, pinCode, sn, resolutionWidth, resolutionHeight} 推送过来。
     */
    fun startLiveRaw(token: String, deviceId: String, region: String = "cn"): RawResp {
        val body = JSONObject().put("region", if (region == "cn") "cn" else "")
        val (code, text) = callRaw("POST", "/mobile/devices/" + deviceId + "/live", token, body)
        val obj: JSONObject? = try {
            JSONObject(text)
        } catch (e: Exception) {
            null
        }
        return RawResp(code, text, obj)
    }

    /** 官方 App 断开直播时会调 POST /mobile/devices/{id}/stoplive 释放会话 */
    fun stopLiveRaw(token: String, deviceId: String): RawResp {
        val (code, text) = callRaw("POST", "/mobile/devices/" + deviceId + "/stoplive", token, JSONObject())
        val obj: JSONObject? = try {
            JSONObject(text)
        } catch (e: Exception) {
            null
        }
        return RawResp(code, text, obj)
    }

    private fun call(method: String, path: String, token: String?, body: JSONObject?): JSONObject {
        val (code, text) = callRaw(method, path, token, body)
        if (code == 401 || code == 403) throw ApiException(code, 5, "登录已过期，请重新登录")
        val obj: JSONObject = try {
            JSONObject(text)
        } catch (e: Exception) {
            if (code == 429) throw ApiException(code, 429, "请求太频繁，请稍后再试")
            throw ApiException(code, -1, "服务器返回异常（HTTP $code）")
        }
        val st = obj.optInt("status", 0)
        if (st != 0) throw ApiException(code, st, statusText(st))
        return obj
    }

    private fun callRaw(method: String, path: String, token: String?, body: JSONObject?): Pair<Int, String> {
        var code = -1
        val text: String
        try {
            val conn = URL(BASE + path).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 10000
            conn.readTimeout = 15000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "ARCO3D-Cloud/1.0")
            conn.setRequestProperty("Origin", "https://device.phrozen3d.com")
            conn.setRequestProperty("Referer", "https://device.phrozen3d.com/")
            if (!token.isNullOrEmpty()) conn.setRequestProperty("Authorization", "Bearer " + token)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                BufferedOutputStream(conn.outputStream).use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            conn.disconnect()
        } catch (e: Exception) {
            throw ApiException(-1, -1, "网络错误：" + (e.message ?: e.javaClass.simpleName))
        }
        return Pair(code, text)
    }

    private fun statusText(st: Int): String = when (st) {
        1 -> "账号不存在或邮箱未验证"
        2 -> "密码错误"
        3 -> "验证码错误"
        4 -> "邮箱已注册"
        5 -> "登录已过期，请重新登录"
        6 -> "没找到设备：确认打印机已开机、联网，并在屏幕上开启了远程控制"
        7 -> "这台打印机已绑定其他账号（先去官方 App 解绑）"
        8 -> "该登录方式已绑定其他账号"
        9 -> "当前账号已绑定这台打印机"
        10 -> "推送服务不可用"
        -999 -> "未知错误"
        -1 -> "网络异常"
        else -> "操作失败（status=$st）"
    }
}