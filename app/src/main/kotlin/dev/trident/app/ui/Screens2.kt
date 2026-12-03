package dev.trident.app.ui

import java.util.Locale

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trident.app.data.ArStatus
import dev.trident.app.data.DeviceInfo
import dev.trident.core.support.SupportLevel
import dev.trident.app.live.LiveEngine
import dev.trident.app.live.LiveState
import dev.trident.app.live.VioKind
import kotlin.math.max

@Composable
fun AlgorithmScreen(
    live: LiveState,
    engine: LiveEngine?,
    device: DeviceInfo,
    ar: ArStatus
) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            // 支持范围写在最前面：只对 Pixel 3+ 做标定，机型不符时先在界面上说清楚
            DevicePanel(device, ar, engine)
            Spacer(Modifier.height(12.dp))

            Panel(tr("融合管线", "Fusion pipeline"), tr("与离线基准同一套代码", "same code as the offline benchmark")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BoxChip("IMU", T.accent)
                    Text("  →  ", fontSize = 11.sp, color = T.mutedDim)
                    BoxChip(tr("视觉", "Vision"), T.accent2)
                    Text("  →  ", fontSize = 11.sp, color = T.mutedDim)
                    BoxChip("GNSS", T.accent3)
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("ESKF 15 维", "ESKF 15-state"), fontSize = 11.sp, color = T.text)
                    Text("  →  ", fontSize = 11.sp, color = T.mutedDim)
                    Text(tr("位姿图 + LM", "pose graph + LM"), fontSize = 11.sp, color = T.text)
                    Text("  →   ", fontSize = 11.sp, color = T.mutedDim)
                    Text(tr("轨迹 / 误差", "track / error"), fontSize = 11.sp, color = T.accent)
                }
                Spacer(Modifier.height(14.dp))
                Stage(
                    tr("① 传感层", "① Sensors"),
                    tr(
                        "IMU 100 Hz（加速度 + 陀螺）；视觉 ~10 Hz（ARCore 6DoF 位姿的水平位移 + 绕垂直轴转角，离屏运行、不渲染）；GNSS 1 Hz（位置 + 多普勒速度）。任意组合可开关，单源、双源、三源走同一套状态估计。",
                        "IMU at 100 Hz (accel + gyro); vision at ~10 Hz (horizontal displacement and yaw increment from ARCore 6DoF poses, running off-screen with no rendering); GNSS at 1 Hz (position + Doppler speed). Any combination can be toggled; one, two or three sources share the same estimator."
                    )
                )
                Stage(
                    tr("② 惯性前端", "② Inertial front-end"),
                    tr(
                        "15 维误差状态卡尔曼滤波：δp、δv、δθ、δbg、δba。机体系误差约定 q←q⊗exp(δθ)，协方差按 F = I + A·dt + ½A²dt² 传播。",
                        "15-state error Kalman filter: δp, δv, δθ, δbg, δba. Body-frame error convention q ← q⊗exp(δθ); covariance propagated with F = I + A·dt + ½A²dt²."
                    )
                )
                Stage(
                    tr("③ 辅助观测", "③ Aiding observations"),
                    tr(
                        "ZUPT 零速 + 重力方向约束横滚/俯仰；PDR 步长与航向直接推进位置；ARCore 的位移标量作为速度观测、绕垂直轴转角作为相对航向观测；GNSS 只用于定原点、测速和高程兜底。",
                        "ZUPT plus gravity alignment constrain roll/pitch; PDR advances position directly by step length and heading; ARCore displacement feeds a speed observation and its yaw increment a relative heading observation; GNSS is used only for the origin, Doppler speed and altitude fallback."
                    )
                )
                Stage(
                    tr("④ 鲁棒层", "④ Robustness"),
                    tr(
                        "马氏距离门限、观测方差自适应膨胀、单次修正限幅（航向 ≤3°/次）、协方差相关系数净化——野值无法把状态拖飞。",
                        "Mahalanobis gating, adaptive observation inflation, per-update clamping (heading ≤3°), covariance correlation clean-up — outliers cannot drag the state away."
                    )
                )
                Stage(
                    tr("⑤ 后端", "⑤ Back-end"),
                    tr(
                        "2D 位姿图（x, y, θ）+ Levenberg–Marquardt + 回环边；回环由“已回到起点”或地理围栏触发。",
                        "2D pose graph (x, y, θ) with Levenberg–Marquardt and loop edges; loops are triggered by returning to the origin or by a geofence."
                    )
                )
            }
            Spacer(Modifier.height(12.dp))

            HealthPanel(live, engine)
            Spacer(Modifier.height(12.dp))

            StepCalibPanel(live, engine)
            Spacer(Modifier.height(12.dp))

            Panel(
                tr("步态波形", "Gait waveform"),
                tr("最近 2.4 s · 加速度模长", "last 2.4 s · |acceleration|")
            ) {
                WaveView(live)
                Spacer(Modifier.height(7.dp))
                Text(
                    tr(
                        "虚线是重力 9.81，淡线是 0.28 的峰值门限；一步就是一个超过门限的峰，两个峰间隔不得短于 0.42 s。峰太矮说明手机拿得太稳（也可能步数漏检），峰太密说明在晃手腕。",
                        "Dashed line is gravity 9.81, faint line is the 0.28 peak threshold; each step is one crossing above it and peaks must be at least 0.42 s apart. Peaks too low mean the phone is held too still (steps may be missed); peaks too close mean the hand is shaking."
                    ),
                    fontSize = 9.5.sp, color = T.mutedDim, lineHeight = 13.sp
                )
            }
            Spacer(Modifier.height(12.dp))

            Panel(tr("为什么单源会漂", "Why single sources drift")) {
                Text(
                    tr(
                        "IMU 只有角速度与比力，二次积分让零偏、标度误差与姿态误差随里程累积（消费级 MEMS 常见 1–5% 路径长度）。" +
                            "GNSS 提供米级绝对位置，但更新只有 1 Hz，且受多径与遮挡影响。视觉相对精度最高，却存在尺度漂移与纯旋转退化。" +
                            "融合的价值不是“平均”，而是互补：惯导给高频与短时精度，绝对源抑制长时漂移。",
                        "An IMU only measures angular rate and specific force; double integration lets bias, scale error and attitude error accumulate with distance (1–5 % of path length is common for consumer MEMS). " +
                            "GNSS gives metre-level absolute position, but only at 1 Hz and with multipath/blockage. Vision has the best relative accuracy yet suffers scale drift and degenerates under pure rotation. " +
                            "Fusion is not averaging but complementing: inertial sensing supplies high-rate, short-term accuracy while absolute sources suppress long-term drift."
                    ),
                    fontSize = 11.5.sp, color = T.muted, lineHeight = 18.sp
                )
            }
            Spacer(Modifier.height(12.dp))
            VersionPanel()
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * 设备与支持范围：这一屏负责把"能不能用、缺什么、误差带怎么算"讲清楚。
 *
 * 判断口径：**没有 ARCore 不是"不支持本机"**。国内普通安卓机没有 Play 服务，
 * 拿不到视觉这一路是常态；只要加速度计和陀螺仪在，就按 IMU + GNSS 两源跑。
 */
@Composable
private fun DevicePanel(device: DeviceInfo, ar: ArStatus, engine: LiveEngine?) {
    val baroOk = device.caps.baro && (engine?.health()?.firstOrNull { it.key == "baro" }?.ok ?: true)
    val badgeColor = when (device.level) {
        SupportLevel.SUPPORTED, SupportLevel.AR_READY -> T.accent
        SupportLevel.IMU_ONLY -> T.accent3
        SupportLevel.LIMITED -> T.accent2
        SupportLevel.DEVELOPMENT -> T.muted
    }
    val badge = when (device.level) {
        SupportLevel.SUPPORTED -> tr("已标定", "calibrated")
        SupportLevel.AR_READY -> tr("三源", "3-source")
        SupportLevel.IMU_ONLY -> tr("两源", "2-source")
        SupportLevel.LIMITED -> tr("仅里程", "distance only")
        SupportLevel.DEVELOPMENT -> tr("开发机", "dev device")
    }

    Panel(
        tr("设备与支持范围", "Device & support"),
        tr("Pixel 基准标定", "Pixel-calibrated")
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    device.displayName,
                    fontSize = 14.sp, color = T.text, fontWeight = FontWeight.SemiBold
                )
                Text(
                    device.maker + " · " + device.code.ifBlank { "unknown" },
                    fontSize = 9.sp, color = T.mutedDim, fontFamily = FontFamily.Monospace
                )
            }
            Box(
                Modifier
                    .background(badgeColor.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(badge, fontSize = 9.5.sp, color = badgeColor, letterSpacing = 0.5.sp)
            }
        }
        Spacer(Modifier.height(11.dp))

        DevRow(
            tr("系统", "OS"),
            "API " + device.sdk + " · Android " + androidName(device.sdk)
        )
        Spacer(Modifier.height(6.dp))
        DevRow(
            tr("双频 GNSS", "Dual-band GNSS"),
            when (device.dualGnss) {
                true -> tr("有（L1+L5，速度观测更稳）", "yes (L1+L5, steadier Doppler)")
                false -> tr("无（仅 L1）", "no (L1 only)")
                else -> tr("未收录", "unknown")
            }
        )
        Spacer(Modifier.height(6.dp))
        DevRow(
            "ARCore",
            when (ar) {
                ArStatus.INSTALLED -> tr("已就绪（视觉可用）", "ready (vision on)")
                ArStatus.NEEDS_SERVICE -> tr("需装/更新 AR 服务", "install/update AR services")
                // 这两档对国内机型是常态，措辞上不能写成"本机坏了"
                ArStatus.NOT_CAPABLE -> tr("无（本机无 AR 服务，不影响测量）", "none (no AR service; measurement unaffected)")
                ArStatus.UNKNOWN -> tr("无（未装 Play 服务，不影响测量）", "none (no Play services; measurement unaffected)")
            }
        )
        Spacer(Modifier.height(6.dp))
        DevRow(
            tr("传感器", "Sensors"),
            // 这一行是技术读数，中英都用同一套缩写，避免中文换行打断对齐
            buildString {
                append(if (device.caps.accel) "ACC" else "no-ACC")
                append(" · ")
                append(if (device.caps.gyro) "GYRO" else "no-GYRO")
                append(" · ")
                append(if (baroOk) "BARO" else "no-BARO")
                if (device.caps.mag) { append(" · MAG") }
            }
        )
        Spacer(Modifier.height(9.dp))

        Text(
            when (device.level) {
                SupportLevel.SUPPORTED -> tr(
                    "Pixel 3+ 全部通过 ARCore 认证、都带气压计，三源与高程是标配。首次使用建议先做一次 10 m 步长标定，误差带会从 ±0.3 m 级别再收一档。",
                    "Every Pixel 3+ is ARCore-certified and carries a barometer, so three-source fusion and altitude are standard. Run a 10 m step calibration first; the band tightens further."
                )
                SupportLevel.AR_READY -> tr(
                    "本机 ARCore 可用，三源（IMU + GNSS + 视觉）都能跑；但不是 Pixel，步长模型未在此机型上标定，误差带请按「未标定」看待，建议先做一次 10 m 步长标定。",
                    "ARCore is available here, so all three sources (IMU + GNSS + vision) run. This is not a Pixel, though: the stride model is uncalibrated for it — treat the band as unverified and run a 10 m step calibration first."
                )
                SupportLevel.IMU_ONLY -> tr(
                    "本机没有 ARCore（国内普通机型都是这样）：视觉这一路缺席，IMU + GNSS 两源照常工作，位移与折返能量，误差带按两源给（典型 1.5–10 m 量级、随距离增长）。要更稳就尽量走直线、少急转，并在开阔处让 GNSS 先收敛。",
                    "No ARCore here (typical for China-market phones): the vision channel is absent, IMU + GNSS still work. Distance and out-and-back are measurable with a two-source band (typically 1.5–10 m, growing with distance). Walk straighter, turn less sharply, and let GNSS converge in the open."
                )
                SupportLevel.LIMITED -> tr(
                    "本机没有陀螺仪：航向无法积分，只能记里程与高程，方向不可用。若要做方向测量，请换一台带陀螺仪的手机；本机上导出的轨迹只有距离意义。",
                    "No gyroscope on this device: heading cannot be integrated, so only distance and altitude are meaningful. Use a gyro-equipped phone for direction work; tracks exported here carry distance only."
                )
                SupportLevel.DEVELOPMENT -> tr(
                    "这是模拟器/开发机：注入的步态与真机不同，界面与链路可以验，精度结论不作数。",
                    "This is an emulator/dev device: injected gait differs from a real walk, so UI and plumbing can be verified but accuracy figures do not count."
                )
            },
            fontSize = 9.sp, color = T.mutedDim, lineHeight = 12.5.sp
        )
    }
}

private fun androidName(sdk: Int): String = when (sdk) {
    28 -> "9"
    29 -> "10"
    30 -> "11"
    31 -> "12"
    32 -> "12L"
    33 -> "13"
    34 -> "14"
    35 -> "15"
    else -> "#" + sdk
}

@Composable
private fun DevRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 10.sp, color = T.mutedDim, modifier = Modifier.weight(1f))
        Text(
            value, fontSize = 9.5.sp,
            color = if (value.contains("不可用") || value.contains("missing") || value.contains("不在") ||
                value.contains("需装") || value.contains("install")
            ) T.accent2 else T.muted,
            fontFamily = FontFamily.Monospace
        )
    }
}

/** 传感器自检：六个通道逐项给可用性 + 实测数值 */
@Composable
private fun HealthPanel(live: LiveState, engine: LiveEngine?) {
    Panel(tr("传感器自检", "Sensor self-check"), tr("不依赖采集", "available anytime")) {
        val rows = engine?.health() ?: emptyList()
        rows.forEachIndexed { i, h ->
            if (i > 0) Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(6.dp).clip(RoundedCornerShape(3.dp))
                        .background(if (h.ok) T.accent else T.danger)
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    healthLabel(h.key), fontSize = 10.5.sp, color = T.text,
                    modifier = Modifier.weight(1f)
                )
                val extra = when (h.key) {
                    "accel" -> when {
                        live.imuHz > 1 -> String.format(Locale.US, "%.0f Hz", live.imuHz)
                        h.ok -> tr("就绪", "ready")
                        else -> tr("不可用", "n/a")
                    }
                    "gyro" -> when {
                        live.calibrated -> String.format(Locale.US, "%.4f rad/s", live.gyroBias)
                        h.ok -> tr("待标定", "uncal")
                        else -> tr("不可用", "n/a")
                    }
                    "baro" -> if (h.ok) tr("已连接", "ok") else tr("不可用", "n/a")
                    "gnss" -> when {
                        !h.ok -> tr("未授权", "denied")
                        live.gnssFixes > 0 -> if (live.gnssSats > 0)
                            String.format(Locale.US, "%.1f m · %d sat", live.gnssAcc, live.gnssSats)
                        else String.format(Locale.US, "%.1f m", live.gnssAcc)
                        else -> tr("等待定位", "no fix")
                    }
                    "camera" -> if (h.ok) tr("已授权", "granted") else tr("未授权", "denied")
                    else -> if (h.ok) "ARCore" else vioText(live.vioKind, live.vioDetail)
                }
                Text(
                    extra,
                    fontSize = 9.5.sp, color = if (h.ok) T.muted else T.danger,
                    fontFamily = FontFamily.Monospace
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            tr(
                "真机采集的每一步都来自这里：任一通道 ✗ 都会有对应的精度代价，自检结果会同时写进采集条的摘要行。",
                "Every step of a real capture comes from these channels: any ✗ costs accuracy, and the capture bar repeats this line while running."
            ),
            fontSize = 9.sp, color = T.mutedDim, lineHeight = 12.sp
        )
    }
}

private fun healthLabel(key: String): String = when (key) {
    "accel" -> tr("加速度计", "Accelerometer")
    "gyro" -> tr("陀螺仪", "Gyroscope")
    "baro" -> tr("气压计", "Barometer")
    "gnss" -> tr("GNSS", "GNSS")
    "camera" -> tr("相机", "Camera")
    else -> tr("视觉 ARCore", "Vision ARCore")
}

/** 步长标定：走已知距离，用步数算出个人步长，之后按固定步长推进 */
@Composable
private fun StepCalibPanel(live: LiveState, engine: LiveEngine?) {
    var dist by remember { mutableStateOf(10.0) }
    val calibrating = live.calibTarget > 0.0
    Panel(tr("步长标定", "Step calibration"), tr("一次标定，之后每步都是这一步", "once is enough")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr("当前模式", "Mode"), fontSize = 10.sp, color = T.mutedDim, modifier = Modifier.weight(1f))
            Text(
                if (live.fixedStep > 0.0) tr(
                    "固定 " + String.format(Locale.US, "%.3f", live.fixedStep) + " m / step",
                    String.format(Locale.US, "fixed %.3f", live.fixedStep) + " m / step"
                )
                else tr("自动 Weinberg K=0.45", "auto Weinberg K=0.45"),
                fontSize = 10.5.sp, color = if (live.fixedStep > 0.0) T.accent else T.muted,
                fontFamily = FontFamily.Monospace
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (d in listOf(5.0, 10.0, 20.0)) {
                TinyChip(
                    label = tr("%.0f m", "%.0f m").format(d),
                    on = d == dist,
                    enabled = !live.running,
                    onClick = { dist = d }
                )
            }
        }
        Spacer(Modifier.height(9.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            CommandButton(
                label = if (calibrating) tr("结束标定", "Finish") else tr("开始标定", "Start"),
                color = if (calibrating) T.accent2 else T.accent,
                enabled = engine != null && (if (calibrating) true else !live.running),
                onClick = {
                    if (calibrating) engine?.finishCalib() else engine?.startCalib(dist)
                },
                modifier = Modifier.weight(1f)
            )
            if (live.fixedStep > 0.0) {
                CommandButton(
                    label = tr("恢复自动", "Auto"),
                    color = T.accent3,
                    enabled = !live.running,
                    onClick = { engine?.setFixedStep(0.0) },
                    modifier = Modifier.weight(0.6f)
                )
            }
        }
        if (calibrating) {
            Spacer(Modifier.height(8.dp))
            Text(
                tr(
                    "已走 " + String.format(Locale.US, "%.0f", live.steps.toDouble()) + " 步 · 目标 " + String.format(Locale.US, "%.0f", live.calibTarget) + " m；走到标记处再按结束",
                    "steps " + live.steps + " · target " + String.format(Locale.US, "%.0f", live.calibTarget) + " m; press stop at the mark"
                ),
                fontSize = 10.sp, color = T.accent2
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            tr(
                "做法：在地上量 " + String.format(Locale.US, "%.0f", dist) + " m，按开始标定，正常步速走到头，按结束标定。步长 = 距离 / 步数，写进本地存储，下次采集直接用它。",
                "How: mark " + String.format(Locale.US, "%.0f", dist) + " m on the ground, press start, walk normally to the mark, press finish. Step length = distance / steps, stored locally and used by every later capture."
            ),
            fontSize = 9.sp, color = T.mutedDim, lineHeight = 12.sp
        )
    }
}

/** 步态波形：一眼看出是"没检测到步"还是"步太密" */
@Composable
private fun WaveView(live: LiveState) {
    val wave = live.wave
    Canvas(Modifier.fillMaxWidth().height(92.dp)) {
        if (wave.size < 8) return@Canvas
        val lo = 7.5f
        val hi = 13.5f
        fun y(v: Float) = (size.height * (1f - ((v - lo) / (hi - lo)))).coerceIn(0f, size.height)
        // 重力线 + 峰值门限
        drawLine(T.lineSoft, Offset(0f, y(9.81f)), Offset(size.width, y(9.81f)), 1f)
        drawLine(
            T.accent2.copy(alpha = 0.35f), Offset(0f, y(9.81f + 0.28f)),
            Offset(size.width, y(9.81f + 0.28f)), 1f
        )
        val path = Path()
        val stride = max(1, wave.size / 300)
        var first = true
        var i = 0
        while (i < wave.size) {
            val x = size.width * (i.toFloat() / (wave.size - 1))
            val yy = y(wave[i])
            if (first) { path.moveTo(x, yy); first = false } else path.lineTo(x, yy)
            i += stride
        }
        drawPath(path, T.accent.copy(alpha = 0.9f), style = Stroke(1.6f, cap = StrokeCap.Round))
    }
}

/** 常驻采集控制条：每个页签都在，按钮永远一屏可见、不用滚动 */
@Composable
fun CaptureBar(live: LiveState, engine: LiveEngine?, onStart: () -> Unit, onStop: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (live.running) T.cardHi else T.card)
            .border(
                1.dp,
                if (live.running) T.danger.copy(alpha = 0.45f) else T.line,
                RoundedCornerShape(14.dp)
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                tr("真机采集", "Field capture"), fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.sp, color = T.text
            )
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(5.dp).clip(RoundedCornerShape(3.dp))
                    .background(if (live.running) T.danger else T.mutedDim)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                if (live.running) tr("运行中", "recording") else tr("未启动", "idle"),
                fontSize = 9.5.sp, color = if (live.running) T.danger else T.mutedDim
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CommandButton(
                label = tr("开始采集", "Start"),
                color = T.accent,
                enabled = !live.running,
                onClick = onStart,
                modifier = Modifier.weight(1f)
            )
            CommandButton(
                label = tr("结束", "Stop"),
                color = T.danger,
                enabled = live.running,
                onClick = onStop,
                modifier = Modifier.weight(0.58f)
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            sensorLine(engine),
            fontSize = 9.sp, color = T.mutedDim, lineHeight = 12.sp
        )
        Text(
            noteText(live) + " · " + vioText(live.vioKind, live.vioDetail),
            fontSize = 9.sp,
            color = if (live.vioKind == VioKind.TRACKING) T.accent2 else T.mutedDim,
            lineHeight = 12.sp
        )
    }
}

private fun sensorLine(engine: LiveEngine?): String {
    val rows = engine?.health() ?: return tr("传感器不可用", "sensors unavailable")
    val short = mapOf(
        "accel" to "IMU", "gyro" to tr("陀螺", "gyro"), "baro" to tr("气压", "baro"),
        "gnss" to "GNSS", "camera" to tr("相机", "cam"), "vision" to tr("视觉", "vis")
    )
    return rows.joinToString(" · ") { (short[it.key] ?: it.key) + (if (it.ok) " ✓" else " ✗") }
}

@Composable
private fun CommandButton(
    label: String,
    color: Color,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val a = if (enabled) 0.18f else 0.05f
    Box(
        modifier
            .height(50.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(color.copy(alpha = a))
            .then(if (enabled) Modifier.clickable { onClick() } else Modifier),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp,
            color = if (enabled) color else T.mutedDim.copy(alpha = 0.5f)
        )
    }
}

@Composable
private fun TinyChip(label: String, on: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (on) T.accent.copy(alpha = 0.16f) else Color(0xFF0B1219))
            .border(1.dp, if (on) T.accent.copy(alpha = 0.5f) else T.lineSoft, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(label, fontSize = 10.sp, color = if (on) T.text else if (enabled) T.muted else T.mutedDim)
    }
}

@Composable
private fun Stage(title: String, body: String) {
    Column(Modifier.padding(bottom = 10.dp)) {
        Text(title, fontSize = 11.5.sp, color = T.text, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(3.dp))
        Text(body, fontSize = 10.5.sp, color = T.muted, lineHeight = 16.sp)
    }
}

@Composable
private fun BoxChip(t: String, c: Color) {
    Box(
        Modifier
            .background(c.copy(alpha = 0.12f), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text(t, fontSize = 11.sp, color = c)
    }
}

