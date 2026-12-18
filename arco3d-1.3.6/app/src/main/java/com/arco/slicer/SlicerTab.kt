package com.arco.slicer

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView

/** 把切片器嵌进 ARCO3D 主界面的「切片」页签（同一个 Activity 里跑 Compose） */
object SlicerTab {
    @JvmStatic
    fun create(context: Context): View {
        val cv = ComposeView(context)
        cv.setContent {
            MaterialTheme {
                Surface(color = Bg, modifier = Modifier.fillMaxSize()) { ArcoApp() }
            }
        }
        return cv
    }
}

/** 复用 ARCO3D 主程序里已经配好的打印机地址，切片这边不用再填一遍 */
object ArcoPrefs {
    /** 主程序里这台机器的两条线路，顺序固定：first = 外网地址，second = 内网地址（可能为空） */
    fun urls(context: Context): Pair<String, String> {
        runCatching {
            val sp = context.getSharedPreferences("arco", Context.MODE_PRIVATE)
            val arr = org.json.JSONArray(sp.getString("printers", "[]"))
            if (arr.length() == 0) return Pair("", "")
            val i = sp.getInt("idx", 0).coerceIn(0, arr.length() - 1)
            var o = arr.getJSONObject(i)
            if (o.optString("host", "").isBlank()) {
                for (k in 0 until arr.length()) {
                    val x = arr.getJSONObject(k)
                    if (x.optString("host", "").isNotBlank()) { o = x; break }
                }
            }
            return Pair(o.optString("host", ""), o.optString("lan", ""))
        }
        return Pair("", "")
    }

    /** 主程序开了「优先内网」且当前生效的确实是内网地址时，切片这边也先试内网 */
    fun preferLan(context: Context): Boolean {
        runCatching {
            val sp = context.getSharedPreferences("arco", Context.MODE_PRIVATE)
            if (!sp.getBoolean("lanFirst", true)) return false
            val active = sp.getString("activeBase", "") ?: ""
            val lan = urls(context).second
            if (lan.isBlank()) return false
            return active.isBlank() || active == lan
        }
        return false
    }

    fun printerUrl(context: Context): String = urls(context).first

    fun printerAlt(context: Context): String = urls(context).second
}
