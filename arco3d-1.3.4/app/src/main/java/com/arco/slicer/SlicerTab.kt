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
    fun printerUrl(context: Context): String {
        runCatching {
            val sp = context.getSharedPreferences("arco", Context.MODE_PRIVATE)
            val arr = org.json.JSONArray(sp.getString("printers", "[]"))
            if (arr.length() == 0) return ""
            val i = sp.getInt("idx", 0).coerceIn(0, arr.length() - 1)
            val h = arr.getJSONObject(i).optString("host", "")
            if (h.isNotBlank()) return h
            for (k in 0 until arr.length()) {
                val x = arr.getJSONObject(k).optString("host", "")
                if (x.isNotBlank()) return x
            }
        }
        return ""
    }
}
