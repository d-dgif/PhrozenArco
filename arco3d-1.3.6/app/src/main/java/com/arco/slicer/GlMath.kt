package com.arco.slicer

import android.opengl.Matrix
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** 相机数学：CPU 端和 GL 端共用，保证「点选」「拖动」和画面完全对齐 */
object GlMath {

    const val BED = 300f
    private const val FOV = 42f

    fun mvp(cam: Camera, w: Int, h: Int): FloatArray {
        val dist = 520f / cam.zoom.coerceAtLeast(0.05f)
        val p = Math.toRadians(cam.pitch.coerceIn(4f, 88f).toDouble())
        val y = Math.toRadians(cam.yaw.toDouble())
        val cp = cos(p).toFloat(); val sp = sin(p).toFloat()
        val cy = cos(y).toFloat(); val sy = sin(y).toFloat()

        // 视线方向（相机 → 目标）
        val dx = cp * sy; val dy = -cp * cy; val dz = sp
        // 屏幕右 / 上
        val rx = cy; val ry = sy; val rz = 0f
        val ux = -sp * sy; val uy = sp * cy; val uz = cp

        val k = dist / 520f
        val tx = BED / 2f + (cam.panX * rx + cam.panY * ux) * k
        val ty = BED / 2f + (cam.panX * ry + cam.panY * uy) * k
        val tz = 0f + (cam.panX * rz + cam.panY * uz) * k

        val ex = tx - dx * dist
        val ey = ty - dy * dist
        val ez = tz + dz * dist

        val view = FloatArray(16)
        val proj = FloatArray(16)
        val vp = FloatArray(16)
        Matrix.setLookAtM(view, 0, ex, ey, ez, tx, ty, tz, 0f, 0f, 1f)
        Matrix.perspectiveM(proj, 0, FOV, w.toFloat() / h.coerceAtLeast(1).toFloat(), 8f, 4000f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        return vp
    }

    /** 世界点 → 屏幕像素（返回 (x, y) 或 null） */
    fun project(vp: FloatArray, w: Int, h: Int, x: Float, y: Float, z: Float): FloatArray? {
        val p = floatArrayOf(x, y, z, 1f)
        val o = FloatArray(4)
        Matrix.multiplyMV(o, 0, vp, 0, p, 0)
        if (o[3] <= 0.0001f) return null
        val ndcX = o[0] / o[3]
        val ndcY = o[1] / o[3]
        return floatArrayOf((ndcX * 0.5f + 0.5f) * w, (1f - (ndcY * 0.5f + 0.5f)) * h)
    }

    /** 世界点 → (屏幕x, 屏幕y, 深度)；深度用裁剪空间的 w，越大越远 */
    fun projectDepth(vp: FloatArray, w: Int, h: Int, x: Float, y: Float, z: Float, out: FloatArray, o: Int): Boolean {
        val p = floatArrayOf(x, y, z, 1f)
        val r = FloatArray(4)
        Matrix.multiplyMV(r, 0, vp, 0, p, 0)
        if (r[3] <= 0.0001f) return false
        out[o] = (r[0] / r[3] * 0.5f + 0.5f) * w
        out[o + 1] = (1f - (r[1] / r[3] * 0.5f + 0.5f)) * h
        out[o + 2] = r[3]
        return true
    }

    /** 屏幕像素 → 床面 z=0 上的世界坐标（沿着射线求交） */
    fun bedAt(vp: FloatArray, w: Int, h: Int, sx: Float, sy: Float): FloatArray? {
        val inv = FloatArray(16)
        if (!Matrix.invertM(inv, 0, vp, 0)) return null
        val nx = sx / w.toFloat() * 2f - 1f
        val ny = 1f - sy / h.toFloat() * 2f
        val near = unproject(inv, nx, ny, -1f) ?: return null
        val far = unproject(inv, nx, ny, 1f) ?: return null
        val dz = far[2] - near[2]
        if (kotlin.math.abs(dz) < 1e-6f) return null
        val t = -near[2] / dz
        if (t < 0f) return null
        return floatArrayOf(near[0] + (far[0] - near[0]) * t, near[1] + (far[1] - near[1]) * t)
    }

    private fun unproject(inv: FloatArray, nx: Float, ny: Float, nz: Float): FloatArray? {
        val p = floatArrayOf(nx, ny, nz, 1f)
        val o = FloatArray(4)
        Matrix.multiplyMV(o, 0, inv, 0, p, 0)
        if (kotlin.math.abs(o[3]) < 1e-9f) return null
        return floatArrayOf(o[0] / o[3], o[1] / o[3], o[2] / o[3])
    }

    /** 相机抬头角（供调试/提示用） */
    fun tanHalfFov(): Float = tan(Math.toRadians(FOV.toDouble() / 2.0)).toFloat()
}
