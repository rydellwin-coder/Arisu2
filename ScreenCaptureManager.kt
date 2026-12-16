package com.instant.screentranslator

import android.annotation.SuppressLint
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
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Display
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.nio.ByteBuffer

@Suppress("DEPRECATION")
fun Context.screenMetrics() = DisplayMetrics().also {
    getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(it)
}

class ScreenCaptureManager(
    private val context: Context,
    private val projection: MediaProjection,
    onStopped: () -> Unit,
) {
    private val thread = HandlerThread("screen-capture").apply { start() }
    private val worker = Handler(thread.looper)
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = onStopped()
    }
    private val display: VirtualDisplay

    init {
        // Android 14+: phải đăng ký callback trước, và chỉ được tạo VirtualDisplay MỘT lần.
        projection.registerCallback(callback, Handler(Looper.getMainLooper()))
        val metrics = context.screenMetrics()
        // surface = null: không render khi rảnh, không tốn pin/GPU.
        display = checkNotNull(
            projection.createVirtualDisplay(
                "InstantTranslate", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, null, null, null,
            )
        )
    }

    @SuppressLint("WrongConstant")
    suspend fun capture(): Bitmap {
        val metrics = context.screenMetrics()
        display.resize(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi)
        val reader = ImageReader.newInstance(
            metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2
        )
        try {
            return withTimeout(3000) {
                suspendCancellableCoroutine { continuation ->
                    reader.setOnImageAvailableListener({ source ->
                        val image = runCatching { source.acquireLatestImage() }.getOrNull()
                        image?.use {
                            if (continuation.isActive) {
                                continuation.resumeWith(runCatching { it.toBitmap() })
                            }
                        }
                    }, worker)
                    display.setSurface(reader.surface)
                }
            }
        } finally {
            display.setSurface(null)
            reader.setOnImageAvailableListener(null, null)
            reader.close()
        }
    }

    private fun Image.toBitmap(): Bitmap {
        val plane = planes[0]
        val stride = plane.rowStride / plane.pixelStride
        val bytes = ByteArray(plane.rowStride * height)
        val buffer = plane.buffer
        // Một số máy không đệm hàng cuối, nên chép qua mảng đủ kích thước.
        buffer.get(bytes, 0, minOf(buffer.remaining(), bytes.size))
        val padded = Bitmap.createBitmap(stride, height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
        return if (stride == width) padded
        else Bitmap.createBitmap(padded, 0, 0, width, height).also { padded.recycle() }
    }

    fun release() {
        projection.unregisterCallback(callback)
        display.release()
        projection.stop()
        thread.quitSafely()
    }
}
