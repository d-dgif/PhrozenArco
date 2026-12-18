package com.arco.slicer

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** GPU 渲染时和界面共享的场景数据 */
class GlScene {
    var camera: Camera = Camera()
    var objects: List<PlateObject> = emptyList()
    var selectedId: Int = -1
    var gcode: GcodeModel? = null
    var layerIndex: Int = 0
    var preview: Boolean = false
    /** true = 实体预览（整块模型，按高度渐变上色）；false = 走线预览 */
    var solidPreview: Boolean = true
    var solidVersion: Int = 0
    var geometryVersion: Int = 0
    var gcodeVersion: Int = 0
    var onPick: ((Int) -> Unit)? = null
    var onDrag: ((Int, Float, Float) -> Unit)? = null
    var onCamChange: (() -> Unit)? = null
}

private const val VS = """
#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec4 aColor;
uniform mat4 uMvp;
uniform mat4 uModel;
out vec3 vWorld;
out vec4 vColor;
void main() {
    vec4 wp = uModel * vec4(aPos, 1.0);
    vWorld = wp.xyz;
    vColor = aColor;
    gl_Position = uMvp * vec4(aPos, 1.0);
}
"""

private const val FS = """
#version 300 es
precision mediump float;
in vec3 vWorld;
in vec4 vColor;
uniform vec4 uColor;
uniform int uUseVertexColor;
uniform float uCutZ;      // 实体预览按层截断：高于该高度的像素直接丢弃
out vec4 fragColor;
void main() {
    if (vWorld.z > uCutZ) discard;
    vec3 n = normalize(cross(dFdx(vWorld), dFdy(vWorld)));
    vec3 l = normalize(vec3(-0.38, -0.52, 0.76));
    float d = abs(dot(n, l));
    float shade = 0.34 + 0.66 * d;
    vec4 c = (uUseVertexColor == 1) ? vColor : uColor;
    fragColor = (uUseVertexColor == 1) ? c : vec4(c.rgb * shade, c.a);
}
"""

/** 走线预览专用：一条线段一个实例，顶点在 VS 里按线宽展开，内存只占 16 字节/段 */
private const val VS_G = """
#version 300 es
layout(location = 0) in vec3 aP0;
layout(location = 1) in vec3 aP1;
layout(location = 2) in vec4 aColor;
uniform mat4 uMvp;
uniform float uUnit;
uniform float uHalfW;
uniform float uGap;
out vec4 vC;
out float vDepth;
void main() {
    vec3 p0 = aP0 * uUnit;
    vec3 p1 = aP1 * uUnit;
    int i = gl_VertexID;
    vec2 d = p1.xy - p0.xy;
    float len = length(d);
    vec2 n = len > 0.00001 ? (vec2(-d.y, d.x) / len) * uHalfW : vec2(0.0);
    vec3 pos;
    if (i < 6) {
        // 水平方向的实心带（这一层的实际走线宽度）
        if (i == 0) pos = vec3(p0.x + n.x, p0.y + n.y, p0.z);
        else if (i == 1) pos = vec3(p0.x - n.x, p0.y - n.y, p0.z);
        else if (i == 2) pos = vec3(p1.x + n.x, p1.y + n.y, p1.z);
        else if (i == 3) pos = vec3(p1.x + n.x, p1.y + n.y, p1.z);
        else if (i == 4) pos = vec3(p0.x - n.x, p0.y - n.y, p0.z);
        else pos = vec3(p1.x - n.x, p1.y - n.y, p1.z);
    } else {
        // 竖直方向补一条到下一采样层，层间距再大也不会看到缝、不会只显示一半
        int j = i - 6;
        if (j == 0) pos = p0;
        else if (j == 1) pos = p1;
        else if (j == 2) pos = vec3(p1.xy, p1.z + uGap);
        else if (j == 3) pos = vec3(p1.xy, p1.z + uGap);
        else if (j == 4) pos = p0;
        else pos = vec3(p0.xy, p0.z + uGap);
    }
    vC = aColor;
    vec4 cp = uMvp * vec4(pos, 1.0);
    vDepth = cp.w;
    gl_Position = cp;
}
"""

private const val FS_G = """
#version 300 es
precision mediump float;
in vec4 vC;
in float vDepth;
out vec4 fragColor;
void main() {
    // 远处稍压暗，走线才有立体感、不会看成一整块平片
    float k = clamp((vDepth - 260.0) / 520.0, 0.0, 1.0);
    fragColor = vec4(vC.rgb * (1.0 - 0.34 * k), vC.a);
}
"""

class GlRender(private val scene: GlScene) : GLSurfaceView.Renderer {

    private var program = 0
    private var uMvp = 0
    private var uModel = 0
    private var uColor = 0
    private var uUseVertexColor = 0
    private var uCutZ = 0

    private var mvp = FloatArray(16)
    private var model = FloatArray(16)
    private var vp = FloatArray(16)

    private var gridVbo = 0
    private var gridCount = 0
    private var bedVbo = 0

    private var builtVersion = -1
    private var builtGcodeVersion = -1
    private val objectVbo = HashMap<Int, IntArray>() // id -> [vbo, vertexCount]

    private var solidVbo = 0
    private var solidCount = 0
    private var builtSolidVersion = -1

    private var supportVbo = 0
    private var supportLayerStart = IntArray(0)

    private var progG = 0
    private var gMvp = 0
    private var gUnit = 0
    private var gHalfW = 0
    private var gGap = 0

    private var gcodeVbo = 0
    private var gcodeLayerStart = IntArray(0)   // 每层累计「线段实例数」
    private var gcodeSegments = 0
    private var gcodeGap = 0.2f

    private val palette = intArrayOf(
        0xFFB9603A.toInt(), 0xFFA85A48.toInt(), 0xFFC08048.toInt(), 0xFF9E6B52.toInt(),
        0xFFB07B5C.toInt(), 0xFF8F5C3E.toInt(), 0xFFC08A6A.toInt(), 0xFFA07050.toInt()
    )

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        program = buildProgram()
        uMvp = GLES30.glGetUniformLocation(program, "uMvp")
        uModel = GLES30.glGetUniformLocation(program, "uModel")
        uColor = GLES30.glGetUniformLocation(program, "uColor")
        uUseVertexColor = GLES30.glGetUniformLocation(program, "uUseVertexColor")
        uCutZ = GLES30.glGetUniformLocation(program, "uCutZ")
        progG = buildProgram(VS_G, FS_G)
        gMvp = GLES30.glGetUniformLocation(progG, "uMvp")
        gUnit = GLES30.glGetUniformLocation(progG, "uUnit")
        gHalfW = GLES30.glGetUniformLocation(progG, "uHalfW")
        gGap = GLES30.glGetUniformLocation(progG, "uGap")
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        buildGrid()
        buildBed()
        builtVersion = -1
        builtGcodeVersion = -1
    }

    private var vw = 1
    private var vh = 1

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        vw = width.coerceAtLeast(1)
        vh = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, vw, vh)
    }

    override fun onDrawFrame(gl: GL10?) {
        // 每次绘制都按当前主题取色，换配色后 requestRender 一帧就生效
        val th = Themes.current
        val bgc = colorOf(th.bg)
        GLES30.glClearColor(bgc[0], bgc[1], bgc[2], 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val w = vw
        val h = vh
        GLES30.glViewport(0, 0, w, h)
        vp = GlMath.mvp(scene.camera, w, h)

        GLES30.glUseProgram(program)
        GLES30.glUniform1i(uUseVertexColor, 0)
        GLES30.glUniform1f(uCutZ, 1.0e6f)

        // 床面（实体填充，和模型拉开对比）
        if (bedVbo != 0) {
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
            GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
            val bc = colorOf(th.bed)
            GLES30.glUniform4f(uColor, bc[0], bc[1], bc[2], 1f)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bedVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glDisableVertexAttribArray(1)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }

        // 床面网格
        if (gridCount > 0) {
            Matrix.setIdentityM(model, 0)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
            GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
            val gc = colorOf(th.grid)
            GLES30.glUniform4f(uColor, gc[0], gc[1], gc[2], 1f)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gridVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glDisableVertexAttribArray(1)
            GLES30.glDrawArrays(GLES30.GL_LINES, 0, gridCount)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        }

        if (scene.preview && scene.gcode != null) {
            if (scene.solidPreview) drawSolidPreview() else drawGcode()
        } else {
            drawObjects()
        }
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun drawObjects() {
        if (builtVersion != scene.geometryVersion) rebuildObjects()
        GLES30.glUniform1i(uUseVertexColor, 0)
        val objects = scene.objects
        for ((i, o) in objects.withIndex()) {
            val buf = objectVbo[o.id] ?: continue
            val vbo = buf[0]
            val count = buf[1]
            Matrix.setIdentityM(model, 0)
            Matrix.translateM(model, 0, o.x, o.y, 0f)
            Matrix.rotateM(model, 0, o.rotation, 0f, 0f, 1f)
            Matrix.scaleM(model, 0, o.scale, o.scale, o.scale)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
            GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
            val c = if (o.id == scene.selectedId) 0xFFE8783C.toInt() else palette[i % palette.size]
            GLES30.glUniform4f(
                uColor,
                ((c shr 16 and 0xFF) / 255f),
                ((c shr 8 and 0xFF) / 255f),
                ((c and 0xFF) / 255f),
                1f
            )
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 12, 0)
            GLES30.glDisableVertexAttribArray(1)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /** 实体预览：整个模型的三角面片，按 Z 高度做橙色渐变，看着就是一块完整的模型 */
    private fun drawSolidPreview() {
        if (builtSolidVersion != scene.solidVersion) rebuildSolidPreview()
        val g = scene.gcode
        if (g != null && g.layers.isNotEmpty()) {
            val li = scene.layerIndex.coerceIn(0, g.layers.size - 1)
            GLES30.glUniform1f(uCutZ, g.layers[li].z + 0.01f)
        }
        if (solidVbo == 0 || solidCount == 0) return
        GLES30.glUniform1i(uUseVertexColor, 1)
        Matrix.setIdentityM(model, 0)
        Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, solidVbo)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_UNSIGNED_BYTE, true, 16, 12)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, solidCount)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        drawSupport()
    }

    /** 支撑单独画成稍宽的绿色实体带，实体预览里也能看到支撑 */
    private fun drawSupport() {
        if (builtGcodeVersion != scene.gcodeVersion) rebuildGcode()
        if (supportVbo == 0 || supportLayerStart.size < 2) return
        val maxLayer = scene.layerIndex.coerceIn(0, supportLayerStart.size - 2)
        val count = supportLayerStart[maxLayer + 1]
        if (count <= 0) return
        GLES30.glUniform1i(uUseVertexColor, 1)
        Matrix.setIdentityM(model, 0)
        Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        GLES30.glUniformMatrix4fv(uMvp, 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(uModel, 1, false, model, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, supportVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_UNSIGNED_BYTE, true, 16, 12)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun rebuildSolidPreview() {
        if (solidVbo != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(solidVbo), 0)
            solidVbo = 0
            solidCount = 0
        }
        val objs = scene.objects
        if (objs.isEmpty()) {
            builtSolidVersion = scene.solidVersion
            return
        }
        var maxZ = 0.01f
        for (o in objs) maxZ = kotlin.math.max(maxZ, o.height)
        var total = 0
        for (o in objs) total += o.part.count
        if (total <= 0) {
            builtSolidVersion = scene.solidVersion
            return
        }
        val buf = ByteBuffer.allocateDirect(total * 3 * 16).order(ByteOrder.LITTLE_ENDIAN)
        // 高度渐变：底部深橙 -> 顶部浅金
        val r0 = 0xC7; val g0 = 0x45; val b0 = 0x1A
        val r1 = 0xFF; val g1 = 0xD2; val b1 = 0x9B
        for (o in objs) {
            val c = kotlin.math.cos(Math.toRadians(o.rotation.toDouble())).toFloat()
            val sn = kotlin.math.sin(Math.toRadians(o.rotation.toDouble())).toFloat()
            val sc = o.scale
            val tris = o.part.tris
            for (t in 0 until o.part.count) {
                val b = t * 9
                for (k in 0 until 3) {
                    val x = tris[b + k * 3] * sc
                    val y = tris[b + k * 3 + 1] * sc
                    val z = tris[b + k * 3 + 2] * sc
                    val wx = x * c - y * sn + o.x
                    val wy = x * sn + y * c + o.y
                    val f = (z / maxZ).coerceIn(0f, 1f)
                    buf.putFloat(wx); buf.putFloat(wy); buf.putFloat(z)
                    buf.put((r0 + (r1 - r0) * f).toInt().toByte())
                    buf.put((g0 + (g1 - g0) * f).toInt().toByte())
                    buf.put((b0 + (b1 - b0) * f).toInt().toByte())
                    buf.put(0xFF.toByte())
                }
            }
        }
        buf.position(0)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        solidVbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, solidVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, total * 3 * 16, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        solidCount = total * 3
        builtSolidVersion = scene.solidVersion
    }

    private fun drawGcode() {
        if (builtGcodeVersion != scene.gcodeVersion) rebuildGcode()
        if (gcodeVbo == 0 || gcodeLayerStart.size < 2) return
        val maxLayer = scene.layerIndex.coerceIn(0, gcodeLayerStart.size - 2)
        val count = gcodeLayerStart[maxLayer + 1]
        if (count <= 0) return
        GLES30.glUseProgram(progG)
        Matrix.setIdentityM(model, 0)
        Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        GLES30.glUniformMatrix4fv(gMvp, 1, false, mvp, 0)
        GLES30.glUniform1f(gUnit, 0.01f)
        GLES30.glUniform1f(gHalfW, 0.26f)
        GLES30.glUniform1f(gGap, gcodeGap)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gcodeVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_SHORT, false, 16, 0)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_SHORT, false, 16, 6)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_UNSIGNED_BYTE, true, 16, 12)
        GLES30.glVertexAttribDivisor(0, 1)
        GLES30.glVertexAttribDivisor(1, 1)
        GLES30.glVertexAttribDivisor(2, 1)
        GLES30.glDrawArraysInstanced(GLES30.GL_TRIANGLES, 0, 12, count)
        GLES30.glVertexAttribDivisor(0, 0)
        GLES30.glVertexAttribDivisor(1, 0)
        GLES30.glVertexAttribDivisor(2, 0)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glUseProgram(program)
        GLES30.glUniform1f(uCutZ, 1.0e6f)
    }

    private fun rebuildObjects() {
        for ((_, v) in objectVbo) {
            if (v[0] != 0) GLES30.glDeleteBuffers(1, intArrayOf(v[0]), 0)
        }
        objectVbo.clear()
        val ids = IntArray(1)
        for (o in scene.objects) {
            val tris = o.part.tris
            if (tris.isEmpty()) continue
            val data = FloatBuffer.wrap(tris)
            GLES30.glGenBuffers(1, ids, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER,
                tris.size * 4,
                data,
                GLES30.GL_STATIC_DRAW
            )
            objectVbo[o.id] = intArrayOf(ids[0], tris.size / 3)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        builtVersion = scene.geometryVersion
    }

    /**
     * G-code 预览：一条线段一个实例，顶点在着色器里按线宽展开成实心带。
     * 每段只占 16 字节（坐标压成 0.01mm 的 short），所以 160 万段也能全部画出来，不再隔层抽样、不再缺段。
     * 画之前先把同向连续的短段合并，段数通常能少一半以上，观感不变。
     */
    private fun rebuildGcode() {
        val g = scene.gcode
        if (gcodeVbo != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(gcodeVbo), 0)
            gcodeVbo = 0
        }
        if (supportVbo != 0) {
            GLES30.glDeleteBuffers(1, intArrayOf(supportVbo), 0)
            supportVbo = 0
        }
        supportLayerStart = IntArray(0)
        if (g == null || g.layers.isEmpty()) {
            gcodeLayerStart = IntArray(0)
            builtGcodeVersion = scene.gcodeVersion
            return
        }

        // 先算每层合并后的段数，再按实例预算决定抽稀步长（保留全部层，只是每层少画几段）
        val perLayer = IntArray(g.layers.size)
        var raw = 0
        for ((li, l) in g.layers.withIndex()) {
            perLayer[li] = mergeLayer(l)
            raw += perLayer[li]
        }
        val capSeg = 4_200_000
        val stride = if (raw > capSeg) (raw / capSeg) + 1 else 1
        val starts = IntArray(g.layers.size + 1)
        var total = 0
        for (li in perLayer.indices) {
            starts[li] = total
            total += (perLayer[li] + stride - 1) / stride
        }
        starts[g.layers.size] = total
        if (total == 0) {
            gcodeLayerStart = starts
            builtGcodeVersion = scene.gcodeVersion
            return
        }

        val buf = ByteBuffer.allocateDirect(total * 16).order(ByteOrder.LITTLE_ENDIAN)
        for (l in g.layers) {
            val n = mergeLayer(l)
            var k = 0
            while (k < n) {
                val o = k * 7
                val t = mergeBuf[o + 6].toInt()
                val col = Renderer.modelColor(t)
                buf.putShort((mergeBuf[o] * 100f).toInt().toShort())
                buf.putShort((mergeBuf[o + 1] * 100f).toInt().toShort())
                buf.putShort((mergeBuf[o + 2] * 100f).toInt().toShort())
                buf.putShort((mergeBuf[o + 3] * 100f).toInt().toShort())
                buf.putShort((mergeBuf[o + 4] * 100f).toInt().toShort())
                buf.putShort((mergeBuf[o + 5] * 100f).toInt().toShort())
                buf.put((col shr 16 and 0xFF).toByte())
                buf.put((col shr 8 and 0xFF).toByte())
                buf.put((col and 0xFF).toByte())
                buf.put(0xFF.toByte())
                k += stride
            }
        }
        buf.position(0)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        gcodeVbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gcodeVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, total * 16, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        gcodeLayerStart = starts
        gcodeSegments = total
        buildSupport(g)
        builtGcodeVersion = scene.gcodeVersion
    }

    private var mergeBuf = FloatArray(0)

    /** 把一层的线段合并同向连续段，结果放进 mergeBuf（每条 7 个 float：x0,y0,z0,x1,y1,z1,type） */
    private fun mergeLayer(l: GcodeLayer): Int {
        val need = l.count * 7 + 7
        if (mergeBuf.size < need) mergeBuf = FloatArray(need)
        val b = mergeBuf
        var n = 0
        var has = false
        var x0 = 0f; var y0 = 0f; var z0 = 0f
        var ex = 0f; var ey = 0f
        var t0 = 0
        var dx = 0f; var dy = 0f

        fun flush() {
            if (!has) return
            val o = n * 7
            b[o] = x0; b[o + 1] = y0; b[o + 2] = z0
            b[o + 3] = ex; b[o + 4] = ey; b[o + 5] = z0
            b[o + 6] = t0.toFloat()
            n++
        }

        for (i in 0 until l.count) {
            val t = l.type(i)
            if (t == 5) { flush(); has = false; continue }
            val sx = l.coord(i, 0); val sy = l.coord(i, 1); val sz = l.coord(i, 2)
            val tx = l.coord(i, 3); val ty = l.coord(i, 4)
            val ndx = tx - sx
            val ndy = ty - sy
            val nl = kotlin.math.sqrt(ndx * ndx + ndy * ndy)
            if (nl < 0.0005f) continue
            if (has && t == t0 &&
                kotlin.math.abs(sx - ex) < 0.02f && kotlin.math.abs(sy - ey) < 0.02f
            ) {
                val d0 = kotlin.math.sqrt(dx * dx + dy * dy)
                val cosA = if (d0 < 1e-6f) 0f else (dx * ndx + dy * ndy) / (nl * d0)
                if (cosA > 0.9995f) {
                    ex = tx; ey = ty; dx = ndx / nl; dy = ndy / nl
                    continue
                }
            }
            flush()
            x0 = sx; y0 = sy; z0 = sz; ex = tx; ey = ty
            t0 = t; dx = ndx / nl; dy = ndy / nl; has = true
        }
        flush()
        return n
    }

    /** 支撑带的顶点缓冲：逐层累加，按层号截断绘制 */
    private fun buildSupport(g: GcodeModel) {
        val supStarts = IntArray(g.layers.size + 1)
        var verts = 0
        for ((li, l) in g.layers.withIndex()) {
            supStarts[li] = verts
            var n = 0
            for (i in 0 until l.count) if (l.type(i) == 4) n++
            verts += n * 6
        }
        supStarts[g.layers.size] = verts
        if (verts == 0) {
            supportLayerStart = supStarts
            return
        }
        val buf = ByteBuffer.allocateDirect(verts * 16).order(ByteOrder.LITTLE_ENDIAN)
        val halfW = 0.45f
        val col = Renderer.modelColor(4)
        val r = (col shr 16 and 0xFF).toByte()
        val gg = (col shr 8 and 0xFF).toByte()
        val b = (col and 0xFF).toByte()
        for (l in g.layers) {
            for (i in 0 until l.count) {
                if (l.type(i) != 4) continue
                val x0 = l.coord(i, 0); val y0 = l.coord(i, 1); val z0 = l.coord(i, 2)
                val x1 = l.coord(i, 3); val y1 = l.coord(i, 4)
                val dx = x1 - x0
                val dy = y1 - y0
                val len = kotlin.math.sqrt(dx * dx + dy * dy)
                if (len < 0.0005f) continue
                val nx = -dy / len * halfW
                val ny = dx / len * halfW
                putVertex(buf, x0 + nx, y0 + ny, z0, r, gg, b)
                putVertex(buf, x0 - nx, y0 - ny, z0, r, gg, b)
                putVertex(buf, x1 + nx, y1 + ny, z0, r, gg, b)
                putVertex(buf, x1 + nx, y1 + ny, z0, r, gg, b)
                putVertex(buf, x0 - nx, y0 - ny, z0, r, gg, b)
                putVertex(buf, x1 - nx, y1 - ny, z0, r, gg, b)
            }
        }
        buf.position(0)
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        supportVbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, supportVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, verts * 16, buf, GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        supportLayerStart = supStarts
    }

    private fun putVertex(
        buf: ByteBuffer, x: Float, y: Float, z: Float,
        r: Byte, g: Byte, b: Byte
    ) {
        buf.putFloat(x); buf.putFloat(y); buf.putFloat(z)
        buf.put(r); buf.put(g); buf.put(b); buf.put(0xFF.toByte())
    }

    private fun colorOf(argb: Long): FloatArray = floatArrayOf(
        ((argb shr 16) and 0xFF) / 255f,
        ((argb shr 8) and 0xFF) / 255f,
        (argb and 0xFF) / 255f
    )

    private fun buildBed() {
        val b = GlMath.BED
        val z = -0.06f
        val data = floatArrayOf(
            0f, 0f, z, b, 0f, z, b, b, z,
            0f, 0f, z, b, b, z, 0f, b, z
        )
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        bedVbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bedVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4, FloatBuffer.wrap(data), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun buildGrid() {
        val pts = ArrayList<Float>(4000)
        var g = 0f
        while (g <= GlMath.BED + 0.01f) {
            pts.add(g); pts.add(0f); pts.add(0f)
            pts.add(g); pts.add(GlMath.BED); pts.add(0f)
            pts.add(0f); pts.add(g); pts.add(0f)
            pts.add(GlMath.BED); pts.add(g); pts.add(0f)
            g += 10f
        }
        val data = pts.toFloatArray()
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        gridVbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, gridVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4, FloatBuffer.wrap(data), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        gridCount = data.size / 3
    }

    private fun compile(type: Int, src: String): Int {
        val s = GLES30.glCreateShader(type)
        GLES30.glShaderSource(s, src)
        GLES30.glCompileShader(s)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            android.util.Log.e("ArcoGL", "shader: " + GLES30.glGetShaderInfoLog(s))
            GLES30.glDeleteShader(s)
            return 0
        }
        return s
    }

    private fun buildProgram(vsSrc: String = VS, fsSrc: String = FS): Int {
        val vs = compile(GLES30.GL_VERTEX_SHADER, vsSrc)
        val fs = compile(GLES30.GL_FRAGMENT_SHADER, fsSrc)
        if (vs == 0 || fs == 0) return 0
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            android.util.Log.e("ArcoGL", "link: " + GLES30.glGetProgramInfoLog(p))
            return 0
        }
        return p
    }
}

/** 触摸：按住对象拖 = 挪到床面别处；拖空白 = 转视角；双指 = 缩放/转圈 */
private class GlGestures(
    private val scene: GlScene,
    private val view: GLSurfaceView
) : View.OnTouchListener {

    private var grabbed = -1
    private var dragging = false
    private var lastX = 0f
    private var lastY = 0f
    private var downX = 0f
    private var downY = 0f
    private var lastDist = 0f
    private var lastAngle = 0f

    override fun onTouch(v: View, e: MotionEvent): Boolean {
        val w = v.width.coerceAtLeast(1)
        val h = v.height.coerceAtLeast(1)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                lastX = e.x; lastY = e.y
                downX = e.x; downY = e.y
                grabbed = pick(e.x, e.y, w, h)
                if (grabbed >= 0) scene.onPick?.invoke(grabbed)
                lastDist = 0f
                lastAngle = 0f
                view.requestRender()
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                grabbed = -1
                dragging = true
                if (e.pointerCount >= 2) {
                    lastDist = dist(e)
                    lastAngle = angle(e)
                    lastX = midX(e); lastY = midY(e)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (e.pointerCount >= 2) {
                    val d = dist(e)
                    if (lastDist > 4f && d > 4f) {
                        scene.camera.zoom = (scene.camera.zoom * (d / lastDist)).coerceIn(0.2f, 12f)
                    }
                    var deg = Math.toDegrees((angle(e) - lastAngle).toDouble()).toFloat()
                    if (deg > 180f) deg -= 360f
                    if (deg < -180f) deg += 360f
                    scene.camera.yaw -= deg
                    val mx = midX(e); val my = midY(e)
                    scene.camera.panX += mx - lastX
                    scene.camera.panY += my - lastY
                    lastDist = d
                    lastAngle = angle(e)
                    lastX = mx; lastY = my
                    dragging = true
                    view.requestRender()
                } else {
                    val x = e.x; val y = e.y
                    val dx = x - lastX
                    val dy = y - lastY
                    if (!dragging && (kotlin.math.abs(x - downX) + kotlin.math.abs(y - downY)) > 6f) {
                        dragging = true
                    }
                    if (dragging) {
                        if (grabbed >= 0) {
                            val vp = GlMath.mvp(scene.camera, w, h)
                            val a = GlMath.bedAt(vp, w, h, lastX, lastY)
                            val b = GlMath.bedAt(vp, w, h, x, y)
                            if (a != null && b != null) {
                                scene.onDrag?.invoke(grabbed, b[0] - a[0], b[1] - a[1])
                            }
                        } else {
                            scene.camera.yaw -= dx * 0.32f
                            scene.camera.pitch = (scene.camera.pitch - dy * 0.22f).coerceIn(6f, 86f)
                            scene.onCamChange?.invoke()
                        }
                        view.requestRender()
                    }
                    lastX = x; lastY = y
                }
            }

            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    val hit = pick(e.x, e.y, w, h)
                    scene.onPick?.invoke(hit)
                    view.requestRender()
                }
                grabbed = -1
                dragging = false
            }

            MotionEvent.ACTION_POINTER_UP -> {
                lastX = e.x; lastY = e.y
                lastDist = 0f
                grabbed = -1
            }
        }
        return true
    }

    private fun pick(sx: Float, sy: Float, w: Int, h: Int): Int {
        if (scene.preview || scene.objects.isEmpty()) return -1
        val vp = GlMath.mvp(scene.camera, w, h)
        var best = -1
        var bestScore = Float.MAX_VALUE
        for (o in scene.objects) {
            val p = GlMath.project(vp, w, h, o.x, o.y, o.height * 0.35f) ?: continue
            val radius = kotlin.math.max(28f, kotlin.math.max(o.footprintW, o.footprintH) * 0.5f * unit(w, h))
            val d = kotlin.math.sqrt((sx - p[0]) * (sx - p[0]) + (sy - p[1]) * (sy - p[1]))
            val score = d / radius
            if (score <= 1.2f && score < bestScore) {
                bestScore = score
                best = o.id
            }
        }
        return best
    }

    private fun unit(w: Int, h: Int): Float {
        val dist = 520f / scene.camera.zoom.coerceAtLeast(0.05f)
        val halfH = dist * GlMath.tanHalfFov()
        return h / (2f * halfH)
    }

    private fun dist(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    private fun angle(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        return Math.atan2(
            (e.getY(1) - e.getY(0)).toDouble(),
            (e.getX(1) - e.getX(0)).toDouble()
        ).toFloat()
    }

    private fun midX(e: MotionEvent): Float {
        var s = 0f
        for (i in 0 until e.pointerCount) s += e.getX(i)
        return s / e.pointerCount
    }

    private fun midY(e: MotionEvent): Float {
        var s = 0f
        for (i in 0 until e.pointerCount) s += e.getY(i)
        return s / e.pointerCount
    }
}

/** Compose 里的 GPU 画布；renderKey 变化时才触发重绘，平时不占 CPU */
@Composable
fun GlCanvas(scene: GlScene, renderKey: Any, modifier: Modifier = Modifier) {
    val holder = remember { mutableStateOf<GLSurfaceView?>(null) }
    AndroidView(
        factory = { ctx: Context ->
            GLSurfaceView(ctx).apply {
                setEGLContextClientVersion(3)
                setRenderer(GlRender(scene))
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                setOnTouchListener(GlGestures(scene, this))
                holder.value = this
            }
        },
        modifier = modifier
    )
    LaunchedEffect(renderKey) {
        holder.value?.requestRender()
    }
}
