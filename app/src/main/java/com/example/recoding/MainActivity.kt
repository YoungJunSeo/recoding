package com.example.recoding

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.recoding.ui.theme.RecodingTheme

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_REQUEST_MEDIA_PROJECTION = "EXTRA_REQUEST_MEDIA_PROJECTION"
        var savedFileLiveState: String? = null
    }

    private val recordingSavedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == RecordingReceiver.ACTION_RECORDING_SAVED) {
                savedFileLiveState = intent.getStringExtra(RecordingReceiver.EXTRA_FILE_PATH)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val filter = IntentFilter(RecordingReceiver.ACTION_RECORDING_SAVED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(recordingSavedReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(recordingSavedReceiver, filter)
        }

        if (Settings.canDrawOverlays(this)) {
            startForegroundService(Intent(this, FloatingRecordingService::class.java))
        }

        setContent {
            RecodingTheme {
                AppContent(
                    autoRequestProjection = intent.getBooleanExtra(EXTRA_REQUEST_MEDIA_PROJECTION, false)
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    override fun onDestroy() {
        unregisterReceiver(recordingSavedReceiver)
        super.onDestroy()
    }

    @Composable
    fun AppContent(@Suppress("UNUSED_PARAMETER") autoRequestProjection: Boolean) {
        var selectedTab by remember { mutableIntStateOf(0) }
        val tabs = listOf("홈", "설정")

        Scaffold(
            containerColor = Color(0xFF0F0F0F),
            bottomBar = {
                NavigationBar(containerColor = Color(0xFF1A1A1A)) {
                    tabs.forEachIndexed { idx, title ->
                        NavigationBarItem(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            label = { Text(title, color = if (selectedTab == idx) Color(0xFFFF4444) else Color(0xFF888888)) },
                            icon = {
                                Text(
                                    text = if (idx == 0) "⏺" else "⚙",
                                    fontSize = 18.sp,
                                    color = if (selectedTab == idx) Color(0xFFFF4444) else Color(0xFF888888)
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = Color(0xFF2A1A1A)
                            )
                        )
                    }
                }
            }
        ) { innerPadding ->
            Box(Modifier.padding(innerPadding)) {
                when (selectedTab) {
                    0 -> HomeScreen(autoRequestProjection)
                    1 -> SettingsScreen()
                }
            }
        }
    }

    // ─────────────────────────── 홈 탭 ───────────────────────────

    @Composable
    fun HomeScreen(@Suppress("UNUSED_PARAMETER") autoRequestProjection: Boolean) {
        val context = LocalContext.current
        var hasOverlay by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
        var hasAccessibility by remember { mutableStateOf(isAccessibilityEnabled(context)) }
        var isRecording by remember { mutableStateOf(ScreenRecordingService.isRecording) }
        var savedFile by remember { mutableStateOf(savedFileLiveState) }

        // 오디오 권한 (앱 시작 시 한 번 요청)
        val audioLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { _ -> }
        val notifLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestPermission()
        ) { _ -> }

        val overlayLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.StartActivityForResult()
        ) {
            hasOverlay = Settings.canDrawOverlays(context)
            if (hasOverlay) {
                startForegroundService(Intent(context, FloatingRecordingService::class.java))
            }
        }

        // 앱 시작 시 오디오/알림 권한 선제 요청
        LaunchedEffect(Unit) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)

            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                audioLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        }

        // 상태 주기적 갱신
        LaunchedEffect(Unit) {
            while (true) {
                isRecording = ScreenRecordingService.isRecording
                hasAccessibility = isAccessibilityEnabled(context)
                hasOverlay = Settings.canDrawOverlays(context)
                savedFile = savedFileLiveState
                kotlinx.coroutines.delay(1000)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(16.dp))

            Text("YouTube 자동 녹화", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text("유튜브 영상 → 자동 전체화면 → 1080p MP4", fontSize = 13.sp, color = Color(0xFF888888))

            RecordingStatusCard(isRecording)

            Text("권한 설정", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFAAAAAA))

            // 1. 오버레이 권한
            PermissionCard("1", "화면 위 표시", "YouTube 위에 녹화 버튼 표시", hasOverlay) {
                overlayLauncher.launch(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
                )
            }

            // 2. 접근성 서비스
            PermissionCard("2", "접근성 서비스", "YouTube 감지 및 자동 전체화면 전환", hasAccessibility) {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                })
            }

            // 준비 상태 안내
            if (hasOverlay && hasAccessibility) {
                ReadyCard()
            } else {
                InfoCard("⚠", Color(0xFFFFA726), "위 2가지를 설정하면 준비 완료.\n녹화 권한은 YouTube에서 버튼을 탭할 때 자동으로 요청됩니다.")
            }

            // 녹화 중 수동 중지 버튼
            if (isRecording) {
                Button(
                    onClick = {
                        startService(Intent(context, ScreenRecordingService::class.java).apply {
                            action = ScreenRecordingService.ACTION_STOP
                        })
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE53935)),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("⏹  녹화 수동 중지", fontSize = 16.sp)
                }
            }

            savedFile?.let { path ->
                InfoCard("✓", Color(0xFF4CAF50), "저장됨: ${path.substringAfterLast("/")}")
            }

            // 사용법 안내
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A2E))
            ) {
                Column(Modifier.padding(14.dp)) {
                    Text("사용 방법", fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color(0xFF64B5F6))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "① 위 2가지 권한 설정\n" +
                        "② YouTube 실행 → 영상 재생\n" +
                        "③ 화면 우상단 빨간 버튼 탭\n" +
                        "④ '화면 녹화 시작' 다이얼로그 → 허용\n" +
                        "⑤ 자동으로 녹화 시작 (초록 버튼으로 변경)\n" +
                        "⑥ 다시 탭 → 녹화 중지 & 자동 저장\n\n" +
                        "저장: Movies/YouTubeRecordings/",
                        fontSize = 12.sp, color = Color(0xFF666666)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }

    // ─────────────────────────── 설정 탭 ───────────────────────────

    @Composable
    fun SettingsScreen() {
        val context = LocalContext.current
        var config by remember { mutableStateOf(RecordingConfig.load(context)) }

        fun save(newConfig: RecordingConfig) {
            config = newConfig
            RecordingConfig.save(context, newConfig)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(16.dp))
            Text("녹화 설정", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)

            // 현재 설정 요약
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A2E))
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("현재 설정", fontSize = 13.sp, color = Color(0xFF64B5F6), fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${config.resolution.label}  |  ${config.codec.label.substringBefore(" (")}  |  ${config.frameRate}fps  |  ${config.bitrate.label.substringBefore(" (")}",
                        fontSize = 13.sp, color = Color(0xFFAAAAAA)
                    )
                }
            }

            // ── 해상도 ──
            SettingSection(title = "해상도") {
                RadioGroup(
                    options = RecordingConfig.Resolution.entries,
                    selected = config.resolution,
                    label = { it.label },
                    sublabel = { "${it.width} × ${it.height}" },
                    onSelect = { save(config.copy(resolution = it)) }
                )
            }

            // ── 비디오 코덱 ──
            SettingSection(title = "비디오 코덱") {
                RadioGroup(
                    options = RecordingConfig.VideoCodec.entries,
                    selected = config.codec,
                    label = { it.label.substringBefore(" (") },
                    sublabel = { it.label.substringAfter("(").trimEnd(')') },
                    onSelect = { save(config.copy(codec = it)) }
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "* H.265는 일부 기기에서 지원되지 않을 수 있습니다",
                    fontSize = 11.sp, color = Color(0xFF666666)
                )
            }

            // ── 프레임 레이트 ──
            SettingSection(title = "프레임 레이트 (FPS)") {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    RecordingConfig.FRAME_RATE_OPTIONS.forEach { fps ->
                        val selected = config.frameRate == fps
                        OutlinedButton(
                            onClick = { save(config.copy(frameRate = fps)) },
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) Color(0xFF2A1A1A) else Color.Transparent
                            ),
                            border = androidx.compose.foundation.BorderStroke(
                                1.5.dp,
                                if (selected) Color(0xFFFF4444) else Color(0xFF444444)
                            ),
                            shape = RoundedCornerShape(8.dp),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                        ) {
                            Text(
                                "$fps fps",
                                color = if (selected) Color(0xFFFF6666) else Color(0xFF888888),
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    "* 60fps는 더 많은 저장 공간을 사용합니다",
                    fontSize = 11.sp, color = Color(0xFF666666)
                )
            }

            // ── 비트레이트 (화질) ──
            SettingSection(title = "비트레이트 (파일 크기 / 화질)") {
                RadioGroup(
                    options = RecordingConfig.Bitrate.entries,
                    selected = config.bitrate,
                    label = { it.label.substringBefore(" (") },
                    sublabel = { it.label.substringAfter("(").trimEnd(')') },
                    onSelect = { save(config.copy(bitrate = it)) }
                )
            }

            // 파일 용량 예상
            FileSizeEstimateCard(config)

            Spacer(Modifier.height(16.dp))
        }
    }

    @Composable
    fun SettingSection(title: String, content: @Composable ColumnScope.() -> Unit) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A))
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color(0xFFCCCCCC))
                HorizontalDivider(color = Color(0xFF2A2A2A))
                content()
            }
        }
    }

    @Composable
    fun <T> RadioGroup(
        options: List<T>,
        selected: T,
        label: (T) -> String,
        sublabel: (T) -> String,
        onSelect: (T) -> Unit
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
                val isSelected = option == selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelect(option) }
                        .background(
                            if (isSelected) Color(0xFF2A1A1A) else Color.Transparent,
                            RoundedCornerShape(8.dp)
                        )
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = { onSelect(option) },
                        colors = RadioButtonDefaults.colors(
                            selectedColor = Color(0xFFFF4444),
                            unselectedColor = Color(0xFF555555)
                        )
                    )
                    Column {
                        Text(
                            label(option),
                            fontSize = 14.sp,
                            color = if (isSelected) Color.White else Color(0xFFAAAAAA),
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                        )
                        Text(sublabel(option), fontSize = 12.sp, color = Color(0xFF666666))
                    }
                }
            }
        }
    }

    @Composable
    fun FileSizeEstimateCard(config: RecordingConfig) {
        // 분당 MB = bitrate(bps) * 60 / 8 / 1024 / 1024
        val mbPerMinute = config.bitrate.bps.toLong() * 60 / 8 / 1024 / 1024
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0D1A0D))
        ) {
            Column(Modifier.padding(16.dp)) {
                Text("예상 파일 크기", fontSize = 13.sp, color = Color(0xFF4CAF50), fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    EstimateItem("1분", "${mbPerMinute} MB")
                    EstimateItem("10분", "${mbPerMinute * 10} MB")
                    EstimateItem("30분", "${mbPerMinute * 30 / 1024} GB")
                }
            }
        }
    }

    @Composable
    fun EstimateItem(label: String, value: String) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(value, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Text(label, fontSize = 11.sp, color = Color(0xFF888888))
        }
    }

    // ─────────────────────────── 공통 컴포넌트 ───────────────────────────

    @Composable
    fun RecordingStatusCard(isRecording: Boolean) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (isRecording) Color(0xFF1B3A1B) else Color(0xFF1A1A1A)
            )
        ) {
            Row(
                modifier = Modifier.padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    Modifier
                        .size(12.dp)
                        .background(
                            if (isRecording) Color(0xFF4CAF50) else Color(0xFF555555),
                            RoundedCornerShape(6.dp)
                        )
                )
                Column {
                    Text(
                        if (isRecording) "녹화 중" else "대기 중",
                        fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        color = if (isRecording) Color(0xFF4CAF50) else Color(0xFFAAAAAA)
                    )
                    Text(
                        if (isRecording) "YouTube 화면을 녹화하고 있습니다" else "YouTube 영상 재생을 기다리는 중",
                        fontSize = 12.sp, color = Color(0xFF666666)
                    )
                }
            }
        }
    }

    @Composable
    fun PermissionCard(step: String, title: String, desc: String, granted: Boolean, onRequest: () -> Unit) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A))
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(30.dp)
                        .background(
                            if (granted) Color(0xFF1B3A1B) else Color(0xFF2A1A1A),
                            RoundedCornerShape(15.dp)
                        )
                ) {
                    Text(
                        if (granted) "✓" else step,
                        color = if (granted) Color(0xFF4CAF50) else Color(0xFFFF6B6B),
                        fontSize = 12.sp, fontWeight = FontWeight.Bold
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    Text(desc, fontSize = 11.sp, color = Color(0xFF666666))
                }
                if (!granted) {
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = onRequest,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFCC0000)),
                        shape = RoundedCornerShape(8.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)
                    ) { Text("설정", fontSize = 12.sp) }
                }
            }
        }
    }

    @Composable
    fun ReadyCard() {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0D2918))
        ) {
            Column(Modifier.padding(14.dp)) {
                Text("✓  준비 완료", fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color(0xFF4CAF50))
                Spacer(Modifier.height(4.dp))
                Text(
                    "YouTube 실행 시 화면 우상단에 빨간 버튼이 나타납니다.\n버튼을 탭하면 즉시 녹화 시작/중지.",
                    fontSize = 12.sp, color = Color(0xFF666666)
                )
            }
        }
    }

    @Composable
    fun InfoCard(icon: String, iconColor: Color, message: String) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = Color(0xFF1A1A1A))
        ) {
            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(icon, fontSize = 16.sp, color = iconColor)
                Spacer(Modifier.width(10.dp))
                Text(message, fontSize = 12.sp, color = Color(0xFF888888))
            }
        }
    }

    // ─────────────────────────── 유틸 ───────────────────────────

    private fun isAccessibilityEnabled(context: Context): Boolean {
        return try {
            val services = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            services.contains("${context.packageName}/${YouTubeAccessibilityService::class.java.name}")
        } catch (e: Exception) { false }
    }
}
