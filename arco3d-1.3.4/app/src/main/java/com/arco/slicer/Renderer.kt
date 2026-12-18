package com.arco.slicer

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 轨道相机：yaw 绕 Z 转，pitch 抬高视角，zoom 缩放，pan 平移像素 */
class Camera(
    var yaw: Float = 38f,
    var pitch: Float = 52f,
    var zoom: Float = 1f,
    var panX: Float = 0f,
    var panY: Float = 0f
)

/**
 * 纯 Kotlin 软件光栅器（GPU 模式下作为兜底）。
 * 投影矩阵和 GPU 完全一致（都走 GlMath），所以点选、拖动、画面三者对得上。
 */
object Renderer {

    // 配色跟随主题（Theme.kt）
    private val BG_TOP get() = Themes.current.bg.toInt()
    private val BG_BOTTOM get() = Themes.current.bg.toInt()
    private val GRID get() = Themes.current.grid.toInt()
    private val GRID_MAJOR get() = Themes.current.gridMajor.toInt()
    private val PLATE_EDGE get() = Themes.current.bed.toInt()

    fun modelColor(type: Int): Int = when (type) {
        0 -> 0xFFFFB27A.toInt()
        1 -> 0xFFFF8C4A.toInt()
        2 -> 0xFFD9542B.toInt()
        3 -> 0xFF4FA3D1.toInt()
        4 -> 0xFF62B36A.toInt()
        else -> 0xFF8B97A6.toInt()
    }

    private val palette = intArrayOf(
        0xFFB9603A.toInt(), 0xFFA85A48.toInt(), 0xFFC08048.toInt(), 0xFF9E6B52.toInt(),
        0xFFB07B5C.toInt(), 0xFF8F5C3E.toInt(), 0xFFC08A6A.toInt(), 0xFFA07050.toInt()
    )

    private val pa = FloatArray(3)
    private val pb = FloatArray(3)

    fun renderModel(
        w: Int, h: Int, cam: Camera, objects: List<PlateObject>,
        selectedId: Int = -1, stride: Int = 1, bedSize: Float = 300f
    ): Bitmap {
        val px = IntArray(w * h)
        val zb = FloatArray(w * h) { Float.MAX_VALUE }
        paintBackground(px, w, h)
        val vp = GlMath.mvp(cam, w, h)
        drawPlate(px, zb, w, h, vp)
        drawObjects(px, zb, w, h, vp, objects, selectedId, stride.coerceAtLeast(1))
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun renderGcode(
        w: Int, h: Int, cam: Camera, layers: List<GcodeLayer>, upto: Int, bedSize: Float = 300f
    ): Bitmap {
        val px = IntArray(w * h)
        val zb = FloatArray(w * h) { Float.MAX_VALUE }
        paintBackground(px, w, h)
        val vp = GlMath.mvp(cam, w, h)
        drawPlate(px, zb, w, h, vp)
        val last = upto.coerceIn(0, layers.size - 1)
        var budget = 300_000
        for (li in last downTo 0) {
            if (budget <= 0) break
            val layer = layers[li]
            var step = 1
            if (layer.count > 15000) step = layer.count / 15000 + 1
            var i = 0
            while (i < layer.count && budget > 0) {
                val t = layer.type(i)
                if (t != 5) {
                    if (GlMath.projectDepth(vp, w, h, layer.coord(i, 0), layer.coord(i, 1), layer.coord(i, 2), pa, 0) &&
                        GlMath.projectDepth(vp, w, h, layer.coord(i, 3), layer.coord(i, 4), layer.coord(i, 5), pb, 0)
                    ) {
                        line(px, zb, w, h, pa[0], pa[1], pa[2], pb[0], pb[1], pb[2], modelColor(t))
                        budget--
                    }
                }
                i += step
            }
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** 点选：屏幕距离 / 屏幕半径 最小者 */
    fun pick(w: Int, h: Int, cam: Camera, objects: List<PlateObject>, tx: Float, ty: Float): Int {
        if (objects.isEmpty()) return -1
        val vp = GlMath.mvp(cam, w, h)
        var best = -1
        var bestScore = Float.MAX_VALUE
        for (o in objects) {
            val p = GlMath.project(vp, w, h, o.x, o.y, o.height * 0.35f) ?: continue
            val radius = max(24f, max(o.footprintW, o.footprintH) * 0.5f * unit(w, h, cam))
            val dx = tx - p[0]
            val dy = ty - p[1]
            val score = sqrt((dx * dx + dy * dy).toDouble()).toFloat() / radius
            if (score <= 1.2f && score < bestScore) {
                bestScore = score
                best = o.id
            }
        }
        return best
    }

    fun unit(w: Int, h: Int, cam: Camera): Float {
        val dist = 520f / cam.zoom.coerceAtLeast(0.05f)
        val halfH = dist * GlMath.tanHalfFov()
        return h / (2f * halfH)
    }

    private fun paintBackground(px: IntArray, w: Int, h: Int) {
        for (y in 0 until h) {
            val t = y.toFloat() / max(1, h - 1)
            val c = blend(BG_TOP, BG_BOTTOM, t)
            val row = y * w
            for (x in 0 until w) px[row + x] = c
        }
    }

    private fun drawPlate(px: IntArray, zb: FloatArray, w: Int, h: Int, vp: FloatArray) {
        // 先把床面铺成主题里的床色，模型压在上面才分得清
        val bed = Themes.current.bed.toInt()
        val v = FloatArray(9)
        val quad = floatArrayOf(
            0f, 0f, 0f, 300f, 0f, 0f, 300f, 300f, 0f,
            0f, 0f, 0f, 300f, 300f, 0f, 0f, 300f, 0f
        )
        var tri = 0
        while (tri < 2) {
            val o = tri * 9
            var ok = true
            for (k in 0 until 3) {
                if (!GlMath.projectDepth(vp, w, h, quad[o + k * 3], quad[o + k * 3 + 1], quad[o + k * 3 + 2], v, k * 3)) {
                    ok = false
                    break
                }
            }
            if (ok) triangle(px, zb, w, h, v, bed)
            tri++
        }
        var g = 0f
        while (g <= 300.01f) {
            val major = abs(g % 50f) < 0.01f || abs(g % 50f - 50f) < 0.01f
            val c = if (major) GRID_MAJOR else GRID
            line3d(px, zb, w, h, vp, g, 0f, g, 300f, c)
            line3d(px, zb, w, h, vp, 0f, g, 300f, g, c)
            g += 10f
        }
        line3d(px, zb, w, h, vp, 0f, 0f, 300f, 0f, PLATE_EDGE)
        line3d(px, zb, w, h, vp, 300f, 0f, 300f, 300f, PLATE_EDGE)
        line3d(px, zb, w, h, vp, 300f, 300f, 0f, 300f, PLATE_EDGE)
    }

    private fun line3d(
        px: IntArray, zb: FloatArray, w: Int, h: Int, vp: FloatArray,
        x1: Float, y1: Float, x2: Float, y2: Float, color: Int
    ) {
        if (GlMath.projectDepth(vp, w, h, x1, y1, 0f, pa, 0) &&
            GlMath.projectDepth(vp, w, h, x2, y2, 0f, pb, 0)
        ) {
            line(px, zb, w, h, pa[0], pa[1], pa[2], pb[0], pb[1], pb[2], color, false)
        }
    }

    private fun drawObjects(
        px: IntArray, zb: FloatArray, w: Int, h: Int, vp: FloatArray,
        objects: List<PlateObject>, selectedId: Int, stride: Int
    ) {
        val sx = FloatArray(9)
        val lightX = -0.35f; val lightY = -0.55f; val lightZ = 0.76f
        for ((oi, o) in objects.withIndex()) {
            val base = if (o.id == selectedId) 0xFFE8783C.toInt() else palette[oi % palette.size]
            val c = cos(Math.toRadians(o.rotation.toDouble())).toFloat()
            val sn = sin(Math.toRadians(o.rotation.toDouble())).toFloat()
            val sc = o.scale
            val tris = o.part.tris
            val count = o.part.count
            var t = 0
            while (t < count) {
                val b = t * 9
                val ax = (tris[b] * sc) * c - (tris[b + 1] * sc) * sn + o.x
                val ay = (tris[b] * sc) * sn + (tris[b + 1] * sc) * c + o.y
                val az = tris[b + 2] * sc
                val bx = (tris[b + 3] * sc) * c - (tris[b + 4] * sc) * sn + o.x
                val by = (tris[b + 3] * sc) * sn + (tris[b + 4] * sc) * c + o.y
                val bz = tris[b + 5] * sc
                val cx2 = (tris[b + 6] * sc) * c - (tris[b + 7] * sc) * sn + o.x
                val cy2 = (tris[b + 6] * sc) * sn + (tris[b + 7] * sc) * c + o.y
                val cz2 = tris[b + 8] * sc

                val ux = bx - ax; val uy = by - ay; val uz = bz - az
                val vx = cx2 - ax; val vy = cy2 - ay; val vz = cz2 - az
                var nx = uy * vz - uz * vy
                var ny = uz * vx - ux * vz
                var nz = ux * vy - uy * vx
                val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat()
                if (len > 1e-9f) {
                    nx /= len; ny /= len; nz /= len
                    if (GlMath.projectDepth(vp, w, h, ax, ay, az, sx, 0) &&
                        GlMath.projectDepth(vp, w, h, bx, by, bz, sx, 3) &&
                        GlMath.projectDepth(vp, w, h, cx2, cy2, cz2, sx, 6)
                    ) {
                        val shade = (0.34f + 0.66f * abs(nx * lightX + ny * lightY + nz * lightZ))
                            .coerceIn(0.2f, 1.15f)
                        val r = ((base shr 16 and 0xFF) * shade).toInt().coerceIn(0, 255)
                        val g = ((base shr 8 and 0xFF) * shade).toInt().coerceIn(0, 255)
                        val bl = ((base and 0xFF) * shade).toInt().coerceIn(0, 255)
                        triangle(px, zb, w, h, sx, Color.rgb(r, g, bl))
                    }
                }
                t += stride
            }
        }
    }

    private fun triangle(px: IntArray, zb: FloatArray, w: Int, h: Int, s: FloatArray, color: Int) {
        val x0 = s[0]; val y0 = s[1]; val z0 = s[2]
        val x1 = s[3]; val y1 = s[4]; val z1 = s[5]
        val x2 = s[6]; val y2 = s[7]; val z2 = s[8]
        val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if (abs(area) < 1e-6f) return
        val minX = max(0, min(x0, min(x1, x2)).toInt())
        val maxX = min(w - 1, max(x0, max(x1, x2)).toInt() + 1)
        val minY = max(0, min(y0, min(y1, y2)).toInt())
        val maxY = min(h - 1, max(y0, max(y1, y2)).toInt() + 1)
        if (minX > maxX || minY > maxY) return
        val inv = 1f / area
        for (y in minY..maxY) {
            val py = y + 0.5f
            val row = y * w
            for (x in minX..maxX) {
                val pxp = x + 0.5f
                val w0 = ((x1 - pxp) * (y2 - py) - (x2 - pxp) * (y1 - py)) * inv
                if (w0 < 0f) continue
                val w1 = ((x2 - pxp) * (y0 - py) - (x0 - pxp) * (y2 - py)) * inv
                if (w1 < 0f) continue
                val w2 = 1f - w0 - w1
                if (w2 < 0f) continue
                val z = w0 * z0 + w1 * z1 + w2 * z2
                val idx = row + x
                if (z < zb[idx]) {
                    zb[idx] = z
                    px[idx] = color
                }
            }
        }
    }

    private fun line(
        px: IntArray, zb: FloatArray, w: Int, h: Int,
        x1f: Float, y1f: Float, z1f: Float, x2f: Float, y2f: Float, z2f: Float,
        color: Int, depthTest: Boolean = true
    ) {
        var ax = x1f.toInt(); var ay = y1f.toInt()
        val bx = x2f.toInt(); val by = y2f.toInt()
        val dx = abs(bx - ax); val dy = abs(by - ay)
        if (dx > 8000 || dy > 8000) return
        val stepX = if (ax < bx) 1 else -1
        val stepY = if (ay < by) 1 else -1
        var err = dx - dy
        val total = max(1, max(dx, dy))
        val dz = (z2f - z1f) / total
        var z = z1f
        var guard = 0
        while (guard++ < 12000) {
            if (ax in 0 until w && ay in 0 until h) {
                val idx = ay * w + ax
                if (!depthTest || z <= zb[idx] + 0.5f) {
                    if (depthTest) zb[idx] = z
                    px[idx] = color
                }
            }
            if (ax == bx && ay == by) break
            val e2 = 2 * err
            if (e2 > -dy) { err -= dy; ax += stepX; z += dz }
            if (e2 < dx) { err += dx; ay += stepY }
        }
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val ar = a shr 16 and 0xFF; val ag = a shr 8 and 0xFF; val ab = a and 0xFF
        val br = b shr 16 and 0xFF; val bg = b shr 8 and 0xFF; val bb = b and 0xFF
        val r = (ar + (br - ar) * t).toInt().coerceIn(0, 255)
        val g = (ag + (bg - ag) * t).toInt().coerceIn(0, 255)
        val bl = (ab + (bb - ab) * t).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, bl)
    }
}
