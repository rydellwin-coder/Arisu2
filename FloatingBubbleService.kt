package com.instant.screentranslator

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.math.hypot

class FloatingBubbleService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var windowManager: WindowManager
    private lateinit var processor: OcrTranslationProcessor
    private var capture: ScreenCaptureManager? = null
    private var bubble: TextView? = null
    private var overlay: OverlayView? = null
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WindowManager::class.java)
        processor = OcrTranslationProcessor(SettingsRepository(this))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
        } else if (intent != null && capture == null) {
            startSession(intent)
        }
        return START_NOT_STICKY // token MediaProjection không dùng lại được
    }

    private fun startSession(intent: Intent) {
        try {
            startInForeground() // Android 14+: phải chạy trước getMediaProjection
            val data = checkNotNull(IntentCompat.getParcelableExtra(intent, EXTRA_DATA, Intent::class.java))
            val projection = checkNotNull(
                getSystemService(MediaProjectionManager::class.java)
                    .getMediaProjection(intent.getIntExtra(EXTRA_CODE, 0), data)
            )
            capture = ScreenCaptureManager(this, projection) {
                toast("Đã dừng chụp màn hình, mở app để bật lại")
                stopSelf()
            }
            showBubble()
            runningState.value = true
        } catch (e: Exception) {
            toast("Không khởi động được: ${e.message}")
            stopSelf()
        }
    }

    private fun startInForeground() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Bong bóng dịch", NotificationManager.IMPORTANCE_LOW)
        )
        val stop = PendingIntent.getService(
            this, 0, Intent(this, FloatingBubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("InstantScreenTranslator đang chạy")
            .setContentText("Chạm bong bóng để dịch màn hình")
            .addAction(0, "Tắt", stop)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(
            this, 1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        )
    }

    @SuppressLint("ClickableViewAccessibility", "SetTextI18n")
    private fun showBubble() {
        val size = dp(56)
        val params = overlayParams(size, size).apply { y = dp(160) }
        val view = TextView(this).apply {
            text = "Dịch"
            contentDescription = "Dịch màn hình"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.rgb(21, 101, 192))
                setStroke(dp(2), Color.WHITE)
            }
            setOnClickListener { translateScreen() }
        }

        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false
        view.setOnTouchListener { v, event ->
            val dx = event.rawX - downX
            val dy = event.rawY - downY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    downX = event.rawX
                    downY = event.rawY
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> if (dragging || hypot(dx, dy) > slop) {
                    dragging = true
                    val screen = screenMetrics()
                    params.x = (startX + dx.toInt()).coerceIn(0, screen.widthPixels - size)
                    params.y = (startY + dy.toInt()).coerceIn(0, screen.heightPixels - size)
                    windowManager.updateViewLayout(v, params)
                }
                MotionEvent.ACTION_UP -> if (!dragging) v.performClick()
            }
            true
        }
        windowManager.addView(view, params)
        bubble = view
    }

    @SuppressLint("SetTextI18n")
    private fun translateScreen() {
        val view = bubble ?: return
        val screen = capture ?: return
        if (job?.isActive == true) return
        hideOverlay()
        job = scope.launch {
            try {
                view.visibility = View.INVISIBLE // không chụp dính bong bóng
                delay(150)
                val bitmap = screen.capture()
                view.visibility = View.VISIBLE
                view.text = "…"
                val result = processor.process(bitmap)
                bitmap.recycle()
                result.warning?.let(::toast)
                if (result.blocks.isEmpty()) toast("Không thấy chữ tiếng Anh")
                else showOverlay(result.blocks)
            } catch (e: TimeoutCancellationException) {
                toast("Không chụp được màn hình, hãy thử lại")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Lỗi: ${e.message}")
            } finally {
                view.visibility = View.VISIBLE
                view.text = "Dịch"
            }
        }
    }

    private fun showOverlay(blocks: List<TranslatedBlock>) {
        hideOverlay()
        val screen = screenMetrics()
        val params = overlayParams(screen.widthPixels, screen.heightPixels).apply {
            this.flags = this.flags or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
        }
        overlay = OverlayView(this, blocks, ::hideOverlay).also { windowManager.addView(it, params) }
    }

    private fun hideOverlay() {
        overlay?.let { windowManager.removeView(it) }
        overlay = null
    }

    private fun overlayParams(width: Int, height: Int) = WindowManager.LayoutParams(
        width, height,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        hideOverlay() // xoay màn hình làm tọa độ cũ sai
    }

    override fun onDestroy() {
        scope.cancel()
        hideOverlay()
        bubble?.let { windowManager.removeView(it) }
        bubble = null
        capture?.release()
        capture = null
        processor.close()
        runningState.value = false
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "stop"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val CHANNEL = "bubble"
        private val runningState = MutableStateFlow(false)
        val running = runningState.asStateFlow()

        fun intent(context: Context, code: Int, data: Intent): Intent =
            Intent(context, FloatingBubbleService::class.java)
                .putExtra(EXTRA_CODE, code)
                .putExtra(EXTRA_DATA, data)
    }
}
