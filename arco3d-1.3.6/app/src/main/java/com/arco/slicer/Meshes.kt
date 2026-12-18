package com.arco.slicer

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** 从文件里读出来的一个独立零件（几何已归一化：XY 居中、底面贴 0） */
class Part(val name: String, val tris: FloatArray, val plate: Int = 0) {
    val count: Int get() = tris.size / 9
    val sizeX: Float
    val sizeY: Float
    val sizeZ: Float

    init {
        val b = bboxOf(tris)
        sizeX = b[3] - b[0]
        sizeY = b[4] - b[1]
        sizeZ = b[5] - b[2]
    }

    companion object {
        fun bboxOf(tris: FloatArray): FloatArray {
            val b = floatArrayOf(1e9f, 1e9f, 1e9f, -1e9f, -1e9f, -1e9f)
            for (i in tris.indices) {
                val axis = i % 3
                val v = tris[i]
                if (v < b[axis]) b[axis] = v
                if (v > b[axis + 3]) b[axis + 3] = v
            }
            return b
        }

        /** 把零件挪到「XY 中心在原点、最低点 z=0」 */
        fun normalize(name: String, tris: FloatArray, plate: Int = 0): Part {
            if (tris.isEmpty()) return Part(name, tris, plate)
            val b = bboxOf(tris)
            val dx = -(b[0] + b[3]) / 2f
            val dy = -(b[1] + b[4]) / 2f
            val dz = -b[2]
            val out = FloatArray(tris.size)
            for (i in tris.indices step 3) {
                out[i] = tris[i] + dx
                out[i + 1] = tris[i + 1] + dy
                out[i + 2] = tris[i + 2] + dz
            }
            return Part(name, out, plate)
        }
    }
}

/** 选择底面：把零件转到「指定那一面朝下」贴在床上，并重新归一化 */
fun rotateToBed(part: Part, face: Int): Part {
    // face: 0=+Z(顶) 1=-Z(底) 2=+X 3=-X 4=+Y 5=-Y，含义是「这一面朝下」
    val a = when (face) {
        0 -> floatArrayOf(0f, 0f, 1f)
        1 -> floatArrayOf(0f, 0f, -1f)
        2 -> floatArrayOf(1f, 0f, 0f)
        3 -> floatArrayOf(-1f, 0f, 0f)
        4 -> floatArrayOf(0f, 1f, 0f)
        else -> floatArrayOf(0f, -1f, 0f)
    }
    val t = floatArrayOf(0f, 0f, -1f)
    // Rodrigues：把 a 转到 -Z
    var kx = a[1] * t[2] - a[2] * t[1]
    var ky = a[2] * t[0] - a[0] * t[2]
    var kz = a[0] * t[1] - a[1] * t[0]
    val s = kotlin.math.sqrt(kx * kx + ky * ky + kz * kz)
    val c = a[0] * t[0] + a[1] * t[1] + a[2] * t[2]
    val r = FloatArray(9)
    if (s < 1e-5f) {
        if (c > 0f) {
            r[0] = 1f; r[4] = 1f; r[8] = 1f
        } else {
            // 180°：绕 X 轴
            r[0] = 1f; r[4] = -1f; r[8] = -1f
        }
    } else {
        kx /= s; ky /= s; kz /= s
        val C = 1f - c
        r[0] = c + kx * kx * C; r[1] = kx * ky * C - kz * s; r[2] = kx * kz * C + ky * s
        r[3] = ky * kx * C + kz * s; r[4] = c + ky * ky * C; r[5] = ky * kz * C - kx * s
        r[6] = kz * kx * C - ky * s; r[7] = kz * ky * C + kx * s; r[8] = c + kz * kz * C
    }
    val src = part.tris
    val out = FloatArray(src.size)
    for (i in src.indices step 3) {
        val x = src[i]; val y = src[i + 1]; val z = src[i + 2]
        out[i] = r[0] * x + r[1] * y + r[2] * z
        out[i + 1] = r[3] * x + r[4] * y + r[5] * z
        out[i + 2] = r[6] * x + r[7] * y + r[8] * z
    }
    return Part.normalize(part.name, out)
}

object Meshes {

    fun displayName(context: Context, uri: Uri): String {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) return c.getString(0) ?: "" }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: ""
    }

    fun loadParts(context: Context, uri: Uri): List<Part> {
        val data = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val name = displayName(context, uri)
        val parts = parseParts(data, name)
        if (parts.isEmpty()) throw IllegalArgumentException("文件里没有可切的三维数据（支持 STL / 3MF / OBJ）")
        return parts
    }

    fun parseParts(data: ByteArray, fileName: String): List<Part> {
        val lower = fileName.lowercase()
        if (data.size > 4 && data[0] == 0x50.toByte() && data[1] == 0x4B.toByte()) return parse3mf(data)
        if (lower.endsWith(".3mf")) throw IllegalArgumentException("这个 3MF 不是标准 zip 包")
        if (lower.endsWith(".obj") || looksLikeObj(data)) return parseObj(data)
        val tris = if (isBinary(data)) parseStlBinary(data) else parseStlAscii(data)
        val nm = fileName.substringBeforeLast('.').ifBlank { "模型" }
        return listOf(Part.normalize(nm, tris))
    }

    private fun looksLikeObj(d: ByteArray): Boolean {
        val head = String(d, 0, minOf(4096, d.size))
        return head.lineSequence().any { it.startsWith("v ") } &&
            head.lineSequence().any { it.startsWith("f ") }
    }

    private fun isBinary(d: ByteArray): Boolean {
        if (d.size < 84) return false
        val n = ByteBuffer.wrap(d, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (n > 0 && 84L + n.toLong() * 50L <= d.size.toLong()) return true
        return String(d, 0, minOf(5, d.size)).lowercase() != "solid"
    }

    // ---------- STL ----------

    private fun parseStlBinary(d: ByteArray): FloatArray {
        val buf = ByteBuffer.wrap(d).order(ByteOrder.LITTLE_ENDIAN)
        val n = buf.getInt(80)
        if (n <= 0 || 84L + n.toLong() * 50L > d.size.toLong()) {
            throw IllegalArgumentException("读不出来：既不像二进制 STL，也不是 3MF/OBJ（头部面数 $n 与文件大小不符）")
        }
        val out = FloatArray(n * 9)
        var p = 84
        for (i in 0 until n) {
            p += 12
            for (v in 0 until 9) {
                out[i * 9 + v] = buf.getFloat(p)
                p += 4
            }
            p += 2
        }
        return out
    }

    private fun parseStlAscii(d: ByteArray): FloatArray {
        val nums = ArrayList<Float>(1024)
        for (line in String(d).lineSequence()) {
            val t = line.trim()
            if (!t.startsWith("vertex", ignoreCase = true)) continue
            val parts = t.split(' ', '\t').filter { it.isNotEmpty() }
            if (parts.size < 4) continue
            nums.add(parts[1].toFloatOrNull() ?: continue)
            nums.add(parts[2].toFloatOrNull() ?: continue)
            nums.add(parts[3].toFloatOrNull() ?: continue)
        }
        if (nums.size < 9) throw IllegalArgumentException("文件里没有三角形数据")
        val tri = nums.size / 9
        return FloatArray(tri * 9) { nums[it] }
    }

    // ---------- OBJ ----------

    private fun parseObj(d: ByteArray): List<Part> {
        val verts = ArrayList<Float>(8192)
        val parts = ArrayList<Part>()
        var curName = "对象"
        var cur = ArrayList<Float>(16384)
        var any = false

        fun flush() {
            if (cur.size >= 9) {
                parts.add(Part.normalize(if (curName.isBlank()) "对象 ${parts.size + 1}" else curName, cur.toFloatArray()))
                any = true
            }
            cur = ArrayList(16384)
        }

        for (line in String(d).lineSequence()) {
            val t = line.trim()
            when {
                t.startsWith("v ") -> {
                    val p = t.split(Regex("\\s+"))
                    if (p.size >= 4) {
                        verts.add(p[1].toFloatOrNull() ?: 0f)
                        verts.add(p[2].toFloatOrNull() ?: 0f)
                        verts.add(p[3].toFloatOrNull() ?: 0f)
                    }
                }
                t.startsWith("o ") || t.startsWith("g ") -> {
                    flush()
                    curName = t.substring(2).trim()
                }
                t.startsWith("f ") -> {
                    val idxs = t.split(Regex("\\s+")).drop(1).mapNotNull { tok ->
                        tok.substringBefore('/').toIntOrNull()?.let { if (it < 0) verts.size / 3 + it else it - 1 }
                    }
                    if (idxs.size < 3) continue
                    for (i in 1 until idxs.size - 1) {
                        for (vi in intArrayOf(idxs[0], idxs[i], idxs[i + 1])) {
                            val o = vi * 3
                            if (vi < 0 || o + 2 >= verts.size) continue
                            cur.add(verts[o]); cur.add(verts[o + 1]); cur.add(verts[o + 2])
                        }
                    }
                }
            }
        }
        flush()
        if (!any) throw IllegalArgumentException("OBJ 里没读到三角面")
        return parts
    }

    // ---------- 3MF ----------

    private class Obj(val verts: FloatArray, val tris: IntArray, val name: String)
    private class Ref(val path: String, val id: String, val tf: FloatArray?)

    private fun k(path: String, id: String) = "$path#$id"


    /**
     * 把一个零件按「连通的网格块」拆开（顶点焊接后做并查集）。
     * 工程 3MF 常把多余的小碎块和主体放在同一个 build 项里，拆开后才删得掉，
     * 主体也不会因为碎块在很低的位置而整块悬空。
     */
    fun splitParts(part: Part): List<Part> {
        val tris = part.tris
        val triCount = part.count
        if (triCount <= 1) return listOf(part)

        val grid = 100f           // 0.01mm 焊接精度
        val bias = 1_000_000L
        val mask = (1L shl 21) - 1
        val idOf = HashMap<Long, Int>(triCount * 3)
        val parent = ArrayList<Int>(triCount * 3)
        val triV = IntArray(triCount * 3)

        fun find(a0: Int): Int {
            var a = a0
            while (parent[a] != a) {
                parent[a] = parent[parent[a]]
                a = parent[a]
            }
            return a
        }

        fun union(a0: Int, b0: Int) {
            val a = find(a0)
            val b = find(b0)
            if (a != b) parent[b] = a
        }

        fun vertex(x: Float, y: Float, z: Float): Int {
            val qx = Math.round(x * grid).toLong() + bias
            val qy = Math.round(y * grid).toLong() + bias
            val qz = Math.round(z * grid).toLong() + bias
            val key = ((qx and mask) shl 42) or ((qy and mask) shl 21) or (qz and mask)
            val old = idOf[key]
            if (old != null) return old
            val id = parent.size
            idOf[key] = id
            parent.add(id)
            return id
        }

        for (t in 0 until triCount) {
            val b = t * 9
            val v0 = vertex(tris[b], tris[b + 1], tris[b + 2])
            val v1 = vertex(tris[b + 3], tris[b + 4], tris[b + 5])
            val v2 = vertex(tris[b + 6], tris[b + 7], tris[b + 8])
            triV[t * 3] = v0; triV[t * 3 + 1] = v1; triV[t * 3 + 2] = v2
            union(v0, v1)
            union(v1, v2)
        }

        val groups = LinkedHashMap<Int, ArrayList<Float>>()
        for (t in 0 until triCount) {
            val root = find(triV[t * 3])
            val list = groups.getOrPut(root) { ArrayList(1 shl 10) }
            val b = t * 9
            for (j in 0 until 9) list.add(tris[b + j])
        }
        if (groups.size <= 1) return listOf(part)

        return groups.values
            .map { Part.normalize(part.name, it.toFloatArray()) }
            .sortedByDescending { it.count }
    }

    private fun parse3mf(data: ByteArray): List<Part> {
        val files = LinkedHashMap<String, ByteArray>()
        var config: ByteArray? = null

        // Bambu Studio / Orca 2.x 存盘时会出现「STORED + 数据描述符」的 zip 条目，
        // java.util.zip.ZipInputStream 遇到会直接抛 ZipException；中央目录方式的 ZipFile 才认。
        var ok = false
        val tmp = File.createTempFile("arco3mf", ".zip")
        try {
            tmp.writeBytes(data)
            ZipFile(tmp).use { zip ->
                val en = zip.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (e.isDirectory) continue
                    val nm = e.name.trimStart('/').replace('\\', '/')
                    if (nm.endsWith(".model", true)) {
                        files["/" + nm.lowercase()] = zip.getInputStream(e).use { it.readBytes() }
                    } else if (nm.lowercase() == "metadata/model_settings.config") {
                        config = zip.getInputStream(e).use { it.readBytes() }
                    }
                }
            }
            ok = files.isNotEmpty()
        } catch (t: Throwable) {
            ok = false
        } finally {
            runCatching { tmp.delete() }
        }

        if (!ok) {
            // 兜底：老办法再试一次（部分手机的 ZipFile 实现比较挑剔）
            files.clear()
            runCatching {
                ZipInputStream(ByteArrayInputStream(data)).use { zip ->
                    while (true) {
                        val e = zip.nextEntry ?: break
                        if (e.name.endsWith(".model", true)) {
                            val key = "/" + e.name.trimStart('/').replace('\\', '/').lowercase()
                            files[key] = zip.readBytes()
                        }
                    }
                }
            }
        }

        if (files.isEmpty()) throw IllegalArgumentException(
            "3MF 里没找到模型数据（.model）——这个包可能是「只存了工程配置」的工程文件，或者压缩方式不是标准 zip"
        )
        val main = files.keys.firstOrNull { it.endsWith("/3dmodel.model") } ?: files.keys.first()

        val objects = HashMap<String, Obj>()
        val children = HashMap<String, ArrayList<Ref>>()
        val items = ArrayList<Ref>()
        for ((path, bytes) in files) {
            parseModelFile(path, bytes, objects, children, if (path == main) items else null)
        }

        val roots: List<Ref> = if (items.isNotEmpty()) items else {
            val used = HashSet<String>()
            children.values.forEach { l -> l.forEach { used.add(k(it.path, it.id)) } }
            objects.keys.filter { !used.contains(it) }.map { Ref(it.substringBefore('#'), it.substringAfter('#'), null) }
        }

        val plateOf = config?.let { readPlates(it) } ?: HashMap()

        val out = ArrayList<Part>(roots.size.coerceAtLeast(1))
        for (root in roots) {
            val acc = ArrayList<Float>(1 shl 16)
            fun emit(path: String, id: String, tf: FloatArray?, depth: Int) {
                if (depth > 10) return
                val key = k(path, id)
                val o = objects[key]
                if (o != null && o.tris.isNotEmpty()) {
                    for (t in 0 until o.tris.size / 3) {
                        for (j in 0 until 3) {
                            val vi = o.tris[t * 3 + j] * 3
                            if (vi + 2 >= o.verts.size) continue
                            var x = o.verts[vi]; var y = o.verts[vi + 1]; var z = o.verts[vi + 2]
                            if (tf != null) {
                                val nx = x * tf[0] + y * tf[3] + z * tf[6] + tf[9]
                                val ny = x * tf[1] + y * tf[4] + z * tf[7] + tf[10]
                                val nz = x * tf[2] + y * tf[5] + z * tf[8] + tf[11]
                                x = nx; y = ny; z = nz
                            }
                            acc.add(x); acc.add(y); acc.add(z)
                        }
                    }
                }
                children[key]?.forEach { ref ->
                    emit(ref.path, ref.id, if (ref.tf == null) tf else mulTf(tf, ref.tf), depth + 1)
                }
            }
            emit(root.path, root.id, root.tf, 0)
            if (acc.size >= 9) {
                val nm = objects[k(root.path, root.id)]?.name
                    ?.takeIf { it.isNotBlank() } ?: "对象 ${out.size + 1}"
                out.add(Part.normalize(nm, acc.toFloatArray(), plateOf[root.id] ?: 1))
            }
        }
        if (out.isEmpty()) throw IllegalArgumentException(
            "3MF 里没有可切的三维数据（读到 ${files.size} 个 .model、${objects.size} 个对象、" +
                "${children.size} 组引用、${items.size} 个 build 项）"
        )
        return out
    }

    /** 从 Metadata/model_settings.config 里读每个模型在第几盘（没有就当作 1） */
    private fun readPlates(bytes: ByteArray): HashMap<String, Int> {
        val map = HashMap<String, Int>()
        runCatching {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(ByteArrayInputStream(bytes), null)
            var plate = 0
            var obj = ""
            var inInstance = false
            var ev = parser.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    when (parser.name.substringAfter(':')) {
                        "plate" -> plate += 1
                        "model_instance" -> inInstance = true
                        "metadata" -> {
                            val key = attr(parser, "key")
                            val value = attr(parser, "value") ?: ""
                            if (key == "plater_id") value.toIntOrNull()?.let { plate = it }
                            if (inInstance && key == "object_id") obj = value.trim()
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    when (parser.name.substringAfter(':')) {
                        "model_instance" -> {
                            if (obj.isNotEmpty() && plate > 0) map.putIfAbsent(obj, plate)
                            obj = ""
                            inInstance = false
                        }
                    }
                }
                ev = parser.next()
            }
        }
        return map
    }

    private fun parseModelFile(
        path: String,
        bytes: ByteArray,
        objects: HashMap<String, Obj>,
        children: HashMap<String, ArrayList<Ref>>,
        items: MutableList<Ref>?
    ) {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        parser.setInput(ByteArrayInputStream(bytes), null)

        var objectId = ""
        var objectName = ""
        var verts = ArrayList<Float>(4096)
        var idx = ArrayList<Int>(8192)
        var unit = 1f
        var ev = parser.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (parser.name.substringAfter(':')) {
                    "model" -> unit = when (attr(parser, "unit")) {
                        "micron" -> 0.001f
                        "centimeter" -> 10f
                        "inch" -> 25.4f
                        "foot" -> 304.8f
                        "meter" -> 1000f
                        else -> 1f
                    }
                    "object" -> {
                        objectId = attr(parser, "id") ?: ""
                        objectName = attr(parser, "name") ?: ""
                        verts = ArrayList(4096)
                        idx = ArrayList(8192)
                    }
                    "vertex" -> {
                        verts.add((attr(parser, "x")?.toFloatOrNull() ?: 0f) * unit)
                        verts.add((attr(parser, "y")?.toFloatOrNull() ?: 0f) * unit)
                        verts.add((attr(parser, "z")?.toFloatOrNull() ?: 0f) * unit)
                    }
                    "triangle" -> {
                        idx.add(attr(parser, "v1")?.toIntOrNull() ?: 0)
                        idx.add(attr(parser, "v2")?.toIntOrNull() ?: 0)
                        idx.add(attr(parser, "v3")?.toIntOrNull() ?: 0)
                    }
                    "item" -> {
                        val oid = attr(parser, "objectid")
                        if (!oid.isNullOrEmpty() && items != null) {
                            items.add(Ref(path, oid, attr(parser, "transform")?.let { parseTransform(it) }))
                        }
                    }
                    "component" -> {
                        val oid = attr(parser, "objectid") ?: ""
                        val p = attr(parser, "path")
                        val target = if (p.isNullOrBlank()) path else resolvePath(path, p)
                        children.getOrPut(k(path, objectId)) { ArrayList() }
                            .add(Ref(target, oid, attr(parser, "transform")?.let { parseTransform(it) }))
                    }
                }
            } else if (ev == XmlPullParser.END_TAG &&
                parser.name.substringAfter(':') == "object" && objectId.isNotEmpty()
            ) {
                objects[k(path, objectId)] = Obj(verts.toFloatArray(), idx.toIntArray(), objectName)
            }
            ev = parser.next()
        }
    }

    private fun attr(p: XmlPullParser, name: String): String? {
        for (i in 0 until p.attributeCount) {
            if (p.getAttributeName(i).substringAfter(':').equals(name, true)) return p.getAttributeValue(i)
        }
        return null
    }

    private fun resolvePath(current: String, ref: String): String {
        val r = ref.replace('\\', '/')
        if (r.startsWith("/")) return r.lowercase()
        val dir = current.substringBeforeLast('/', "")
        return "$dir/$r".replace("//", "/").lowercase()
    }

    private fun parseTransform(s: String): FloatArray? {
        val p = s.trim().split(Regex("\\s+")).mapNotNull { it.toFloatOrNull() }
        return if (p.size < 12) null else p.toFloatArray()
    }

    private fun mulTf(a: FloatArray?, b: FloatArray): FloatArray {
        if (a == null) return b
        val r = FloatArray(12)
        for (row in 0 until 3) for (col in 0 until 3) {
            var s = 0f
            for (kk in 0 until 3) s += a[row * 3 + kk] * b[kk * 3 + col]
            r[row * 3 + col] = s
        }
        for (col in 0 until 3) {
            var s = b[9 + col]
            for (kk in 0 until 3) s += a[9 + kk] * b[kk * 3 + col]
            r[9 + col] = s
        }
        return r
    }
}
