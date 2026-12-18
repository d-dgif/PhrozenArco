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
    /** 主程序里这台机器的两条线路：first = 当前该用的地址，second = 备选（当前用内网就给外网） */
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
            val wan = o.optString("host", "")
            val lan = o.optString("lan", "")
            if (lan.isBlank() || !sp.getBoolean("lanFirst", true)) return Pair(wan, lan)
            val active = sp.getString("activeBase", "") ?: ""
            return if (active == lan) Pair(lan, wan) else Pair(wan, lan)
        }
        return Pair("", "")
    }

    fun printerUrl(context: Context): String = urls(context).first

    fun printerAlt(context: Context): String = urls(context).second
}
