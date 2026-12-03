package dev.trident.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trident.app.BuildConfig
import dev.trident.app.data.CrashLog
import dev.trident.app.data.Prefs
import dev.trident.app.data.RunRecord
import dev.trident.app.data.ScenarioData
import dev.trident.app.live.LiveState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max

/**
 * 首页：真机采集的即时结果 + 实时状态 + 最近采集 + 离线历史对照 + 版本信息。
 * 这里不含任何"预设路线"入口——路线完全由真机使用者自己决定。
 */
@Composable
fun LiveOverview(live: LiveState, refs: List<ScenarioData>, runs: List<RunRecord> = emptyList()) {
    val pts = live.track
    val st = remember(pts.size, pts.lastOrNull()?.t) { statOf(pts) }
    // 运行中按引擎走表计时；停下后才回到"轨迹首末点"的统计值
    val durShown = if (live.running) maxOf(st.dur, live.runSec) else st.dur

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(4.dp))

        Panel(
            tr("本次采集", "This run"),
            if (live.running) tr("记录中", "recording")
            else if (pts.isEmpty()) tr("等待开始", "waiting") else tr("已结束", "finished")
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Metric(String.format(Locale.US, "%.1f", st.dist), "m", tr("路径长度", "path"), T.accent)
                Metric(String.format(Locale.US, "%.2f", st.chord), "m", tr("端点位移", "offset"), T.text)
                Metric(String.format(Locale.US, "%.2f", st.dz), "m", tr("高程落差", "Δz"), T.accent2)
                Metric(clockStr(durShown), "", tr("时长", "time"), T.muted)
            }
            Spacer(Modifier.height(7.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tr("模型误差带", "model band"),
                    fontSize = 9.sp, color = T.mutedDim
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "±" + String.format(Locale.US, "%.2f", sigmaOf(st)) + " m",
                    fontSize = 10.sp, color = T.accent2, fontFamily = FontFamily.Monospace
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (pts.isEmpty())
                    tr(
                        "点上方「开始采集」，从当前位置作为原点开始记录；折返、绕圈、上下楼都可以，曲线见「实采」页。",
                        "Press Start above; the current spot becomes the origin. Fold-backs, loops, stairs — any shape works, see the Live tab for the 3D curve."
                    )
                else
                    tr(
                        "平均速度 " + String.format(Locale.US, "%.2f", st.vAvg) + " m/s · " + st.n +
                            " 个轨迹点 · 位移=步长×航向累加 · 高程源 " + zText(live.zKind),
                        "avg " + String.format(Locale.US, "%.2f", st.vAvg) + " m/s · " + st.n +
                            " points · offset = step length × heading · altitude: " + zText(live.zKind)
                    ),
                fontSize = 9.5.sp, color = T.mutedDim, lineHeight = 13.sp
            )
            if (live.running && live.steps == 0) {
                Spacer(Modifier.height(5.dp))
                Text(
                    tr(
                        "还没检测到步伐：把手机握在手里自然摆动，或放进口袋/包里走几步。",
                        "No steps detected yet: swing the phone naturally in your hand, or carry it in a pocket/bag and walk a few steps."
                    ),
                    fontSize = 9.5.sp, color = T.accent2, lineHeight = 13.sp
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Panel(tr("实时状态", "Live state"), tr("同一套 ESKF 在手机上运行", "the same ESKF running on the phone")) {
            if (!live.calibrated) {
                Text(
                    tr(
                        "尚未标定：把手机静止放置约 1 秒，等采集条出现「已标定 · 零偏 x.xxxx rad/s」。",
                        "Not calibrated yet: hold the phone still for about 1 s until the capture bar shows “Calibrated · bias x.xxxx rad/s”."
                    ),
                    fontSize = 10.5.sp, color = T.muted, lineHeight = 16.sp
                )
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric(
                        String.format(Locale.US, "%.1f", live.x) + ", " +
                            String.format(Locale.US, "%.1f", live.y),
                        "m", tr("位移 E, N", "offset E, N"), T.accent
                    )
                    Metric(String.format(Locale.US, "%.1f", live.yawDeg), "°", tr("相对航向", "heading"), T.text)
                    Metric(String.format(Locale.US, "%.0f", live.imuHz), "Hz", tr("IMU 采样", "IMU rate"), T.accent3)
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric(live.steps.toString(), "", tr("步数", "steps"), T.text)
                    Metric(String.format(Locale.US, "%.2f", live.stepLen), "m", tr("步长", "step len"), T.muted)
                    Metric(String.format(Locale.US, "%.2f", live.cadence), "Hz", tr("步频", "cadence"), T.muted)
                    Metric(String.format(Locale.US, "%.2f", live.speed), "m/s", tr("速度", "speed"), T.muted)
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric(live.gnssFixes.toString(), "", tr("GNSS 定位", "GNSS fixes"), T.accent3)
                    Metric(String.format(Locale.US, "%.2f", live.vioDist), "m", tr("视觉里程", "VIO path"), T.accent2)
                    Metric(live.vioUpdates.toString(), "", tr("视觉观测", "VIO updates"), T.accent2)
                    Metric(String.format(Locale.US, "%.1f", live.vioHz), "Hz", tr("视觉更新率", "VIO rate"), T.accent2)
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric(String.format(Locale.US, "%.2f", live.z), "m", tr("高程", "up"), T.accent2)
                    Metric(String.format(Locale.US, "%.2f", live.travelled), "m", tr("PDR 里程", "PDR path"), T.muted)
                    Metric(zTextShort(live.zKind), "", tr("高程源", "altitude src"), T.muted)
                    Metric(
                        (if (live.track.isEmpty()) 0 else live.track.size).toString(), "",
                        tr("轨迹点", "points"), T.muted
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(noteText(live), fontSize = 9.sp, color = T.mutedDim, lineHeight = 12.sp)
            }
        }

        Spacer(Modifier.height(10.dp))

        // ---- GNSS 质量：说清它在本应用里能干什么、不能干什么 ----
        Panel(tr("GNSS 质量", "GNSS quality"), tr("只用于定原点 / 测速 / 高程", "origin · Doppler speed · altitude only")) {
            if (!live.gnssOn) {
                Text(
                    tr(
                        "未授权定位：位移仍由 IMU + 步态推算，不影响本次测量，但没有绝对原点。",
                        "Location not granted: the offset is still derived from IMU + steps, but there is no absolute origin."
                    ),
                    fontSize = 10.sp, color = T.accent2, lineHeight = 14.sp
                )
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Metric(String.format(Locale.US, "%.1f", live.gnssAcc), "m", tr("水平精度", "accuracy"), T.accent3)
                    Metric(live.gnssSats.toString(), "", tr("卫星数", "satellites"), T.accent3)
                    Metric(live.gnssFixes.toString(), "", tr("累计定位", "fixes"), T.muted)
                    Metric(sigmaOf(st).let { String.format(Locale.US, "%.0f", it * 100) }, "cm", tr("本机误差带", "band"), T.accent2)
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    when {
                        live.gnssFixes == 0 -> tr(
                            "等待首个定位：室外开阔处通常 5–30 s；定位之前位移仍由步长 × 航向给出，只是没有绝对原点。",
                            "Waiting for the first fix (typically 5–30 s outdoors); the offset still comes from step length × heading, just without an absolute origin."
                        )
                        live.gnssAcc > 5.0 -> tr(
                            "当前精度 " + String.format(Locale.US, "%.1f", live.gnssAcc) + " m，大于 5 m：绝对位置不可用于厘米级校核，本应用也不会把它灌进位置状态。",
                            "Accuracy " + String.format(Locale.US, "%.1f", live.gnssAcc) + " m is worse than 5 m: never used to correct the offset position, only for the origin."
                        )
                        else -> tr(
                            "民用 GNSS 的 3–5 m 绝对误差对 1–10 m 级位移是灾难，所以本应用只取它的①原点②多普勒速度③高程，位置一律由步长×航向推算。",
                            "Civilian GNSS carries 3–5 m absolute error, fatal for 1–10 m measurements; only the origin, Doppler speed and altitude are used — position comes from step length × heading."
                        )
                    },
                    fontSize = 9.5.sp, color = T.mutedDim, lineHeight = 13.sp
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // ---- 最近采集：多次测量之间的对比 ----
        Panel(tr("最近采集", "Recent runs"), tr("本地保存最近 8 次", "last 8 kept on device")) {
            if (runs.isEmpty()) {
                Text(
                    tr("还没有记录。完成一次采集后，这里会出现时间、端点位移与步数，方便对齐同一个距离做复测。",
                        "Nothing yet. After a capture, time, offset and steps appear here so the same distance can be re-measured."),
                    fontSize = 10.sp, color = T.mutedDim, lineHeight = 14.sp
                )
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("时间", "time"), Modifier.weight(1.3f), fontSize = 9.sp, color = T.mutedDim)
                    Text(tr("端点位移", "offset"), Modifier.weight(1f), fontSize = 9.sp, color = T.mutedDim)
                    Text(tr("路径", "path"), Modifier.weight(0.9f), fontSize = 9.sp, color = T.mutedDim)
                    Text(tr("步数", "steps"), Modifier.weight(0.7f), fontSize = 9.sp, color = T.mutedDim)
                    Text(tr("步长", "step"), Modifier.weight(0.9f), fontSize = 9.sp, color = T.mutedDim)
                }
                Spacer(Modifier.height(5.dp))
                val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
                for ((i, r) in runs.take(5).withIndex()) {
                    val prev = runs.getOrNull(i + 1)
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(fmt.format(Date(r.stamp)), Modifier.weight(1.3f), fontSize = 9.5.sp, color = T.muted)
                        Text(
                            String.format(Locale.US, "%.2f", r.chord),
                            Modifier.weight(1f), fontSize = 10.sp,
                            color = if (prev != null && r.chord > prev.chord * 1.15) T.accent2 else T.accent,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(String.format(Locale.US, "%.1f", r.dist), Modifier.weight(0.9f), fontSize = 9.5.sp, color = T.mutedDim)
                        Text(r.steps.toString(), Modifier.weight(0.7f), fontSize = 9.5.sp, color = T.mutedDim)
                        Text(String.format(Locale.US, "%.2f", r.stepLen), Modifier.weight(0.9f), fontSize = 9.5.sp, color = T.mutedDim)
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    tr("位移明显大于上一次（琥珀色）说明同一段路测出了不同结果，先看步数与步长两列。",
                        "An offset clearly larger than the previous run (amber) means the same walk measured differently — check steps and step length first."),
                    fontSize = 9.sp, color = T.mutedDim, lineHeight = 12.sp
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Panel(tr("离线基准对照", "Offline benchmark"), tr("历史仿真 · 不对采集设限", "simulated · no constraint on capture")) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("场景", "scene"), Modifier.weight(1.5f), fontSize = 9.sp, color = T.mutedDim)
                Text(tr("中位", "median"), Modifier.weight(0.8f), fontSize = 9.sp, color = T.mutedDim)
                Text("P95", Modifier.weight(0.8f), fontSize = 9.sp, color = T.mutedDim)
                Text(tr("三源组合", "triple"), Modifier.weight(1.0f), fontSize = 9.sp, color = T.mutedDim)
            }
            Spacer(Modifier.height(6.dp))
            for (sc in refs) {
                val c = sc.config("I+G+V") ?: sc.configs.firstOrNull()
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(sceneLabel(sc.key), Modifier.weight(1.5f), fontSize = 10.sp, color = T.text)
                    Text(
                        c?.let { String.format(Locale.US, "%.2f", it.median) } ?: "—",
                        Modifier.weight(0.8f), fontSize = 10.sp, color = T.accent,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        c?.let { String.format(Locale.US, "%.2f", it.p95) } ?: "—",
                        Modifier.weight(0.8f), fontSize = 10.sp, color = T.muted,
                        fontFamily = FontFamily.Monospace
                    )
                    Text(
                        (c?.trials?.size ?: 0).toString() + tr(" 次", ""),
                        Modifier.weight(1.0f), fontSize = 9.5.sp, color = T.mutedDim
                    )
                }
            }
            Spacer(Modifier.height(7.dp))
            Text(
                tr(
                    "这两组是离线仿真的固定路线（100 m 双程 / 闭环），只用于标注算法上限；" +
                        "真机采集不要求任何形状，全部以「实采」页的三维曲线为准。",
                    "These two are fixed simulated routes (100 m out-and-back / loop) that only mark the algorithm's ceiling; real captures need no shape at all — the 3D curve on the Live tab is the result."
                ),
                fontSize = 9.sp, color = T.mutedDim, lineHeight = 12.sp
            )
        }

        Spacer(Modifier.height(10.dp))
        VersionPanel()
        Spacer(Modifier.height(16.dp))
    }
}

/** 误差带：模型误差 2.5% 里程 + 2% 端点距离 + 0.2 m 基底（步长标定后可再降） */
private fun sigmaOf(st: PathStat): Double {
    if (st.n <= 1) return 0.0
    return 0.025 * st.dist + 0.02 * st.chord + 0.20
}

private fun sceneLabel(key: String): String = when {
    key.contains("OUT") -> tr("100 m 往返", "100 m out-and-back")
    key.contains("LOOP") -> tr("100 m 闭环", "100 m loop")
    else -> key
}

/** 版本与构建信息：每次编译都会刷新 */
@Composable
fun VersionPanel() {
    val ctx = LocalContext.current
    // 崩溃日志文件在 IO 线程读：主线程只负责显示，冷启动不会因为磁盘慢卡一帧
    var crashShown by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        crashShown = withContext(Dispatchers.IO) { CrashLog.last(ctx) }
    }
    Panel(tr("版本与构建", "Version"), tr("每次编译自动递增", "auto-incremented")) {
        InfoRow(tr("版本名", "versionName"), BuildConfig.VERSION_NAME)
        Spacer(Modifier.height(5.dp))
        InfoRow("versionCode", BuildConfig.VERSION_CODE.toString())
        Spacer(Modifier.height(5.dp))
        InfoRow(tr("编译时间", "build time"), BuildConfig.BUILD_TIME)
        Spacer(Modifier.height(5.dp))
        InfoRow(tr("构建标识", "build stamp"), BuildConfig.BUILD_STAMP)
        Spacer(Modifier.height(5.dp))
        InfoRow(tr("应用包名", "package"), "dev.trident.app")
        Spacer(Modifier.height(5.dp))
        InfoRow(tr("支持范围", "support"), tr("Pixel 3 及以上 · minSdk 28", "Pixel 3+ · minSdk 28"))
        Spacer(Modifier.height(5.dp))
        InfoRow(tr("估计器", "estimator"), tr("ESKF 15 维 · PDR · ZUPT", "ESKF 15-state · PDR · ZUPT"))
        Spacer(Modifier.height(5.dp))
        InfoRow(tr("语言", "language"), I18n.lang.label)
        crashShown?.let { c ->
            Spacer(Modifier.height(9.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    tr("上次崩溃", "last crash") + " · " + c,
                    fontSize = 8.5.sp, color = T.accent2, lineHeight = 11.sp,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    tr("清除", "clear"),
                    fontSize = 8.5.sp, color = T.mutedDim,
                    modifier = Modifier.clickable {
                        CrashLog.clear(ctx)
                        crashShown = null
                    }
                )
            }
        }
    }
}

@Composable
private fun InfoRow(k: String, v: String) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(k, fontSize = 10.sp, color = T.mutedDim, modifier = Modifier.weight(0.75f))
        Text(
            v,
            fontSize = 10.sp, color = T.text,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1.6f)
        )
    }
}
