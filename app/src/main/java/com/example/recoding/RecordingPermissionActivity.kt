package com.example.recoding

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import android.widget.Toast

/**
 * 화면 녹화 권한 전용 투명 액티비티
 *
 * FloatingRecordingService에서 ACTION_PREPARE로 FGS를 먼저 시작한 뒤
 * 이 액티비티를 띄우므로, onCreate에서 곧바로 다이얼로그를 열어도 안전.
 */
class RecordingPermissionActivity : Activity() {

    companion object {
        private const val TAG = "RecordingPermActivity"
        private const val REQ_CODE = 100
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (ScreenRecordingService.isRecording) {
            // 이미 녹화 중 → 중지
            startService(Intent(this, ScreenRecordingService::class.java).apply {
                action = ScreenRecordingService.ACTION_STOP
            })
            finish()
            return
        }

        // FGS는 FloatingRecordingService에서 이미 시작됨 → 바로 다이얼로그
        val pm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(pm.createScreenCaptureIntent(), REQ_CODE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)

        if (requestCode != REQ_CODE) return

        Log.d(TAG, "onActivityResult: resultCode=$resultCode dataNull=${data == null}")

        if (resultCode == RESULT_OK && data != null) {
            // 이미 실행 중인 FGS에 결과 전달
            startService(
                Intent(this, ScreenRecordingService::class.java).apply {
                    action = ScreenRecordingService.ACTION_START
                    putExtra(ScreenRecordingService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenRecordingService.EXTRA_RESULT_DATA, data)
                }
            )
        } else {
            Log.d(TAG, "Cancelled or no data")
            startService(
                Intent(this, ScreenRecordingService::class.java).apply {
                    action = ScreenRecordingService.ACTION_CANCEL_PREPARE
                }
            )
            if (resultCode != RESULT_CANCELED) {
                Toast.makeText(this, "화면 녹화 권한이 거부됐습니다", Toast.LENGTH_SHORT).show()
            }
        }
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 액티비티가 비정상 종료된 경우 서비스 정리
        if (!ScreenRecordingService.isRecording) {
            startService(Intent(this, ScreenRecordingService::class.java).apply {
                action = ScreenRecordingService.ACTION_CANCEL_PREPARE
            })
        }
    }
}
