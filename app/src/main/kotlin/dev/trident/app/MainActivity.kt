package dev.trident.app

import android.Manifest
import android.app.AlertDialog
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import dev.trident.app.data.BenchRepository
import dev.trident.app.data.CrashLog
import dev.trident.app.data.FidData
import dev.trident.app.data.FidRepository
import dev.trident.app.data.Prefs
import dev.trident.app.data.ScenarioData
import dev.trident.app.data.ArStatus
import dev.trident.app.data.DeviceSupport
import dev.trident.core.support.SupportLevel
import dev.trident.app.live.LiveEngine
import dev.trident.app.live.LiveState
import dev.trident.app.ui.AlgorithmScreen
import dev.trident.app.ui.CaptureBar
import dev.trident.app.ui.I18n
import dev.trident.app.ui.LivePath3D
import dev.trident.app.ui.LiveOverview
import dev.trident.app.ui.MarkerScreen
import dev.trident.app.ui.SensorChip
import dev.trident.app.ui.T
import dev.trident.app.ui.TridentTheme
import dev.trident.app.ui.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    /** 分享选择器打开时不要触发"退到后台自动停止" */
    private var sharing = false

    /** 权限结果变化后用来触发界面重新判断 */
    var permEpoch by mutableStateOf(0)
        private set

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permEpoch++
            sharing = false
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLog.install(this)
        I18n.init(this)
        if (missingCorePermissions().isNotEmpty()) requestCorePermissions()
        setContent {
            TridentTheme {
                AppRoot()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        sharing = false
        permEpoch++
    }

    /**
     * 只把**定位**算作必需权限。
     *
     * 相机只服务 ARCore 视觉；国内普通安卓机没有 Play 服务、没有 ARCore，
     * 一上来就要相机权限既没必要也吓人。真正打开视觉时由 `attachVision()` 自己申请。
     */
    fun missingCorePermissions(): List<String> {
        val out = ArrayList<String>(2)
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED
        ) out.add(Manifest.permission.ACCESS_FINE_LOCATION)
        return out
    }

    /** 定位必需；相机在打开视觉时才要，见 [missingCorePermissions] */
    fun requestCorePermissions() {
        permLauncher.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    /** 已被永久拒绝（不再弹系统框）时，只能引导去设置页 */
    fun openAppSettings() {
        runCatching {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:$packageName")
                )
            )
        }
    }

    fun shouldOpenSettings(): Boolean =
        missingCorePermissions().isNotEmpty() &&
            !shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_FINE_LOCATION)

    fun isSharing(): Boolean = sharing

    /** 只给了"大致位置"（Android 12+ 常见）：能定位但精度差一档，界面要说清楚 */
    fun hasApproximateLocationOnly(): Boolean {
        val fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
        return fine != PackageManager.PERMISSION_GRANTED &&
            coarse == PackageManager.PERMISSION_GRANTED
    }

    /**
     * 导出前先问一句"要哪种"：默认是**一个落点一行**的原始轨迹，
     * 另一种铺到 10 Hz 固定网格（多一列 `interp`，方便与外部真值对齐）。
     */
    fun chooseExport(engine: LiveEngine) {
        val n = engine.current().track.size
        if (n == 0) return
        AlertDialog.Builder(this)
            .setTitle(tr("导出轨迹 CSV", "Export track CSV"))
            .setItems(
                arrayOf(
                    tr("原始落点 · 每步一点（$n 点）", "Raw points · one per step ($n)"),
                    tr("10 Hz 重采样 · 插值行标 interp=1", "10 Hz grid · interpolated rows flag interp=1")
                )
            ) { _, which -> exportTrack(engine, if (which == 0) 0.0 else 10.0) }
            .setNegativeButton(tr("取消", "Cancel"), null)
            .show()
    }

    /** 把本次采集写成 CSV 并走系统分享；写盘放到 IO 线程，长轨迹不卡界面 */
    fun exportTrack(engine: LiveEngine, resampleHz: Double = 0.0) {
        sharing = true
        // 轨迹是主线程在追加的 ArrayList，**必须先在主线程生成字符串快照**，
        // 再拿快照去 IO 写盘；否则导出线程可能在遍历途中被追加，轻则漏点、重则崩。
        val csv = runCatching { engine.csv(resampleHz) }.getOrNull()
        if (csv == null) {
            sharing = false
            return
        }
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(cacheDir, "export").apply { mkdirs() }
                    // 只保留最近 20 个导出文件，避免缓存目录无限膨胀
                    dir.listFiles()?.sortedBy { it.lastModified() }?.let { files ->
                        if (files.size >= 20) files.take(files.size - 19).forEach { it.delete() }
                    }
                    // 文件名带秒级时间：同一次安装里连续导出两次不会互相覆盖，便于事后对账
                    val stamp = java.text.SimpleDateFormat("HHmmss", java.util.Locale.US)
                        .format(java.util.Date())
                    // 重采样导出带后缀，原始导出沿用旧名，外部脚本不受影响
                    val suffix = if (resampleHz > 0.0) "-" + resampleHz.toInt() + "hz" else ""
                    val f = File(dir, "trident-track-" + BuildConfig.BUILD_STAMP + "-" + stamp + suffix + ".csv")
                    f.writeText(csv)
                    FileProvider.getUriForFile(this@MainActivity, packageName + ".fileprovider", f)
                }.getOrNull()
            }
            if (uri == null) {
                sharing = false
                return@launch
            }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "TRIDENT " + BuildConfig.VERSION_NAME)
                // clipData 一起带上：部分接收方（邮件、网盘）只认 clipData 的读权限，
                // 少了它在 Android 11+ 上会拿到空附件。
                clipData = ClipData.newRawUri("trident-track", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                startActivity(Intent.createChooser(send, tr("导出轨迹 CSV", "Export track CSV")))
            }
        }
    }
}

@Composable
private fun AppRoot() {
    val ctx = LocalContext.current
    var data by remember { mutableStateOf<List<ScenarioData>?>(null) }

    LaunchedEffect(Unit) {
        data = withContext(Dispatchers.IO) { BenchRepository.load(ctx) }
    }

    val d = data
    if (d == null) {
        Box(Modifier.fillMaxSize().background(T.bg), contentAlignment = Alignment.Center) {
            Text("TRIDENT", fontFamily = FontFamily.Monospace, fontSize = 22.sp, letterSpacing = 8.sp, color = T.muted)
        }
    } else {
        Dashboard(d)
    }
}

@Composable
private fun Dashboard(data: List<ScenarioData>) {
    var imu by remember { mutableStateOf(true) }
    var gnss by remember { mutableStateOf(true) }
    var vision by remember { mutableStateOf(true) }
    var tab by remember { mutableStateOf(0) }

    val ctx = LocalContext.current
    val activity = ctx as? MainActivity
    var fidData by remember { mutableStateOf<FidData?>(null) }
    LaunchedEffect(Unit) { fidData = withContext(Dispatchers.IO) { FidRepository.load(ctx) } }

    val engine = remember { LiveEngine(ctx) }
    var live by remember { mutableStateOf(LiveState()) }
    var runs by remember { mutableStateOf(Prefs.history(ctx)) }

    /** 统一停止入口：停止 + 落历史，手动和自动走同一条路 */
    val stopAndSave: (Boolean) -> Unit = { auto ->
        // stop 是异步的（收尾跑在引擎线程），等它把最后一个点和摘要都定下来再落历史
        engine.stop(auto) {
            engine.runRecord()?.let {
                Prefs.addRun(ctx, it)
                runs = Prefs.history(ctx)
            }
        }
    }

    // 应用退到后台就结束采集：传感器没有前台服务保护，进程随时可能被回收，
    // 与其让它继续空转，不如当场收尾并把已采的数据存进「最近采集」。
    // 导出时分享面板会让 Activity 进 STOP，此时不能立刻停（用户还要挑 App）；
    // 但若他直接从分享面板回桌面，采集就会在后台无限续跑——加一个 45 s 兜底：
    // 期间没回到前台就自动收尾，数据不丢。
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val guard = android.os.Handler(android.os.Looper.getMainLooper())
        var pendingStop: Runnable? = null
        val cancelPending = {
            pendingStop?.let { guard.removeCallbacks(it) }
            pendingStop = null
        }
        val obs = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (engine.isRunning()) {
                        if (activity?.isSharing() ?: false) {
                            val r = Runnable {
                                pendingStop = null
                                if (engine.isRunning()) stopAndSave(true)
                            }
                            pendingStop = r
                            guard.postDelayed(r, 45_000L)
                        } else {
                            stopAndSave(true)
                        }
                    }
                }
                Lifecycle.Event.ON_START -> cancelPending()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose {
            cancelPending()
            owner.lifecycle.removeObserver(obs)
        }
    }

    // 权限状态：定位/相机缺任一项，就在采集条上方说清楚，并给一键修复入口
    val permEpoch = activity?.permEpoch ?: 0
    val missing = remember(permEpoch) { activity?.missingCorePermissions() ?: emptyList() }
    val toSettings = remember(permEpoch) { activity?.shouldOpenSettings() ?: false }
    val approxOnly = remember(permEpoch) { activity?.hasApproximateLocationOnly() ?: false }

    // 支持范围：只对 Pixel 3+ 标定过；等级要结合"ARCore 到底能不能用"再收一档
    val device = remember(ctx) { DeviceSupport.detect(ctx) }
    var ar by remember { mutableStateOf(ArStatus.UNKNOWN) }
    LaunchedEffect(Unit) { ar = withContext(Dispatchers.IO) { DeviceSupport.arStatus(ctx) } }
    val level = DeviceSupport.levelFor(device, ar)
    val deviceNow = remember(device, level) { device.copy(level = level) }
    // ARCore 不可用（国内普通机型是常态）时默认不开视觉：不弹相机权限，也不显示成"出错"
    LaunchedEffect(ar) { if (ar != ArStatus.INSTALLED) vision = false }
    DisposableEffect(engine) {
        engine.onState = { live = it }
        engine.prime()
        live = engine.current()
        onDispose { engine.close() }
    }
    // 视觉开关在运行中即时生效（开 → 起 ARCore 会话；关 → 释放）
    LaunchedEffect(vision, live.running) {
        if (live.running) engine.setVision(vision)
    }
    // 采集期间保持屏幕常亮：走路测量时锁屏会直接掐断采样
    LaunchedEffect(live.running) {
        val w = activity?.window ?: return@LaunchedEffect
        if (live.running) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(T.bg)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Header()

        val markerTab = tab == 2
        if (!markerTab) {
            // 传感器开关：任意两路可禁用，但至少保留一路
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SensorChip(
                    "I", "IMU", if (imu) "100 Hz" else tr("禁用", "off"), imu, T.accent,
                    enabled = !(imu && !gnss && !vision),
                    onClick = { imu = !imu },
                    modifier = Modifier.weight(1f)
                )
                SensorChip(
                    "V", tr("视觉", "Vision"),
                    if (ar != ArStatus.INSTALLED) tr("无 AR", "no AR")
                    else if (vision) "ARCore" else tr("禁用", "off"),
                    vision, T.accent2,
                    // 没有 ARCore 就别让人点开：点了也只会得到一条"不可用"，
                    // 还要多弹一次相机权限——国内普通机型上这是纯打扰
                    enabled = ar == ArStatus.INSTALLED && !(vision && !imu && !gnss),
                    onClick = { vision = !vision },
                    modifier = Modifier.weight(1f)
                )
                SensorChip(
                    "G", "GNSS", if (gnss) "1 Hz" else tr("禁用", "off"), gnss, T.accent3,
                    enabled = !(gnss && !imu && !vision),
                    onClick = { gnss = !gnss },
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                Text(
                    tr(
                        "自由路径采集 · 起点即原点 · 高程：气压计（无则用 GNSS 高程）",
                        "Free-path capture · start = origin · altitude: barometer (GNSS fallback)"
                    ),
                    fontSize = 9.sp, color = T.mutedDim, letterSpacing = 0.6.sp
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    tr(
                        "隧道 2 km · 40 m/s · 无 GNSS · 10 m 一枚 · ",
                        "2 km tunnel · 40 m/s · no GNSS · one marker every 10 m · "
                    ) + (fidData?.trials ?: 0) + tr(" 次试验", " trials"),
                    fontSize = 9.5.sp, color = T.mutedDim, letterSpacing = 0.6.sp
                )
            }
            Spacer(Modifier.height(2.dp))
        }

        // 家底不足时在采集条上方直接说清楚：警告级用暖色，信息级用灰字
        val capsNote = when (deviceNow.level) {
            SupportLevel.LIMITED -> tr(
                "本机无陀螺仪：只能记里程，方向不可用（方向测量请换带陀螺仪的手机）",
                "No gyroscope: distance only, heading unavailable (use a gyro-equipped phone)"
            )
            SupportLevel.IMU_ONLY -> tr(
                "无 ARCore（国内普通机型常态）：IMU + GNSS 两源运行，误差带按两源给",
                "No ARCore (normal for China-market phones): IMU + GNSS, two-source error band"
            )
            else -> null
        }
        if (capsNote != null && !markerTab) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp)) {
                Text(
                    capsNote,
                    fontSize = 8.5.sp,
                    color = if (deviceNow.level == SupportLevel.LIMITED) T.accent2 else T.mutedDim,
                    lineHeight = 11.sp
                )
            }
        }

        // 权限缺失时先解决权限：定位给 GNSS，相机给视觉，缺一项就是少一条通道
        if (missing.isNotEmpty()) {
            PermissionBar(
                missingLocation = missing.contains(Manifest.permission.ACCESS_FINE_LOCATION),
                missingCamera = missing.contains(Manifest.permission.CAMERA),
                toSettings = toSettings,
                approximateOnly = approxOnly,
                onGrant = { activity?.requestCorePermissions() },
                onSettings = { activity?.openAppSettings() }
            )
        }

        // 采集条常驻：所有页签都在顶部，真机上任何一屏都能直接点到开始 / 结束
        CaptureBar(
            live, engine,
            onStart = { engine.start(withVision = vision) },
            onStop = { stopAndSave(false) }
        )
        Spacer(Modifier.height(4.dp))

        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> LiveOverview(live, data, runs)
                1 -> LivePath3D(live, onClear = { engine.clearTrack() }, onExport = { activity?.chooseExport(engine) })
                2 -> if (fidData != null) MarkerScreen(fidData!!) else MissingPanel()
                else -> AlgorithmScreen(live, engine, deviceNow, ar)
            }
        }

        BottomNav(tab) { tab = it }
    }
}

@Composable
private fun Header() {
    val ctx = LocalContext.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "TRIDENT",
                fontFamily = FontFamily.Monospace,
                fontSize = 21.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 5.sp,
                color = T.text
            )
            Text(
                tr("自由路径融合 · IMU / 视觉 / GNSS", "Free-path fusion · IMU / VIO / GNSS"),
                fontSize = 8.5.sp, color = T.mutedDim, letterSpacing = 0.3.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        // 语言开关：点一下整屏切换，选择会记住
        Box(
            Modifier
                .background(T.cardHi, RoundedCornerShape(6.dp))
                .clickable { I18n.toggle(ctx) }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                I18n.lang.chip,
                fontFamily = FontFamily.Monospace, fontSize = 9.sp,
                color = T.accent2, letterSpacing = 0.4.sp
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Box(
                Modifier
                    .background(T.accent.copy(alpha = 0.10f), RoundedCornerShape(6.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                Text(
                    "v" + BuildConfig.VERSION_NAME,
                    fontFamily = FontFamily.Monospace, fontSize = 8.5.sp,
                    color = T.accent, letterSpacing = 0.4.sp
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "build " + BuildConfig.BUILD_STAMP,
                fontFamily = FontFamily.Monospace,
                fontSize = 8.sp, color = T.mutedDim
            )
        }
    }
}

@Composable
private fun PermissionBar(
    missingLocation: Boolean,
    missingCamera: Boolean,
    toSettings: Boolean,
    approximateOnly: Boolean,
    onGrant: () -> Unit,
    onSettings: () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                (if (missingLocation) tr("定位", "location") else "") +
                    (if (missingLocation && missingCamera) " / " else "") +
                    (if (missingCamera) tr("相机", "camera") else "") +
                    tr(" 权限未授予：对应通道不可用", " not granted: channel unavailable"),
                fontSize = 9.sp, color = T.accent2, lineHeight = 11.sp,
                modifier = Modifier.weight(1f)
            )
            Box(
                Modifier
                    .background(T.accent2.copy(alpha = 0.14f), RoundedCornerShape(7.dp))
                    .clickable { if (toSettings) onSettings() else onGrant() }
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    if (toSettings) tr("打开设置", "Settings") else tr("授予", "Grant"),
                    fontSize = 9.sp, color = T.accent2
                )
            }
        }
        if (approximateOnly) {
            Spacer(Modifier.height(2.dp))
            Text(
                tr(
                    "当前只有“大致位置”：GNSS 精度会差一个量级，请在设置里改为“精确位置”",
                    "Approximate location only: GNSS accuracy drops by an order of magnitude, switch to Precise"
                ),
                fontSize = 8.5.sp, color = T.accent2, lineHeight = 11.sp
            )
        }
    }
}

@Composable
private fun MissingPanel() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(tr("标记基准数据缺失", "Marker benchmark data missing"), fontSize = 12.sp, color = T.mutedDim)
    }
}

@Composable
private fun BottomNav(tab: Int, onPick: (Int) -> Unit) {
    val tabs = listOf(
        tr("概览", "Overview"),
        tr("实采", "Live"),
        tr("标记", "Markers"),
        tr("算法", "Engine")
    )
    Column {
        Box(Modifier.fillMaxWidth().height(1.dp).background(T.lineSoft))
        Row(
            Modifier
                .fillMaxWidth()
                .background(Color(0xFF070C12))
                .height(54.dp)
        ) {
            for ((i, t) in tabs.withIndex()) {
                val sel = i == tab
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .clickable { onPick(i) },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(Modifier.fillMaxWidth().height(2.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier
                                .width(if (sel) 24.dp else 0.dp)
                                .height(2.dp)
                                .background(if (sel) T.accent else Color.Transparent)
                        )
                    }
                    Spacer(Modifier.height(if (sel) 12.dp else 14.dp))
                    Text(
                        t, fontSize = 11.sp, letterSpacing = 1.sp,
                        color = if (sel) T.text else T.mutedDim,
                        textAlign = TextAlign.Center,
                        fontWeight = if (sel) FontWeight.Medium else FontWeight.Normal
                    )
                }
            }
        }
    }
}

