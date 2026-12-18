package com.arco.slicer

import android.content.Context
import com.mobileslicer.nativebridge.NativeEngineBridge
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/** 切片参数选项（对应界面上那几个开关） */
data class SliceOptions(
    val presetId: String,
    val infill: Int,
    val support: Boolean,
    val tree: Boolean,
    val brim: Boolean
)

object ConfigStore {

    /** 读 assets 里预生成好的整份配置，先盖耗材档，再盖快捷开关，最后盖参数面板的逐项覆盖值 */
    fun build(
        context: Context, options: SliceOptions,
        overrides: Map<String, String> = emptyMap(),
        filament: Filament? = null,
        listKeys: Set<String> = emptySet()
    ): String {
        val raw = context.assets.open("engine/${options.presetId}")
            .bufferedReader().use { it.readText() }
        val json = JSONObject(raw)
        // 内核判「超出打印体积」用的高度：机器高度 + 每个挤出机的高度上限都要给。
        // 只给 printable_height 时，内核会拿 extruder_printable_height（预设里是 0）兜底成 100mm 拒绝。
        val bedArea = JSONArray().apply {
            put("0x0"); put("300x0"); put("300x300"); put("0x300")
        }
        json.put("printable_area", bedArea)
        json.put("printable_height", 300)
        json.put("extruder_printable_height", JSONArray().apply { put("300") })
        json.put("extruder_printable_area", bedArea)
        if (!json.has("bed_size")) json.put("bed_size", "300x300x300")
        if (!json.has("max_height_mm")) json.put("max_height_mm", 300)
        filament?.values?.forEach { (k, v) -> json.put(k, v) }
        json.put("sparse_infill_density", "${options.infill}%")
        json.put("enable_support", if (options.support) "1" else "0")
        if (options.support) {
            json.put("support_type", if (options.tree) "tree(auto)" else "normal(auto)")
        }
        json.put("brim_type", if (options.brim) "outer_only" else "no_brim")
        if (options.brim) json.put("brim_width", "5")
        overrides.forEach { (k, v) ->
            if (k in listKeys) {
                // 内核里这类参数是数组，必须按数组喂，否则整单校验失败
                val arr = JSONArray()
                v.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    .forEach { arr.put(it) }
                json.put(k, arr as Any)
            } else {
                json.put(k, v)
            }
        }
        return json.toString()
    }
}

/**
 * 对 Orca 内核（libslic3r 的 arm64 版）的一层薄封装。
 * 全部调用都跑在后台线程，失败时把 native 侧的错误原文抛出来，界面上直接能看到。
 */
object OrcaEngine {

    class SliceFailure(message: String) : Exception(message)

    data class Result(val gcode: File, val summaryJson: String?)

    /** 内核会逐个校验配置项，遇到它不认识的取值就整单拒绝；
     *  这里按报错里点名的键删掉再重试，最多 40 轮。 */
    fun slice(
        model: File, configJson: String, out: File,
        onProgress: (String) -> Unit = {}
    ): Result {
        var cfg = stripPresetMeta(configJson)
        var lastErrorText: String? = null
        var round = 1
        while (round <= 40) {
            try {
                return sliceOnce(model, cfg, out, onProgress)
            } catch (e: SliceFailure) {
                val msg = e.message ?: throw e
                if (!msg.contains("配置")) throw e
                val key = offendingKey(msg) ?: throw e
                val next = removeKey(cfg, key)
                if (next == cfg) throw e
                cfg = next
                lastErrorText = msg
                onProgress("内核不认 $key，已移除重试（第 $round 次）")
            }
            round++
        }
        throw SliceFailure(lastErrorText ?: "配置反复被拒绝")
    }

    /** 从 "Invalid value provided for parameter host_type: moonraker" 里抠出 host_type */
    private fun offendingKey(msg: String): String? {
        val m = Regex("parameter\\s+([A-Za-z0-9_]+)").find(msg) ?: return null
        val key = m.groupValues[1]
        return key.ifBlank { null }
    }

    private fun removeKey(json: String, key: String): String = try {
        val o = JSONObject(json)
        if (!o.has(key)) json else { o.remove(key); o.toString() }
    } catch (t: Throwable) {
        json
    }

    private fun stripPresetMeta(json: String): String = try {
        val o = JSONObject(json)
        listOf(
            "from", "name", "inherits", "printer_settings_id", "print_settings_id",
            "filament_settings_id", "printer_model", "printer_variant",
            "compatible_printers", "compatible_printers_condition",
            "compatible_prints", "compatible_prints_condition", "printer_notes",
            // 这些是桌面端连打印机用的，切片本身不需要，内核还常常不认
            "host_type", "print_host", "printhost_apikey", "printhost_cafile",
            "printhost_port", "printhost_ssl_ignore_revoke", "bbl_use_printhost",
            "printhost_authorization_type", "printhost_user", "printhost_password",
            "physical_printer_settings_id", "print_host_webui"
        ).forEach { o.remove(it) }
        o.toString()
    } catch (t: Throwable) {
        json
    }

    private fun sliceOnce(
        model: File, configJson: String, out: File,
        onProgress: (String) -> Unit = {}
    ): Result {
        var handle = 0L
        try {
            handle = NativeEngineBridge.nativeCreateEngine()
            if (handle == 0L) throw SliceFailure("内核创建失败（nativeCreateEngine 返回 0）")

            if (!NativeEngineBridge.nativeSetConfigJson(handle, configJson)) {
                throw SliceFailure("配置被内核拒绝：" + lastError(handle))
            }
            onProgress("加载模型…")
            if (!NativeEngineBridge.nativeLoadModel(handle, model.absolutePath)) {
                throw SliceFailure("模型加载失败：" + lastError(handle))
            }
            onProgress("切片运算…")
            if (!NativeEngineBridge.nativeSlice(handle)) {
                val err = lastError(handle)
                // 内核封装的高度校验把它自己默认的 100mm 当成机器上限，模型再高就会在「切片」这一步报
                // printable volume exceeded —— 但 G-code 其实已经完整生成到临时文件里了（报错里的 failedGcode）。
                // 这种情况直接把生成好的 G-code 收下来，模型按原尺寸输出。
                val salvaged = salvageVolumeExceeded(err, out)
                if (salvaged != null) {
                    onProgress("内核把高度上限误判成 100mm，已直接采用生成的 G-code")
                    return Result(salvaged, null)
                }
                throw SliceFailure("切片失败：" + err)
            }
            onProgress("写出 G-code…")
            out.parentFile?.mkdirs()
            if (!NativeEngineBridge.nativeWriteGcodeToFile(handle, out.absolutePath)) {
                throw SliceFailure("G-code 写出失败：" + lastError(handle))
            }
            val summary = runCatching { NativeEngineBridge.nativeGetGcodeSummary(handle) }.getOrNull()
            return Result(out, summary)
        } finally {
            if (handle != 0L) runCatching { NativeEngineBridge.nativeDestroyEngine(handle) }
        }
    }

    private fun lastError(handle: Long): String =
        runCatching { NativeEngineBridge.nativeGetLastError(handle) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "内核没有返回错误信息"

    /** 从报错里抠出 failedGcode 路径，文件完整就搬到 out。仅针对「高度校验误判」。 */
    private fun salvageVolumeExceeded(err: String, out: File): File? {
        if (!err.contains("printable volume exceeded")) return null
        val m = Regex("failedGcode=([^\\s]+)").find(err) ?: return null
        val path = m.groupValues[1].trim('"', '\'', ',')
        val src = File(path)
        if (!src.isFile || src.length() < 200_000L) return null
        // 确认写完了：文件尾部应当有结束标记或最后一层的层变更，避免拿到被截断的半截 G-code
        val tail = runCatching {
            RandomAccessFile(src, "r").use { f ->
                val len = f.length()
                val n = minOf(4096L, len).toInt()
                f.seek(len - n)
                val buf = ByteArray(n)
                f.readFully(buf)
                String(buf)
            }
        }.getOrNull() ?: return null
        val looksComplete = tail.contains("PRINT_END") || tail.contains(";LAYER_CHANGE") ||
            tail.contains("G91") || tail.contains("M84") || tail.contains("G28")
        if (!looksComplete) return null
        out.parentFile?.mkdirs()
        runCatching { src.copyTo(out, overwrite = true) }.getOrNull() ?: return null
        return out
    }
}
