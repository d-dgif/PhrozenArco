package com.arco.slicer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 一个可切换的耗材档：喷嘴/热床温度、风扇、流量、体积速度等 */
data class Filament(
    val id: String,
    val name: String,
    val zh: String,
    val values: Map<String, JSONArray>
) {
    val title: String get() = zh
}

object Filaments {

    @Volatile
    private var cache: List<Filament>? = null

    fun load(context: Context): List<Filament> {
        cache?.let { return it }
        val list = try {
            val text = context.assets.open("filaments.json").bufferedReader().use { it.readText() }
            val arr = JSONArray(text)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val v = o.optJSONObject("values") ?: JSONObject()
                val map = LinkedHashMap<String, JSONArray>()
                v.keys().forEach { k ->
                    v.optJSONArray(k)?.let { a -> map[k] = a }
                }
                Filament(
                    id = o.optString("id"),
                    name = o.optString("name"),
                    zh = o.optString("zh", o.optString("name")),
                    values = map
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
        cache = list
        return list
    }
}
