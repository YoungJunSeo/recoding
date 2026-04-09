package com.example.recoding

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

class YouTubeAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "YouTubeA11yService"
        private const val YOUTUBE_PACKAGE = "com.google.android.youtube"

        private const val FULLSCREEN_DELAY = 1500L
        private const val RECORD_START_DELAY = 800L

        var instance: YouTubeAccessibilityService? = null
        var mediaProjectionResultCode: Int = -1
        var mediaProjectionResultData: Intent? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var isYouTubeActive = false
    private var isVideoPlaying = false
    private var fullscreenAttempted = false
    private var recordingStarted = false
    // content changed 이벤트 과부하 방지용 타임스탬프
    private var lastDetectTime = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.d(TAG, "AccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val packageName = event.packageName?.toString() ?: return

        if (packageName == YOUTUBE_PACKAGE) {
            if (!isYouTubeActive) {
                isYouTubeActive = true
                fullscreenAttempted = false
                recordingStarted = false
                Log.d(TAG, "YouTube activated")
                // 플로팅 버튼 표시
                FloatingRecordingService.instance?.showButton()
            }

            when (event.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> handleWindowStateChange(event)
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> handleContentChange()
                AccessibilityEvent.TYPE_VIEW_CLICKED -> handleViewClick(event)
                else -> {}
            }
        } else if (isYouTubeActive && packageName != "com.example.recoding") {
            isYouTubeActive = false
            Log.d(TAG, "YouTube deactivated")
            FloatingRecordingService.instance?.hideButton()
            stopRecordingIfActive()
        }
    }

    private fun handleWindowStateChange(event: AccessibilityEvent) {
        val className = event.className?.toString() ?: return
        Log.d(TAG, "Window: $className")

        // 유튜브 영상 시청 화면 클래스명 패턴
        val isPlayerScreen = className.contains("WatchWhile") ||
                className.contains("PlayerActivity") ||
                className.contains("FullscreenActivity") ||
                className.contains("watch", ignoreCase = true)

        if (isPlayerScreen) {
            handler.removeCallbacksAndMessages("fullscreen")
            handler.postDelayed({
                tryEnterFullscreen()
            }, FULLSCREEN_DELAY)
        }
    }

    private fun handleContentChange() {
        // 500ms 이내 중복 호출 무시 (이벤트 과부하 방지)
        val now = System.currentTimeMillis()
        if (now - lastDetectTime < 500) return
        lastDetectTime = now

        val rootNode = rootInActiveWindow ?: return
        try {
            detectPlaybackState(rootNode)
        } finally {
            rootNode.recycle()
        }
    }

    private fun handleViewClick(event: AccessibilityEvent) {
        val source = event.source ?: return
        try {
            val contentDesc = source.contentDescription?.toString()?.lowercase() ?: ""
            val viewId = source.viewIdResourceName ?: ""
            Log.d(TAG, "Clicked: id=$viewId desc=$contentDesc")

            val isFullscreenClick = contentDesc.contains("전체화면") ||
                    contentDesc.contains("fullscreen") ||
                    viewId.contains("fullscreen")

            if (isFullscreenClick) {
                handler.postDelayed({ onFullscreenEntered() }, 600)
            }
        } finally {
            source.recycle()
        }
    }

    private fun detectPlaybackState(rootNode: AccessibilityNodeInfo) {
        // 방법 1: 리소스 ID로 재생/일시정지 버튼 찾기
        val knownIds = listOf(
            "com.google.android.youtube:id/player_control_play_pause_replay_button",
            "com.google.android.youtube:id/play_pause_replay_button"
        )

        for (id in knownIds) {
            val nodes = rootNode.findAccessibilityNodeInfosByViewId(id)
            if (!nodes.isNullOrEmpty()) {
                for (node in nodes) {
                    checkNodeForPlayback(node)
                    node.recycle()
                }
                return
            }
        }

        // 방법 2: contentDescription 기반 탐색 (전체 트리에서 최대 50개 노드만 검사)
        scanNodesForPlayback(rootNode, maxNodes = 80)
    }

    private fun checkNodeForPlayback(node: AccessibilityNodeInfo) {
        val desc = node.contentDescription?.toString()?.lowercase() ?: return
        when {
            desc.contains("일시정지") || desc.contains("pause") -> {
                if (!isVideoPlaying) {
                    isVideoPlaying = true
                    onVideoPlaybackStarted()
                }
            }
            (desc.contains("재생") || desc.contains("play")) &&
                    !desc.contains("재생목록") && !desc.contains("playlist") -> {
                if (isVideoPlaying) {
                    isVideoPlaying = false
                }
            }
        }
    }

    private fun scanNodesForPlayback(root: AccessibilityNodeInfo, maxNodes: Int) {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var count = 0
        while (queue.isNotEmpty() && count < maxNodes) {
            val node = queue.removeFirst()
            count++
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            when {
                desc.contains("일시정지") || desc.contains("pause") -> {
                    if (!isVideoPlaying) {
                        isVideoPlaying = true
                        onVideoPlaybackStarted()
                    }
                    if (node != root) node.recycle()
                    return
                }
                (desc.contains("재생") || desc.contains("play")) &&
                        !desc.contains("재생목록") && !desc.contains("playlist") -> {
                    if (isVideoPlaying) isVideoPlaying = false
                    if (node != root) node.recycle()
                    return
                }
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
            if (node != root) node.recycle()
        }
    }

    private fun tryEnterFullscreen() {
        if (fullscreenAttempted) return
        val rootNode = rootInActiveWindow ?: return
        try {
            val btn = findFullscreenButton(rootNode)
            if (btn != null) {
                Log.d(TAG, "Clicking fullscreen button")
                btn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                fullscreenAttempted = true
                btn.recycle()
            } else {
                // 화면 탭으로 컨트롤 표시 후 재시도
                performTapCenter()
                handler.postDelayed({
                    val retryRoot = rootInActiveWindow ?: return@postDelayed
                    try {
                        val retryBtn = findFullscreenButton(retryRoot)
                        if (retryBtn != null && !fullscreenAttempted) {
                            retryBtn.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            fullscreenAttempted = true
                            retryBtn.recycle()
                        }
                    } finally {
                        retryRoot.recycle()
                    }
                }, 1200)
            }
        } finally {
            rootNode.recycle()
        }
    }

    private fun findFullscreenButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val ids = listOf(
            "com.google.android.youtube:id/fullscreen_button",
            "com.google.android.youtube:id/player_fullscreen_button"
        )
        for (id in ids) {
            val nodes = root.findAccessibilityNodeInfosByViewId(id)
            if (!nodes.isNullOrEmpty()) return nodes[0]
        }
        // contentDescription 탐색
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val node = queue.removeFirst()
            val desc = node.contentDescription?.toString()?.lowercase() ?: ""
            if ((desc.contains("전체화면") || desc.contains("fullscreen")) && node.isClickable) {
                return node
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
            if (node != root) node.recycle()
        }
        return null
    }

    private fun performTapCenter() {
        val dm = resources.displayMetrics
        val path = Path().apply { moveTo(dm.widthPixels / 2f, dm.heightPixels / 2f) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 100)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }

    private fun onFullscreenEntered() {
        Log.d(TAG, "Fullscreen entered")
        if (!recordingStarted && mediaProjectionResultCode != -1) {
            handler.postDelayed({ startRecording() }, RECORD_START_DELAY)
        }
    }

    private fun onVideoPlaybackStarted() {
        Log.d(TAG, "Playback started")
        if (recordingStarted) return
        if (!fullscreenAttempted) {
            handler.postDelayed({ tryEnterFullscreen() }, 500)
        }
        // 전체화면 + 안정화 대기 후 녹화
        handler.postDelayed({
            if (mediaProjectionResultCode != -1 && !recordingStarted) {
                startRecording()
            }
        }, FULLSCREEN_DELAY + RECORD_START_DELAY)
    }

    private fun startRecording() {
        if (recordingStarted || ScreenRecordingService.isRecording) return
        val resultData = mediaProjectionResultData ?: run {
            Log.w(TAG, "No MediaProjection data — user must grant permission in app")
            return
        }
        if (mediaProjectionResultCode == -1) return

        Log.d(TAG, "Starting recording via AccessibilityService")
        recordingStarted = true

        val serviceIntent = Intent(this, ScreenRecordingService::class.java).apply {
            action = ScreenRecordingService.ACTION_START
            putExtra(ScreenRecordingService.EXTRA_RESULT_CODE, mediaProjectionResultCode)
            putExtra(ScreenRecordingService.EXTRA_RESULT_DATA, resultData)
        }
        startForegroundService(serviceIntent)
    }

    private fun stopRecordingIfActive() {
        handler.removeCallbacksAndMessages(null)
        if (!recordingStarted && !ScreenRecordingService.isRecording) return
        Log.d(TAG, "Stopping recording")
        recordingStarted = false
        isVideoPlaying = false
        fullscreenAttempted = false
        startService(Intent(this, ScreenRecordingService::class.java).apply {
            action = ScreenRecordingService.ACTION_STOP
        })
    }

    override fun onInterrupt() {
        Log.d(TAG, "Interrupted")
    }

    override fun onDestroy() {
        instance = null
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
