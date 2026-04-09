package com.example.recoding

import android.content.Context
import android.media.MediaRecorder

data class RecordingConfig(
    val resolution: Resolution = Resolution.P1080,
    val codec: VideoCodec = VideoCodec.H264,
    val frameRate: Int = 30,
    val bitrate: Bitrate = Bitrate.HIGH
) {
    enum class Resolution(
        val label: String,
        val width: Int,
        val height: Int
    ) {
        P480("480p", 854, 480),
        P720("720p", 1280, 720),
        P1080("1080p", 1920, 1080),
        P1440("1440p (2K)", 2560, 1440);
    }

    enum class VideoCodec(
        val label: String,
        val encoderValue: Int
    ) {
        H264("H.264 (호환성 우수)", MediaRecorder.VideoEncoder.H264),
        H265("H.265 / HEVC (고압축)", MediaRecorder.VideoEncoder.HEVC);
    }

    enum class Bitrate(
        val label: String,
        val bps: Int
    ) {
        LOW("낮음 (4 Mbps)", 4_000_000),
        MEDIUM("보통 (8 Mbps)", 8_000_000),
        HIGH("높음 (16 Mbps)", 16_000_000),
        ULTRA("최고화질 (24 Mbps)", 24_000_000);
    }

    companion object {
        private const val PREF_NAME = "recording_config"
        private const val KEY_RESOLUTION = "resolution"
        private const val KEY_CODEC = "codec"
        private const val KEY_FRAME_RATE = "frame_rate"
        private const val KEY_BITRATE = "bitrate"

        fun load(context: Context): RecordingConfig {
            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            return RecordingConfig(
                resolution = Resolution.valueOf(
                    prefs.getString(KEY_RESOLUTION, Resolution.P1080.name) ?: Resolution.P1080.name
                ),
                codec = VideoCodec.valueOf(
                    prefs.getString(KEY_CODEC, VideoCodec.H264.name) ?: VideoCodec.H264.name
                ),
                frameRate = prefs.getInt(KEY_FRAME_RATE, 30),
                bitrate = Bitrate.valueOf(
                    prefs.getString(KEY_BITRATE, Bitrate.HIGH.name) ?: Bitrate.HIGH.name
                )
            )
        }

        fun save(context: Context, config: RecordingConfig) {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE).edit().apply {
                putString(KEY_RESOLUTION, config.resolution.name)
                putString(KEY_CODEC, config.codec.name)
                putInt(KEY_FRAME_RATE, config.frameRate)
                putString(KEY_BITRATE, config.bitrate.name)
                apply()
            }
        }

        val FRAME_RATE_OPTIONS = listOf(24, 30, 60)
    }
}
