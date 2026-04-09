package com.example.recoding

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationCompat

class FloatingRecordingService : Service() {

    companion object {
        private const val CHANNEL_ID = "floating_service_channel"
        private const val NOTIFICATION_ID = 2001
        const val ACTION_SHOW = "ACTION_SHOW_FLOATING"
        const val ACTION_HIDE = "ACTION_HIDE_FLOATING"

        // 녹화 상태 브로드캐스트 (ScreenRecordingService → FloatingRecordingService)
        const val ACTION_RECORDING_STATE = "com.example.recoding.RECORDING_STATE"
        const val EXTRA_IS_RECORDING = "EXTRA_IS_RECORDING"

        var instance: FloatingRecordingService? = null
    }

    private var windowManager: WindowManager? = null
    private var floatingButton: View? = null
    private var isVisible = false
    private val handler = Handler(Looper.getMainLooper())

    // 브로드캐스트로 녹화 상태 수신
    private val recordingStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_RECORDING_STATE) {
                val recording = intent.getBooleanExtra(EXTRA_IS_RECORDING, false)
                updateButtonState(recording)
            }
        }
    }

    // 버튼 상태 폴링 (브로드캐스트 누락 방지 백업)
    private val pollRunnable = object : Runnable {
        override fun run() {
            updateButtonState(ScreenRecordingService.isRecording)
            handler.postDelayed(this, 1000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        createFloatingButton()

        // 브로드캐스트 수신 등록
        val filter = IntentFilter(ACTION_RECORDING_STATE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(recordingStateReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(recordingStateReceiver, filter)
        }

        // 폴링 시작 (백업용)
        handler.postDelayed(pollRunnable, 1000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_SHOW -> showButton()
            ACTION_HIDE -> hideButton()
        }
        return START_NOT_STICKY
    }

    private fun createFloatingButton() {
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = 16
            y = 200
        }

        val button = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_play)
            setBackgroundColor(0xCC_FF0000.toInt())
            setPadding(28, 28, 28, 28)
            alpha = 0.9f
        }

        var initialX = 0; var initialY = 0
        var initialTouchX = 0f; var initialTouchY = 0f
        var isDragging = false

        button.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x; initialY = params.y
                    initialTouchX = event.rawX; initialTouchY = event.rawY
                    isDragging = false; false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (initialTouchX - event.rawX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (Math.abs(dx) > 10 || Math.abs(dy) > 10) {
                        isDragging = true
                        params.x = initialX + dx
                        params.y = initialY + dy
                        windowManager?.updateViewLayout(view, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) view.performClick()
                    false
                }
                else -> false
            }
        }

        button.setOnClickListener {
            if (ScreenRecordingService.isRecording) {
                // 녹화 중지
                startService(Intent(this, ScreenRecordingService::class.java).apply {
                    action = ScreenRecordingService.ACTION_STOP
                })
            } else {
                // Step 1: FGS 먼저 시작 (Android 14+ 요구사항)
                startForegroundService(
                    Intent(this, ScreenRecordingService::class.java).apply {
                        action = ScreenRecordingService.ACTION_PREPARE
                    }
                )
                // Step 2: 권한 다이얼로그 (FGS 시작과 거의 동시 — 같은 프로세스라 빠름)
                startActivity(
                    Intent(this, RecordingPermissionActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                )
            }
        }

        floatingButton = button
        windowManager?.addView(button, params)
        hideButton()
    }

    fun updateRecordingState(isRecording: Boolean) {
        updateButtonState(isRecording)
    }

    private fun updateButtonState(isRecording: Boolean) {
        val btn = floatingButton as? ImageButton ?: return
        btn.post {
            if (isRecording) {
                btn.setImageResource(android.R.drawable.ic_media_pause)
                btn.setBackgroundColor(0xCC_00AA44.toInt()) // 초록
            } else {
                btn.setImageResource(android.R.drawable.ic_media_play)
                btn.setBackgroundColor(0xCC_FF0000.toInt()) // 빨강
            }
        }
    }

    fun showButton() {
        if (!isVisible) {
            floatingButton?.visibility = View.VISIBLE
            isVisible = true
        }
    }

    fun hideButton() {
        if (isVisible) {
            floatingButton?.visibility = View.GONE
            isVisible = false
        }
    }

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "플로팅 녹화 버튼", NotificationManager.IMPORTANCE_MIN)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("YouTube 녹화 대기")
            .setContentText("YouTube 실행 시 녹화 버튼이 표시됩니다")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        try { unregisterReceiver(recordingStateReceiver) } catch (e: Exception) { /* ignore */ }
        floatingButton?.let { windowManager?.removeView(it) }
        floatingButton = null
        instance = null
        super.onDestroy()
    }
}
