package com.arco.slicer

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** 床上的一个对象：几何是归一化过的（XY 居中、底面贴 0），位置/旋转/缩放独立 */
data class PlateObject(
    val id: Int,
    val part: Part,
    val x: Float = 150f,
    val y: Float = 150f,
    val rotation: Float = 0f,
    val scale: Float = 1f
) {
    val name: String get() = part.name
    val footprintW: Float
        get() {
            val w = part.sizeX * scale
            val h = part.sizeY * scale
            val c = abs(cos(Math.toRadians(rotation.toDouble()))).toFloat()
            val s = abs(sin(Math.toRadians(rotation.toDouble()))).toFloat()
            return w * c + h * s
        }
    val footprintH: Float
        get() {
            val w = part.sizeX * scale
            val h = part.sizeY * scale
            val c = abs(cos(Math.toRadians(rotation.toDouble()))).toFloat()
            val s = abs(sin(Math.toRadians(rotation.toDouble()))).toFloat()
            return w * s + h * c
        }
    val height: Float get() = part.sizeZ * scale
}

object Plate {

    /** 导入后先自动摆到 300×300 里，超了就统一缩到装得下 */
    fun arrange(objects: List<PlateObject>, bed: Float = 300f, gap: Float = 3f): List<PlateObject> {
        var list = objects.mapIndexed { i, o -> o.copy(id = i) }
        repeat(4) {
            val packed = pack(list, bed, gap)
            if (packed.fits) return packed.objects
            list = list.map { it.copy(scale = (it.scale * packed.shrink).coerceAtLeast(0.02f)) }
        }
        return pack(list, bed, gap).objects
    }

    private class Packed(val objects: List<PlateObject>, val fits: Boolean, val shrink: Float)

    private fun pack(list: List<PlateObject>, bed: Float, gap: Float): Packed {
        if (list.isEmpty()) return Packed(list, true, 1f)
        val ordered = list.sortedByDescending { it.footprintH }
        val placed = HashMap<Int, PlateObject>()
        var x = 0f
        var y = 0f
        var rowH = 0f
        var usedW = 0f
        var slots = 0
        for (o in ordered) {
            val w = o.footprintW
            val h = o.footprintH
            if (x > 0f && x + w > bed) {
                x = 0f
                y += rowH + gap
                rowH = 0f
            }
            // 居中放在格子里
            placed[o.id] = o.copy(x = x + w / 2f, y = y + h / 2f)
            x += w + gap
            rowH = max(rowH, h)
            usedW = max(usedW, x - gap)
            slots++
        }
        val usedH = y + rowH
        val fits = usedW <= bed && usedH <= bed
        // 整体居中到床面
        val dx = (bed - usedW) / 2f
        val dy = (bed - usedH) / 2f
        val centered = list.map { o ->
            val p = placed[o.id] ?: o
            p.copy(x = p.x + dx, y = p.y + dy)
        }
        val shrink = if (fits) 1f else min(bed / max(usedW, 1f), bed / max(usedH, 1f)) * 0.94f
        return Packed(centered, fits, shrink)
    }

    /** 只把一个大对象缩到装得下 */
    fun fitSingle(o: PlateObject, bed: Float = 300f): PlateObject {
        val k = min((bed - 4f) / max(o.footprintW, 0.01f), (bed - 4f) / max(o.footprintH, 0.01f))
        return if (k >= 1f) o.copy(x = bed / 2f, y = bed / 2f)
        else o.copy(scale = o.scale * k, x = bed / 2f, y = bed / 2f)
    }

    /** 全部融成一个 STL 交给引擎（引擎只切一块网格） */
    fun bake(objects: List<PlateObject>): File {
        var total = 0
        objects.forEach { total += it.part.count }
        val buf = ByteBuffer.allocate(84 + total * 50).order(ByteOrder.LITTLE_ENDIAN)
        val header = "Arco Slicer plate".toByteArray()
        buf.put(header)
        for (i in header.size until 80) buf.put(0)
        buf.putInt(total)

        for (o in objects) {
            val c = cos(Math.toRadians(o.rotation.toDouble())).toFloat()
            val s = sin(Math.toRadians(o.rotation.toDouble())).toFloat()
            val sc = o.scale
            val tris = o.part.tris
            for (t in 0 until o.part.count) {
                val base = t * 9
                val px = FloatArray(3)
                val py = FloatArray(3)
                val pz = FloatArray(3)
                for (j in 0 until 3) {
                    val lx = tris[base + j * 3] * sc
                    val ly = tris[base + j * 3 + 1] * sc
                    val lz = tris[base + j * 3 + 2] * sc
                    px[j] = lx * c - ly * s + o.x
                    py[j] = lx * s + ly * c + o.y
                    pz[j] = lz
                }
                val ux = px[1] - px[0]; val uy = py[1] - py[0]; val uz = pz[1] - pz[0]
                val vx = px[2] - px[0]; val vy = py[2] - py[0]; val vz = pz[2] - pz[0]
                var nx = uy * vz - uz * vy
                var ny = uz * vx - ux * vz
                var nz = ux * vy - uy * vx
                val len = Math.sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat()
                if (len > 0f) { nx /= len; ny /= len; nz /= len }
                buf.putFloat(nx); buf.putFloat(ny); buf.putFloat(nz)
                for (j in 0 until 3) {
                    buf.putFloat(px[j]); buf.putFloat(py[j]); buf.putFloat(pz[j])
                }
                buf.putShort(0)
            }
        }
        val f = File.createTempFile("arco_plate_", ".stl")
        FileOutputStream(f).use { it.write(buf.array()) }
        return f
    }
}
