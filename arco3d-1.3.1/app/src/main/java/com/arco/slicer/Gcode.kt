package com.arco.slicer

import android.graphics.Color
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 一层的线段集合。坐标按 0.01mm 压成 short 存（12 字节/段），
 * 满盘几百万段也不会把内存吃爆；用 coord() 取回 mm。
 */
class GcodeLayer(val z: Float) {
    var coords = ShortArray(6144)
    var count = 0
    var types = ByteArray(1024)

    fun add(x1: Float, y1: Float, z1: Float, x2: Float, y2: Float, z2: Float, type: Int) {
        if ((count + 1) * 6 > coords.size) coords = coords.copyOf(coords.size * 2)
        if (count + 1 > types.size) types = types.copyOf(types.size * 2)
        val o = count * 6
        coords[o] = q(x1); coords[o + 1] = q(y1); coords[o + 2] = q(z1)
        coords[o + 3] = q(x2); coords[o + 4] = q(y2); coords[o + 5] = q(z2)
        types[count] = type.toByte()
        count++
    }

    /** 第 i 段的第 k 个坐标（k=0..5），单位 mm */
    fun coord(i: Int, k: Int): Float = coords[i * 6 + k] * 0.01f

    fun type(i: Int): Int = types[i].toInt()

    private fun q(v: Float): Short = (v * 100f).toInt().toShort()
}

class GcodeModel(
    val layers: List<GcodeLayer>,
    val segments: Int,
    val extrudeMm: Float,
    val maxZ: Float,
    /** 按 F 值累加的估计打印时间（秒），不含加减速优化 */
    val timeSec: Double = 0.0,
    /** 路径太多、只解析了前面一部分时为 true */
    val truncated: Boolean = false,
    /** 稀疏填充被抽稀了几分之一（1 = 没抽） */
    val infillSparsity: Int = 1
) {
    /** 耗材重量（克）：extrudeMm 是挤出丝长度，density g/cm³，diameter mm */
    fun grams(density: Double = 1.24, diameter: Double = 1.75): Double {
        if (extrudeMm <= 0f) return 0.0
        val area = Math.PI * diameter * diameter / 4.0
        return area * extrudeMm * density / 1000.0
    }
}

object GcodeParser {

    /** 硬上限：再大就真的不解析了（防内存炸） */
    /** 段数预算：按可用堆算，满盘也能整份读进来，不再硬性截断 */
    private fun budgetSegments(): Int {
        val heap = Runtime.getRuntime().maxMemory()
        // 每段约 13 字节（6 个 short + 1 个 byte），只用堆的 22%
        val b = (heap * 0.22 / 13.0).toInt()
        return b.coerceIn(3_000_000, 12_000_000)
    }

    /** 软上限：超过之后只抽稀「稀疏填充」，外墙 / 内墙 / 顶底 / 支撑一律全保留 */
    

    private fun typeOf(line: String): Int = when {
        line.contains("Outer wall", true) || line.contains("External perimeter", true) -> 0
        line.contains("Inner wall", true) || line.contains("Perimeter", true) -> 1
        line.contains("Sparse infill", true) -> 2
        line.contains("Internal infill", true) -> 2
        line.contains("Gap fill", true) -> 1
        line.contains("Top surface", true) -> 3
        line.contains("Bottom surface", true) -> 3
        line.contains("Solid infill", true) -> 3
        line.contains("Bridge", true) -> 3
        line.contains("Support", true) -> 4
        line.contains("Travel", true) -> 5
        line.contains("Skirt", true) -> 1
        line.contains("Brim", true) -> 1
        line.contains("Prime", true) -> 1
        else -> 2
    }

    /**
     * 解析 Orca/Klipper 的 G-code。
     * 关键点：这台机器的配置用相对挤出（M83），必须按 M82/M83 切换 E 的判定方式；
     * 层只用 ;LAYER_CHANGE 划分（没有标记才退回按 Z 递增），Z 抬升/回抽不会额外分层。
     */
    fun parse(file: File, onProgress: (Float) -> Unit = {}): GcodeModel {
        val layers = ArrayList<GcodeLayer>(1024)
        var cur: GcodeLayer? = null
        var curType = 2
        var x = 0f; var y = 0f
        var z = 0f            // 机器当前 Z（含抬升）
        var layerZ = 0f       // 当前层的打印 Z
        var hintZ = Float.NaN  // ;Z: 注释给的本层 Z
        var relE = false
        var relXYZ = false
        var e = 0f
        var sawLayerMarker = false
        var pendingLayer = false
        var total = 0
        var infillCounter = 0
        var sparsity = 1
        var extrude = 0f
        var timeSec = 0.0
        var feed = 0f
        var fallbackLayers = 0
        val budget = budgetSegments()
        val length = file.length().toFloat().coerceAtLeast(1f)
        var read = 0L

        fun newLayer(zv: Float) {
            val l = GcodeLayer(zv)
            layers.add(l)
            cur = l
            layerZ = zv
        }

        BufferedReader(file.reader(Charsets.UTF_8), 1 shl 17).use { br ->
            var processed = 0
            var line: String?
            while (true) {
                line = br.readLine() ?: break
                read += line.length + 1
                if (++processed % 8000 == 0) onProgress((read / length).coerceIn(0f, 1f))

                if (line.isEmpty()) continue
                if (line[0] == ';') {
                    when {
                        line.startsWith(";LAYER_CHANGE") || line.startsWith("; CHANGE_LAYER") -> {
                            sawLayerMarker = true
                            // 真正的 Z 在紧随其后的 ;Z: 里给出，先挂起
                            pendingLayer = true
                        }
                        line.startsWith(";Z:") -> {
                            val zv = line.substring(3).trim().toFloatOrNull()
                            if (zv != null) {
                                hintZ = zv
                                if (pendingLayer) {
                                    newLayer(zv)
                                    pendingLayer = false
                                } else if (cur == null) {
                                    newLayer(zv)
                                } else if (!sawLayerMarker && abs(zv - layerZ) > 1e-4f) {
                                    newLayer(zv)
                                }
                            }
                        }
                        line.startsWith(";TYPE:") -> curType = typeOf(line)
                        else -> Unit
                    }
                    continue
                }

                when {
                    line.startsWith("M83") -> { relE = true; continue }
                    line.startsWith("M82") -> { relE = false; continue }
                    line.startsWith("G91") -> { relXYZ = true; continue }
                    line.startsWith("G90") -> { relXYZ = false; continue }
                    line.startsWith("G92") -> {
                        // 复位坐标：只认 E，XYZ 复位极少见
                        for (tok in line.substring(3).trim().split(' ')) {
                            if (tok.startsWith("E")) e = tok.substring(1).toFloatOrNull() ?: e
                        }
                        continue
                    }
                }

                val isG1 = line.startsWith("G1 ") || line.startsWith("G0 ") || line.startsWith("G01 ")
                val isArc = line.startsWith("G2 ") || line.startsWith("G3 ") || line.startsWith("G02 ") || line.startsWith("G03 ")
                if (!isG1 && !isArc) continue

                var nx = x; var ny = y; var nz = z
                var hasE = false
                var eVal = 0f
                var hasXY = false
                var ai = 0f; var aj = 0f; var hasIJ = false
                var fRate = 0f
                var rr = Float.NaN
                var i = 2
                while (i < line.length) {
                    val ch = line[i]
                    if (ch == ' ' || ch == '\t') { i++; continue }
                    var j = i + 1
                    while (j < line.length && line[j] != ' ' && line[j] != ';') j++
                    val num = line.substring(i + 1, j).toFloatOrNull()
                    if (num != null) {
                        when (ch) {
                            'X' -> { nx = if (relXYZ) x + num else num; hasXY = true }
                            'Y' -> { ny = if (relXYZ) y + num else num; hasXY = true }
                            'Z' -> nz = if (relXYZ) z + num else num
                            'E' -> { hasE = true; eVal = num }
                            'I' -> { ai = num; hasIJ = true }
                            'J' -> { aj = num; hasIJ = true }
                            'R' -> rr = num
                            'F' -> fRate = num
                        }
                    }
                    i = j
                }

                val extruding = hasE && if (relE) eVal > 1e-5f else eVal > e + 1e-5f
                if (extruding) extrude += if (relE) eVal else eVal - e
                if (hasE) e = if (relE) e else eVal

                // 没有 LAYER_CHANGE 的文件：按 Z 抬升分层（忽略 z-hop）
                if (!sawLayerMarker && abs(nz - z) > 1e-4f && nz > z) {
                    if (cur == null || abs(nz - layerZ) > 0.02f) {
                        fallbackLayers++
                        newLayer(nz)
                    }
                }
                if (pendingLayer) {
                    // 没有 ;Z: 的文件：第一段挤出时按当前 Z 起层
                    newLayer(if (!hintZ.isNaN()) hintZ else nz)
                    pendingLayer = false
                }
                if (cur == null) {
                    newLayer(if (!hintZ.isNaN()) hintZ else nz)
                }
                val layer = cur!!
                z = nz
                if (fRate > 1f) feed = fRate
                if (hasXY) {
                    val ddist = sqrt((nx - x) * (nx - x) + (ny - y) * (ny - y))
                    if (ddist > 1e-4f && feed > 1f) timeSec += ddist / (feed / 60f)
                }

                if (extruding && hasXY) {
                    val dx = nx - x; val dy = ny - y
                    val d2 = dx * dx + dy * dy
                    if (d2 > 1e-6f) {
                        // 满盘时路径可能上千万段：外墙/内墙/顶底/支撑全留，只把稀疏填充按比例抽掉，
                        // 这样外形和支撑永远完整，只有内部那些本来就看不见的稀填充变少。
                        var keep = true
                        val soft = budget * 3 / 4
                        if (curType == 2) {
                            if (total >= soft) {
                                sparsity = (total / soft) + 1
                                infillCounter++
                                keep = infillCounter % sparsity == 0
                            }
                        } else if (total >= budget) {
                            // 极端满盘：连墙体也按比例抽稀，仍然铺满整件，只是更疏
                            sparsity = (total / budget) + 1
                            infillCounter++
                            keep = infillCounter % sparsity == 0
                        }
                        if (keep) {
                            if (isArc && (hasIJ || !rr.isNaN())) {
                                total += addArc(layer, x, y, nx, ny, ai, aj, rr, layerZ, curType)
                            } else {
                                layer.add(x, y, layerZ, nx, ny, layerZ, curType)
                                total++
                            }
                        }
                    }
                }
                x = nx; y = ny
            }
        }
        onProgress(1f)
        val maxZ = if (layers.isEmpty()) 0f else layers.last().z
        // 丢掉一层都没有的（比如空层）
        val clean = layers.filter { it.count > 0 }
        return GcodeModel(clean.ifEmpty { layers }, total, extrude, maxZ, timeSec, false, sparsity)
    }

    /** G2/G3 圆弧：按弧长离散成小线段，避免曲线被打断成碎点 */
    private fun addArc(
        layer: GcodeLayer,
        x0: Float, y0: Float, x1: Float, y1: Float,
        i: Float, j: Float, r: Float, z: Float, type: Int
    ): Int {
        val cx: Float
        val cy: Float
        var a0 = 0f
        var sweep: Float
        if (!r.isNaN()) {
            // 用半径求圆心
            val dx = x1 - x0; val dy = y1 - y0
            val d = sqrt(dx * dx + dy * dy)
            if (d < 1e-5f) return 0
            val h = sqrt((r * r - d * d / 4f).coerceAtLeast(0f))
            val mx = (x0 + x1) / 2f; val my = (y0 + y1) / 2f
            val ux = -dy / d; val uy = dx / d
            // 取较短弧的一侧（G-code 里 R>0 表示 <=180°）
            cx = mx + ux * h * (if (r > 0) 1f else -1f)
            cy = my + uy * h * (if (r > 0) 1f else -1f)
            a0 = atan2(y0 - cy, x0 - cx)
            var a1 = atan2(y1 - cy, x1 - cx)
            sweep = a1 - a0
            while (sweep > Math.PI.toFloat()) sweep -= (2 * Math.PI).toFloat()
            while (sweep < -Math.PI.toFloat()) sweep += (2 * Math.PI).toFloat()
        } else {
            cx = x0 + i
            cy = y0 + j
            a0 = atan2(y0 - cy, x0 - cx)
            val a1 = atan2(y1 - cy, x1 - cx)
            sweep = a1 - a0
            while (sweep > Math.PI.toFloat()) sweep -= (2 * Math.PI).toFloat()
            while (sweep < -Math.PI.toFloat()) sweep += (2 * Math.PI).toFloat()
        }
        val radius = sqrt((x0 - cx) * (x0 - cx) + (y0 - cy) * (y0 - cy))
        val arcLen = abs(sweep) * radius
        val steps = (arcLen / 0.35f).toInt().coerceIn(2, 64)
        var px = x0; var py = y0
        for (s in 1..steps) {
            val a = a0 + sweep * s / steps
            val qx = cx + radius * cos(a)
            val qy = cy + radius * sin(a)
            layer.add(px, py, z, qx, qy, z, type)
            px = qx; py = qy
        }
        // 收尾接到精确终点，避免累计误差
        layer.add(px, py, z, x1, y1, z, type)
        return steps + 1
    }

    /** 引擎吐出来的统计 JSON，字段名可能变，这里全用软解析 */
    fun readSummary(json: String?): Summary? {
        if (json.isNullOrBlank()) return null
        return try {
            val o = JSONObject(json)
            var seconds = 0.0
            var grams = 0.0
            for (key in o.keys()) {
                val v = o.optDouble(key, -1.0)
                val k = key.lowercase()
                if (v <= 0) continue
                when {
                    k.contains("time") && k.contains("minute") -> seconds = v * 60
                    k.contains("time") && (k.contains("second") || k == "print_time") -> seconds = v
                    k.contains("filament") && (k.contains("gram") || k.contains("weight")) -> grams = v
                    k.contains("weight") -> grams = v
                }
            }
            if (seconds <= 0 && grams <= 0) Summary.fromRaw(json) else Summary(seconds, grams, raw = json)
        } catch (e: Exception) {
            Summary.fromRaw(json)
        }
    }

    data class Summary(val seconds: Double, val grams: Double, val raw: String) {
        val timeText: String
            get() {
                if (seconds <= 0) return "--"
                val s = seconds.toInt()
                val h = s / 3600
                val m = (s % 3600) / 60
                return if (h > 0) "${h}h ${m}m" else "${m}m ${s % 60}s"
            }

        val gramText: String
            get() = if (grams <= 0) "--" else "%.1f g".format(grams)

        companion object {
            fun fromRaw(raw: String) = Summary(0.0, 0.0, raw)
        }
    }
}

/** 图例用 */
object FeatureColors {
    val entries = listOf(
        Triple("外墙", 0, Renderer.modelColor(0)),
        Triple("内墙", 1, Renderer.modelColor(1)),
        Triple("填充", 2, Renderer.modelColor(2)),
        Triple("顶/底", 3, Renderer.modelColor(3)),
        Triple("支撑", 4, Renderer.modelColor(4))
    )
}
