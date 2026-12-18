package com.arco.slicer

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** 一条可调的工艺/机器/耗材参数 */
data class ParamItem(
    val key: String,
    val group: String,
    val type: String,
    val def: String,
    val label: String,
    val options: List<String>,
    val optionLabels: List<String> = emptyList(),
    val page: String = ""
) {
    val title: String get() = label.ifBlank { key }

    /** 枚举值 → 中文显示名 */
    fun displayOf(value: String): String {
        if (type != "enum") return value
        val i = options.indexOf(value)
        return if (i >= 0 && i < optionLabels.size) optionLabels[i] else value
    }
}

object Params {

    /** 标签页顺序与 Orca 一致：质量 / 强度 / 速度 / 支撑 / 多材料 / 其他 / 机器 / 耗材 */
    var groups: List<Pair<String, String>> = listOf(
        "quality" to "质量", "strength" to "强度", "speed" to "速度", "support" to "支撑",
        "multi" to "多材料", "others" to "其他", "printer" to "机器", "filament" to "耗材"
    )
        private set

    @Volatile
    private var cache: List<ParamItem>? = null

    fun all(context: Context): List<ParamItem> {
        cache?.let { return it }
        val list = try {
            val text = context.assets.open("params.json").bufferedReader().use { it.readText() }
            val root = JSONObject(text)
            val gs = ArrayList<Pair<String, String>>()
            root.optJSONArray("groups")?.let { a ->
                for (j in 0 until a.length()) {
                    val g = a.getJSONObject(j)
                    gs.add(g.optString("id") to g.optString("name"))
                }
            }
            if (gs.isNotEmpty()) groups = gs
            val arr = root.getJSONArray("items")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val opts = ArrayList<String>()
                o.optJSONArray("o")?.let { a -> for (j in 0 until a.length()) opts.add(a.getString(j)) }
                val optLabs = ArrayList<String>()
                o.optJSONArray("ol")?.let { a -> for (j in 0 until a.length()) optLabs.add(a.getString(j)) }
                ParamItem(
                    key = o.getString("k"),
                    group = o.optString("g", "others"),
                    type = o.optString("t", "str"),
                    def = o.optString("d", ""),
                    label = o.optString("l", ""),
                    options = opts,
                    optionLabels = optLabs,
                    page = o.optString("pg", "")
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
        cache = list
        return list
    }

    /** 内核里是数组形式的参数键（温度、偏移、可打印区域等），编辑时要按数组回填 */
    @Volatile
    private var listKeyCache: Set<String>? = null

    fun listKeys(context: Context): Set<String> {
        listKeyCache?.let { return it }
        val set = all(context).filter { it.type == "list" }.map { it.key }.toSet()
        listKeyCache = set
        return set
    }

    /** 把 ['0'] / ["#FF4D4F"] 这类默认值显示成 0 / #FF4D4F */
    fun prettyList(def: String): String =
        def.trim().removePrefix("[").removeSuffix("]")
            .replace("'", "").replace("\"", "")
            .split(",").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(",")

    private fun key(presetId: String) = "params::$presetId"

    fun loadOverrides(prefs: SharedPreferences, presetId: String): Map<String, String> {
        val raw = prefs.getString(key(presetId), null) ?: return emptyMap()
        return try {
            val o = JSONObject(raw)
            val map = LinkedHashMap<String, String>()
            o.keys().forEach { k -> map[k] = o.optString(k, "") }
            map
        } catch (e: Exception) {
            emptyMap()
        }
    }

    fun saveOverrides(prefs: SharedPreferences, presetId: String, map: Map<String, String>) {
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString(key(presetId), o.toString()).apply()
    }
}
