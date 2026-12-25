package com.example.gameai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** scale переводит координаты ответа модели в координаты экрана. */
data class Frame(val text: String?, val jpeg: String?, val w: Int, val h: Int, val scale: Float)

class ScreenCaptureManager(private val context: Context, private val projection: MediaProjection) {
    private val thread = HandlerThread("capture").apply { start() }
    private val handler = Handler(thread.looper)
    private val ocr = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var last: Image? = null

    private fun metrics() = DisplayMetrics().also {
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
    }

    /** Вызывать только после projection.registerCallback. Также обрабатывает поворот. */
    fun resize() = handler.post {
        val m = metrics()
        if (reader?.width == m.widthPixels && reader?.height == m.heightPixels) return@post
        last?.close(); last = null
        val r = ImageReader.newInstance(m.widthPixels, m.heightPixels, PixelFormat.RGBA_8888, 3)
        r.setOnImageAvailableListener({ src ->
            src.acquireLatestImage()?.let { last?.close(); last = it }
        }, handler)
        val d = display
        if (d == null) {
            display = projection.createVirtualDisplay("cap", m.widthPixels, m.heightPixels, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler)
        } else {
            d.resize(m.widthPixels, m.heightPixels, m.densityDpi); d.surface = r.surface
        }
        reader?.close(); reader = r
    }

    private suspend fun bitmap(): Bitmap = suspendCancellableCoroutine { c ->
        handler.post {
            try {
                val img = last ?: error("Кадр ещё не получен, повторите")
                val plane = img.planes[0]
                plane.buffer.rewind()
                val full = Bitmap.createBitmap(plane.rowStride / plane.pixelStride, img.height, Bitmap.Config.ARGB_8888)
                full.copyPixelsFromBuffer(plane.buffer)
                c.resume(Bitmap.createBitmap(full, 0, 0, img.width, img.height))
            } catch (e: Exception) { c.resumeWithException(e) }
        }
    }

    suspend fun capture(vision: Boolean): Frame {
        val bmp = bitmap()
        if (vision) {
            val h = bmp.height * 720 / bmp.width
            val small = Bitmap.createScaledBitmap(bmp, 720, h, true)
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, 75, out)
            return Frame(null, Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP), 720, h, bmp.width / 720f)
        }
        val text = suspendCancellableCoroutine { c ->
            ocr.process(InputImage.fromBitmap(bmp, 0))
                .addOnSuccessListener { res ->
                    c.resume(res.textBlocks.flatMap { it.lines }.take(150).joinToString("\n") {
                        val b = it.boundingBox
                        "\"${it.text}\" (${b?.centerX()},${b?.centerY()})"
                    })
                }
                .addOnFailureListener { c.resumeWithException(it) }
        }
        return Frame(text, null, bmp.width, bmp.height, 1f)
    }

    fun release() {
        handler.post {
            display?.release(); last?.close(); reader?.close(); ocr.close()
            thread.quitSafely()
        }
    }
}
