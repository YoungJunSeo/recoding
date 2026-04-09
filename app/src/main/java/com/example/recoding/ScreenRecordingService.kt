package com.example.recoding

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileDescriptor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ScreenRecordingService : Service() {

    companion object {
        private const val TAG = "SRS"
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "screen_recording_channel"

        const val ACTION_PREPARE = "ACTION_PREPARE"
        const val ACTION_START   = "ACTION_START_RECORDING"
        const val ACTION_STOP   = "ACTION_STOP_RECORDING"
        const val ACTION_CANCEL_PREPARE = "ACTION_CANCEL_PREPARE"

        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_RESULT_DATA = "EXTRA_RESULT_DATA"

        private const val NO_CODE = Int.MIN_VALUE   // RESULT_OK=-1 과 구분

        @Volatile var isRecording = false
        var currentOutputFile: String? = null
    }

    private var mediaProjection: MediaProjection? = null
    private var mediaRecorder: MediaRecorder? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorderStarted = false
    private var isPrepared = false

    // Android 10+ 저장용
    private var mediaStoreUri: Uri? = null
    private var mediaStorePfd: ParcelFileDescriptor? = null
    // Android 9 이하 저장용
    private var legacyFilePath: String? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.d(TAG, "MediaProjection.onStop()")
            mainHandler.post { safeStop(stopService = true) }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "action=${intent?.action}")
        when (intent?.action) {
            ACTION_PREPARE -> {
                if (isRecording) return START_NOT_STICKY
                startForeground(NOTIFICATION_ID, buildNotification("화면 녹화 준비 중..."))
                isPrepared = true
            }
            ACTION_START -> {
                if (!isPrepared) startForeground(NOTIFICATION_ID, buildNotification("녹화 시작 중..."))
                val code = intent.getIntExtra(EXTRA_RESULT_CODE, NO_CODE)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)

                if (code == NO_CODE || data == null) {
                    Log.e(TAG, "No result data")
                    showToast("화면 녹화 권한 정보가 없습니다. 다시 시도해주세요.")
                    stopSelf(); return START_NOT_STICKY
                }
                startRecording(code, data)
            }
            ACTION_STOP -> safeStop(stopService = true)
            ACTION_CANCEL_PREPARE -> {
                isPrepared = false
                if (!isRecording) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    // ─────────────────── 녹화 시작 ───────────────────

    private fun startRecording(resultCode: Int, resultData: Intent) {
        // 1. MediaProjection 획득
        val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            pm.getMediaProjection(resultCode, resultData)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection: ${e.message}", e)
            showToast("권한 오류: ${e.message}")
            stopSelf(); return
        } ?: run {
            showToast("화면 녹화를 시작할 수 없습니다.")
            stopSelf(); return
        }
        projection.registerCallback(projectionCallback, mainHandler)
        mediaProjection = projection

        // 2. 설정 및 화면 크기
        val config = RecordingConfig.load(this)
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels
        val dpi = dm.densityDpi
        val crop = computeVideoCropRect(screenW, screenH)
        Log.d(TAG, "screen=${screenW}x${screenH} crop=$crop target=${config.resolution.width}x${config.resolution.height}")

        // 3. MediaRecorder 생성
        val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this)
                       else @Suppress("DEPRECATION") MediaRecorder()

        // 4. 출력 파일 설정 (Android 10+ : MediaStore / 이하 : 파일 직접)
        try {
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            recorder.setVideoEncoder(config.codec.encoderValue)
            recorder.setVideoSize(config.resolution.width, config.resolution.height)
            recorder.setVideoFrameRate(config.frameRate)
            recorder.setVideoEncodingBitRate(config.bitrate.bps)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Android 10+: MediaStore로 공개 Movies 폴더에 저장
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                val displayName = "YT_${config.resolution.label}_${config.frameRate}fps_$ts"
                val values = ContentValues().apply {
                    put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/YouTubeRecordings")
                    put(MediaStore.Video.Media.IS_PENDING, 1)   // 쓰기 완료 전 숨김
                }
                val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw Exception("MediaStore insert 실패")
                mediaStoreUri = uri
                val pfd = contentResolver.openFileDescriptor(uri, "w")
                    ?: throw Exception("MediaStore openFileDescriptor 실패")
                mediaStorePfd = pfd
                recorder.setOutputFile(pfd.fileDescriptor)
                currentOutputFile = uri.toString()
                Log.d(TAG, "Output(MediaStore): $uri")
            } else {
                // Android 9 이하: 파일 직접 저장
                val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
                val name = "YT_${config.resolution.label}_${config.frameRate}fps_$ts.mp4"
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "YouTubeRecordings")
                dir.mkdirs()
                val path = File(dir, name).absolutePath
                recorder.setOutputFile(path)
                legacyFilePath = path
                currentOutputFile = path
                Log.d(TAG, "Output(legacy): $path")
            }

            recorder.setOnErrorListener { _, what, extra ->
                Log.e(TAG, "MediaRecorder error what=$what extra=$extra")
                showToast("녹화 오류($what). 해상도/코덱을 낮춰보세요.")
                mainHandler.post { safeStop(stopService = true) }
            }
            recorder.prepare()
        } catch (e: Exception) {
            Log.e(TAG, "setup failed: ${e.message}", e)
            showToast("녹화 초기화 실패: ${e.message}")
            recorder.release()
            cleanupMediaStore(committed = false)
            projection.stop(); mediaProjection = null
            stopSelf(); return
        }
        mediaRecorder = recorder

        // 5. VirtualDisplay 생성 (크롭 비율 적용)
        val vd = try {
            projection.createVirtualDisplay(
                "ScreenRecording",
                crop.width(), crop.height(), dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                recorder.surface, null, mainHandler
            )
        } catch (e: Exception) {
            Log.e(TAG, "createVirtualDisplay: ${e.message}", e)
            showToast("화면 캡처 생성 실패: ${e.message}")
            recorder.release()
            cleanupMediaStore(committed = false)
            projection.stop(); mediaProjection = null
            stopSelf(); return
        }
        virtualDisplay = vd

        // 6. 녹화 시작
        try {
            recorder.start()
            recorderStarted = true
            isRecording = true
            isPrepared = false
            broadcastState(true)
            updateNotification("녹화 중 ● ${config.resolution.label}  ${config.frameRate}fps")
            Log.d(TAG, "Recording STARTED")
        } catch (e: Exception) {
            Log.e(TAG, "start failed: ${e.message}", e)
            showToast("녹화 시작 실패: ${e.message}")
            safeStop(stopService = true)
        }
    }

    // ─────────────────── 녹화 중지 (올바른 해제 순서) ───────────────────

    private fun safeStop(stopService: Boolean) {
        val wasRecording = recorderStarted
        // 상태 즉시 초기화 → 중복 호출/버튼 재탭 방지
        isRecording = false
        recorderStarted = false
        isPrepared = false
        broadcastState(false)

        // ① MediaRecorder.stop() 먼저 → 파일 완성 (VirtualDisplay 해제 전에!)
        val recorder = mediaRecorder
        mediaRecorder = null
        if (recorder != null) {
            if (wasRecording) {
                try {
                    recorder.stop()
                    Log.d(TAG, "MediaRecorder.stop() OK")
                } catch (e: Exception) {
                    // 너무 짧은 녹화(0프레임)이면 RuntimeException 발생 — 정상적인 경우
                    Log.e(TAG, "MediaRecorder.stop() error: ${e.message}")
                }
            }
            try { recorder.release() } catch (_: Exception) {}
        }

        // ② VirtualDisplay 해제 (recorder 이후)
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null

        // ③ MediaProjection 해제
        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {}
        mediaProjection = null

        // ④ 파일 마무리 및 저장 알림
        if (wasRecording) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // IS_PENDING 해제 → 갤러리에 표시
                val uri = mediaStoreUri
                if (uri != null) {
                    try {
                        mediaStorePfd?.close()
                        val values = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                        contentResolver.update(uri, values, null, null)
                        Log.d(TAG, "MediaStore committed: $uri")
                        sendBroadcast(Intent(RecordingReceiver.ACTION_RECORDING_SAVED).apply {
                            putExtra(RecordingReceiver.EXTRA_FILE_PATH, uri.toString())
                        })
                    } catch (e: Exception) {
                        Log.e(TAG, "MediaStore commit failed: ${e.message}", e)
                        cleanupMediaStore(committed = false)
                    }
                }
            } else {
                // Android 9 이하: 파일 직접 확인
                val path = legacyFilePath
                if (path != null) {
                    val file = File(path)
                    Log.d(TAG, "Legacy file: $path  size=${file.length()}B  exists=${file.exists()}")
                    if (file.exists() && file.length() > 0) {
                        sendBroadcast(Intent(RecordingReceiver.ACTION_RECORDING_SAVED).apply {
                            putExtra(RecordingReceiver.EXTRA_FILE_PATH, path)
                        })
                    }
                }
            }
        }

        mediaStoreUri = null
        mediaStorePfd = null
        legacyFilePath = null

        if (stopService) stopSelf()
    }

    // ─────────────────── MediaStore 롤백 ───────────────────

    private fun cleanupMediaStore(committed: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try { mediaStorePfd?.close() } catch (_: Exception) {}
        mediaStorePfd = null
        if (!committed) {
            mediaStoreUri?.let { contentResolver.delete(it, null, null) }
        }
        mediaStoreUri = null
    }

    // ─────────────────── 크롭 계산 ───────────────────

    private fun computeVideoCropRect(screenW: Int, screenH: Int): Rect {
        val targetAspect = 16f / 9f
        val screenAspect = screenW.toFloat() / screenH
        return when {
            Math.abs(screenAspect - targetAspect) < 0.02f ->
                Rect(0, 0, screenW, screenH)
            screenAspect > targetAspect -> {
                val w = (screenH * targetAspect).toInt()
                val x = (screenW - w) / 2
                Rect(x, 0, x + w, screenH)
            }
            else -> {
                val h = (screenW / targetAspect).toInt()
                val y = (screenH - h) / 2
                Rect(0, y, screenW, y + h)
            }
        }
    }

    // ─────────────────── 유틸 ───────────────────

    private fun broadcastState(recording: Boolean) {
        sendBroadcast(Intent(FloatingRecordingService.ACTION_RECORDING_STATE).apply {
            putExtra(FloatingRecordingService.EXTRA_IS_RECORDING, recording)
        })
        FloatingRecordingService.instance?.updateRecordingState(recording)
    }

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "화면 녹화", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
    }

    private fun buildNotification(content: String): Notification {
        val pi = PendingIntent.getService(
            this, 0,
            Intent(this, ScreenRecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("YouTube 녹화")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .addAction(android.R.drawable.ic_media_pause, "중지", pi)
            .setOngoing(true).build()
    }

    private fun updateNotification(content: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(content))
    }

    private fun showToast(msg: String) {
        mainHandler.post { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }
    }

    override fun onDestroy() {
        safeStop(stopService = false)
        mainHandler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
