package com.arco.slicer

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * 界面配色方案。
 * bed / grid 单独给值，就是为让床面和模型（橙红色系）拉开对比，不再糊成一片。
 */
data class Scheme(
    val id: String,
    val name: String,
    val bg: Long,
    val panel: Long,
    val panel2: Long,
    val line: Long,
    val text: Long,
    val muted: Long,
    val accent: Long,
    val bed: Long,
    val grid: Long,
    val gridMajor: Long
)

object Themes {

    val all = listOf(
        Scheme(
            id = "night", name = "暗夜橙",
            bg = 0xFF0D1014, panel = 0xFF161B22, panel2 = 0xFF1D232C, line = 0xFF272E38,
            text = 0xFFE8EDF3, muted = 0xFF8B97A6, accent = 0xFFFF6B35,
            bed = 0xFF39424E, grid = 0xFF4C5765, gridMajor = 0xFF64707F
        ),
        Scheme(
            id = "graphite", name = "石墨灰",
            bg = 0xFF121212, panel = 0xFF1C1C1E, panel2 = 0xFF262628, line = 0xFF333336,
            text = 0xFFF2F2F5, muted = 0xFF9A9AA2, accent = 0xFF3DDC97,
            bed = 0xFF3A3A3D, grid = 0xFF4E4E52, gridMajor = 0xFF6B6B71
        ),
        Scheme(
            id = "ocean", name = "深海蓝",
            bg = 0xFF08131F, panel = 0xFF102232, panel2 = 0xFF17303F, line = 0xFF23414F,
            text = 0xFFE6F1F8, muted = 0xFF87A2B4, accent = 0xFF31C6F7,
            bed = 0xFF244B60, grid = 0xFF2E6076, gridMajor = 0xFF3F7C93
        ),
        Scheme(
            id = "daylight", name = "白昼",
            bg = 0xFFF2F4F8, panel = 0xFFFFFFFF, panel2 = 0xFFE9EDF3, line = 0xFFCED6E0,
            text = 0xFF16202B, muted = 0xFF66717E, accent = 0xFFFF6B35,
            bed = 0xFFDDE4EC, grid = 0xFFC6D0DC, gridMajor = 0xFFA9B6C5
        )
    )

    var current by mutableStateOf(all[0])
        private set

    fun load(ctx: Context) {
        val id = prefs(ctx).getString("theme", "night")
        current = all.firstOrNull { it.id == id } ?: all[0]
    }

    /** 返回 true 表示配色真的变了，需要重绘 3D 画布 */
    fun select(ctx: Context, s: Scheme): Boolean {
        if (s.id == current.id) return false
        current = s
        prefs(ctx).edit().putString("theme", s.id).apply()
        return true
    }

    private var cached: SharedPreferences? = null
    private fun prefs(ctx: Context): SharedPreferences =
        cached ?: ctx.applicationContext.getSharedPreferences("arco", Context.MODE_PRIVATE).also { cached = it }
}

internal val Bg: Color get() = Color(Themes.current.bg)
internal val Panel: Color get() = Color(Themes.current.panel)
internal val Panel2: Color get() = Color(Themes.current.panel2)
internal val Line: Color get() = Color(Themes.current.line)
internal val TextMain: Color get() = Color(Themes.current.text)
internal val Muted: Color get() = Color(Themes.current.muted)
internal val Accent: Color get() = Color(Themes.current.accent)

/** 是否浅色主题 */
internal val BgIsLight: Boolean get() = ((Themes.current.bg shr 16) and 0xFF) > 0xA0

/** 画布底色（比页面底色再深/浅一点，让床面和模型都看得清） */
internal val CanvasBg: Color
    get() = if (BgIsLight) Color(0xFFE7ECF3) else Color(Themes.current.bg)

/** 浮层小标签底色，跟随主题 */
internal val ChipBg: Color
    get() = if (BgIsLight) Color(0xF2FFFFFF) else Color(0xCC14181F)

/** 浮层文字（浅色主题用深字） */
internal val ChipText: Color
    get() = if (BgIsLight) Color(0xFF48525F) else Themes.current.muted.let { Color(it) }

/** 浮层面板底色 */
internal val OverlayBg: Color
    get() = if (BgIsLight) Color(0xF7FFFFFF) else Color(0xE614181F)
