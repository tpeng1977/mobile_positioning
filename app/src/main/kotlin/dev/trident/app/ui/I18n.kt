package dev.trident.app.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.trident.app.live.LiveState
import dev.trident.app.live.NoteKind
import dev.trident.app.live.VioKind
import dev.trident.app.live.ZKind
import java.util.Locale

/**
 * 语言：界面可随时切换，选择写入 SharedPreferences，首次安装跟随系统语言。
 * 所有界面文案都走 tr(中文, English)，改一处即可整屏生效。
 */
enum class Lang(val tag: String, val label: String, val chip: String) {
    ZH("zh", "中文", "中"),
    EN("en", "English", "EN")
}

object I18n {
    private const val PREFS = "trident_prefs"

    var lang by mutableStateOf(Lang.ZH)
        private set

    fun init(ctx: Context) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val saved = sp.getString("lang", null)
        lang = when (saved) {
            "zh" -> Lang.ZH
            "en" -> Lang.EN
            // 没选过：跟随系统语言（中文 → 中文，其余一律英文）
            else -> if (Locale.getDefault().language.equals("zh", true)) Lang.ZH else Lang.EN
        }
    }

    fun set(ctx: Context, l: Lang) {
        lang = l
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("lang", l.tag).apply()
    }

    fun toggle(ctx: Context) = set(ctx, if (lang == Lang.ZH) Lang.EN else Lang.ZH)
}

/** 双语取词：zh 为中文原文，en 为英文译文 */
fun tr(zh: String, en: String): String = if (I18n.lang == Lang.ZH) zh else en

private fun arg(raw: String, vararg a: Any?): String = String.format(Locale.US, raw, *a)

fun zText(k: ZKind): String = when (k) {
    ZKind.BARO -> tr("气压计", "barometer")
    ZKind.GNSS -> tr("GNSS 高程", "GNSS altitude")
    ZKind.NONE -> tr("无高度源（平面）", "no altitude source (planar)")
}

fun zTextShort(k: ZKind): String = when (k) {
    ZKind.BARO -> tr("气压计", "Baro")
    ZKind.GNSS -> tr("GNSS 高程", "GNSS")
    ZKind.NONE -> tr("平面", "Planar")
}

/** 基准资产里的故障模式名（由 bench 生成的固定中文标签），按当前语言映射后显示。 */
fun faultText(name: String): String = when (name) {
    "无注入" -> tr("无注入", "No faults")
    "误读跳步" -> tr("误读跳步", "Misread ID")
    "标记损坏" -> tr("标记损坏", "Damaged marker")
    "脏污段" -> tr("脏污段", "Dirty stretch")
    "旧漆共存" -> tr("旧漆共存", "Old paint")
    "测设偏置" -> tr("测设偏置", "Survey bias")
    "综合注入" -> tr("综合注入", "Combined")
    else -> name
}

fun vioText(k: VioKind, detail: String): String = when (k) {
    VioKind.OFF -> tr("视觉未接入", "vision off")
    VioKind.STOPPED -> tr("已停止", "stopped")
    VioKind.STARTING -> tr("启动中", "starting")
    VioKind.TRACKING -> tr("跟踪中", "tracking")
    VioKind.NO_GPLAY -> tr("无 AR 服务（缺 Play 服务）", "no AR service (no Play services)")
    VioKind.NO_CAPABILITY -> tr("无 ARCore（仅 IMU+GNSS）", "no ARCore (IMU+GNSS only)")
    VioKind.NO_CAMERA -> tr("未授权相机", "camera not granted")
    VioKind.EGL_FAIL -> tr("GL 上下文不可用", "GL context unavailable")
    VioKind.SESSION_FAIL -> tr("会话启动失败", "session failed to start")
    VioKind.ERROR -> if (detail.isBlank()) tr("视觉通道异常", "vision channel error") else detail
}

/** 采集条 / 概览里的一句状态，全部由结构化字段拼出来，保证中英一致。 */
fun noteText(s: LiveState): String = when (s.noteKind) {
    NoteKind.IDLE -> tr("未启动", "not started")
    NoteKind.CALIBRATING -> tr("标定中：请把手机静止放置约 1 秒", "Calibrating: hold the phone still for about 1 s")
    NoteKind.CALIBRATED -> tr(
        "已标定 · 零偏 " + arg("%.4f", s.gyroBias) + " rad/s",
        "Calibrated · bias " + arg("%.4f", s.gyroBias) + " rad/s"
    )
    NoteKind.CALIBRATED_WEAK -> tr(
        "已开始 · 没取到静止零偏，航向会缓慢漂（下次先静置 1 秒再开始）",
        "Started · no still bias captured, heading will drift slowly (hold still for 1 s next time)"
    )
    NoteKind.AUTO_STOPPED -> tr(
        "已停止 · 应用退到后台自动结束，数据已保存到「最近采集」",
        "Stopped · app went to background, run saved to recent captures"
    )
    NoteKind.STOPPED -> tr(
        "已停止 · 位移 " + arg("%.1f", s.x) + ", " + arg("%.1f", s.y) + " m · 里程 " +
            arg("%.1f", s.travelled) + " m · " + s.track.size + " 点",
        "Stopped · offset " + arg("%.1f", s.x) + ", " + arg("%.1f", s.y) + " m · path " +
            arg("%.1f", s.travelled) + " m · " + s.track.size + " pts"
    )
    NoteKind.CLEARED -> if (s.running) {
        tr("轨迹已清空 · 当前位置即新原点", "Track cleared · current position is the new origin")
    } else {
        tr("已清空 · 等待开始", "Cleared · waiting to start")
    }
    NoteKind.GNSS_OFF -> tr("GNSS 已关闭", "GNSS disabled")
    NoteKind.CALIB_RUNNING -> tr(
        "步长标定中：走到 " + arg("%.0f", s.calibTarget) + " m 标记后按结束",
        "Step calibration: walk to the " + arg("%.0f", s.calibTarget) + " m mark, then stop"
    )
    NoteKind.CALIB_FAILED -> tr("标定失败：步数太少，请走完再结束", "Calibration failed: too few steps")
}
