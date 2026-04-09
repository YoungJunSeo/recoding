package com.example.recoding

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.widget.Toast

class RecordingReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_RECORDING_SAVED = "com.example.recoding.RECORDING_SAVED"
        const val EXTRA_FILE_PATH = "EXTRA_FILE_PATH"
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_RECORDING_SAVED) {
            val filePath = intent.getStringExtra(EXTRA_FILE_PATH)
            Toast.makeText(context, "녹화 저장됨: $filePath", Toast.LENGTH_LONG).show()
        }
    }
}
