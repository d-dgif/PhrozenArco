package com.arco.handy

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.PixelCopy
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.widget.FrameLayout

/**
 * 官方云实时画面（TUTK/Kalay P2P）的渲染视图。
 * 结构和官方 PhrozenGO 的 PhrozenTutkView 一致：
 *   - H.264/H.265 走 MediaCodec 直接输出到 SurfaceView 的 Surface；
 *   - 如果打印机推的是 MJPEG，则切换成 TextureView，用 Canvas 逐帧画 Bitmap；
 *   - 截图：H.264 模式用 PixelCopy 抓 SurfaceView，MJPEG 模式直接取 TextureView 的 Bitmap。
 */
class TutkCamView(context: Context) : FrameLayout(context) {
    val surfaceView: SurfaceView
    val textureView: TextureView

    @Volatile var surface: Surface? = null
        private set
    @Volatile var surfaceReady = false
        private set
    @Volatile var textureReady = false
        private set
    @Volatile var usingMjpegTarget = false
        private set

    var mjpegWidth = 1280
    var mjpegHeight = 720
    var rotateDegree = 0
    private val main = Handler(Looper.getMainLooper())

    init {
        surfaceView = SurfaceView(context)
        surfaceView.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surface = holder.surface
                surfaceReady = true
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                surface = null
            }
        })
        addView(surfaceView)

        textureView = TextureView(context)
        textureView.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        textureView.visibility = GONE
        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                applyMjpegTransform(surface)
                textureReady = true
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                textureReady = false
                return true
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                applyMjpegTransform(surface)
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }
        addView(textureView)
    }

    private fun applyMjpegTransform(surface: SurfaceTexture) {
        if (mjpegWidth > 0 && mjpegHeight > 0) surface.setDefaultBufferSize(mjpegWidth, mjpegHeight)
        val w = textureView.width.toFloat()
        val h = textureView.height.toFloat()
        val fw = mjpegWidth.toFloat()
        val fh = mjpegHeight.toFloat()
        if (w <= 0f || h <= 0f || fw <= 0f || fh <= 0f) return
        val viewRatio = w / h
        val videoRatio = fw / fh
        val m = Matrix()
        if (videoRatio > viewRatio) {
            val s = viewRatio / videoRatio
            m.setScale(1f, s)
            m.postTranslate(0f, (1f - s) * h / 2f)
        } else {
            val s = videoRatio / viewRatio
            m.setScale(s, 1f)
            m.postTranslate((1f - s) * w / 2f, 0f)
        }
        textureView.setTransform(m)
    }

    /** 打印机推的是 MJPEG：切到 TextureView 画布渲染 */
    fun switchToMjpegTarget() {
        if (usingMjpegTarget) return
        usingMjpegTarget = true
        main.post {
            surfaceView.visibility = GONE
            textureView.visibility = VISIBLE
            val st = textureView.surfaceTexture
            if (st != null) {
                applyMjpegTransform(st)
                textureReady = true
            }
        }
    }

    /** 把一帧 MJPEG Bitmap 画到 TextureView 上（主线程） */
    fun drawMjpegFrame(bmp: Bitmap) {
        try {
            val canvas: Canvas = textureView.lockCanvas(null) ?: run { bmp.recycle(); return }
            try {
                canvas.drawColor(0xFF000000.toInt())
                val vw = canvas.width.toFloat()
                val vh = canvas.height.toFloat()
                val bw = bmp.width.toFloat()
                val bh = bmp.height.toFloat()
                val scale = Math.min(vw / bw, vh / bh)
                val dx = (vw - bw * scale) / 2f
                val dy = (vh - bh * scale) / 2f
                val m = Matrix()
                if (rotateDegree != 0) m.postRotate(rotateDegree.toFloat(), bw / 2f, bh / 2f)
                m.postScale(scale, scale)
                m.postTranslate(dx, dy)
                val p = Paint()
                p.isAntiAlias = true
                p.isFilterBitmap = true
                canvas.drawBitmap(bmp, m, p)
            } finally {
                textureView.unlockCanvasAndPost(canvas)
            }
        } catch (_: Throwable) {
        } finally {
            try { bmp.recycle() } catch (_: Throwable) {}
        }
    }

    /** 截图：回调在主线程；失败时 bitmap 为 null，err 给原因 */
    fun capture(cb: (Bitmap?, String?) -> Unit) {
        if (usingMjpegTarget) {
            try {
                val b = textureView.bitmap
                if (b == null) cb(null, "画面还没出来，稍等再试")
                else cb(b, null)
            } catch (e: Throwable) {
                cb(null, e.message ?: "截图失败")
            }
            return
        }
        if (!surfaceReady || surface == null) {
            cb(null, "画面还没连接")
            return
        }
        try {
            val w = surfaceView.width
            val h = surfaceView.height
            if (w <= 0 || h <= 0) {
                cb(null, "画面尺寸异常")
                return
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                PixelCopy.request(surfaceView, bmp, { result: Int ->
                    if (result == PixelCopy.SUCCESS) cb(bmp, null)
                    else {
                        try { bmp.recycle() } catch (_: Throwable) {}
                        cb(null, "截图失败（PixelCopy=$result）")
                    }
                }, main)
            } else {
                cb(null, "系统版本过低，不支持截图")
            }
        } catch (e: Throwable) {
            cb(null, e.message ?: "截图失败")
        }
    }

    fun release() {
        try {
            textureView.surfaceTextureListener = null
        } catch (_: Throwable) {
        }
        surfaceReady = false
        textureReady = false
        surface = null
    }
}