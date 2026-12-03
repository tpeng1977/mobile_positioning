package dev.trident.app.ui

import java.util.Locale

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trident.app.live.LiveState
import dev.trident.app.live.TrackPt
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val trackPaint = Paint().apply { isAntiAlias = true }

/**
 * 只给"画"用的抽稀：等间隔取样，但一定保留最后一个点，
 * 保证曲线末端始终落在当前位置，不会出现"人已经走到头、线还停在半路"。
 */
private fun decimateForDraw(p: List<TrackPt>, max: Int): List<TrackPt> {
    if (p.size <= max) return p
    val stride = (p.size + max - 1) / max
    val out = ArrayList<TrackPt>((p.size / stride) + 2)
    var i = 0
    while (i < p.size) {
        out.add(p[i])
        i += stride
    }
    val last = p[p.size - 1]
    if (out.isEmpty() || out[out.size - 1] !== last) out.add(last)
    return out
}

private fun DrawScope.trackText(s: String, x: Float, y: Float, sizeSp: Float, color: Color, right: Boolean = false) {
    trackPaint.color = android.graphics.Color.argb(
        (color.alpha * 255).toInt(), (color.red * 255).toInt(),
        (color.green * 255).toInt(), (color.blue * 255).toInt()
    )
    trackPaint.textSize = sizeSp.sp.toPx()
    trackPaint.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
    trackPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
    drawContext.canvas.nativeCanvas.drawText(s, x, y, trackPaint)
}

/**
 * 真机自由路径的三维轨迹。
 * 不限形状：折返、绕圈、上下楼都行；拖动旋转、双指缩放，高程轴自动放大。
 */
@Composable
fun LivePath3D(live: LiveState, onClear: () -> Unit, onExport: () -> Unit = {}) {
    val pts = live.track
    // 绘图用抽稀副本：12k 点的全量折线在 10 Hz 重组下会明显掉帧，
    // 1800 点在 1080p 屏上肉眼已看不出差别（端点必定保留）。
    val draw = remember(pts.size, pts.lastOrNull()?.t) { decimateForDraw(pts, 1800) }
    var az by remember { mutableStateOf(0.70f) }
    var el by remember { mutableStateOf(0.56f) }
    var zoom by remember { mutableStateOf(1.0f) }
    // 折返路线会自己压在自己身上：按速度着色时分不清去程和回程。
    // 默认按"时间进度"着色（青→琥珀），加方向箭头，来回两段就能一眼分开。
    var byTime by remember { mutableStateOf(true) }
    val st = remember(pts.size, pts.lastOrNull()?.t) { statOf(pts) }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Spacer(Modifier.height(4.dp))
        Panel(
            title = tr("自由路径 · 三维轨迹", "Free path · 3D track"),
            trailing = if (pts.isEmpty()) tr("等待开始", "waiting") else st.n.toString() + tr(" 点", " pts")
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Metric(String.format(Locale.US, "%.1f", st.dist), "m", tr("路径长度", "path"), T.accent)
                Metric(String.format(Locale.US, "%.2f", st.chord), "m", tr("端点位移", "offset"), T.text)
                Metric(String.format(Locale.US, "%.2f", st.dz), "m", tr("高程落差", "Δz"), T.accent2)
                Metric(clockStr(st.dur), "", tr("时长", "time"), T.muted)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                if (pts.isEmpty())
                    tr(
                        "点“开始采集”即从原点开始记录，路径形状不限：折返、绕圈、进楼、上下层都可以。",
                        "Start begins recording at the origin. Any shape works: fold-backs, loops, entering buildings, up and down floors."
                    )
                else
                    tr(
                        "平均速度 " + String.format(Locale.US, "%.2f", st.vAvg) + " m/s · 高程源 " + zText(live.zKind) +
                            " · 每步一点（≥0.35 m），慢走每 0.5 s 补一点",
                        "avg " + String.format(Locale.US, "%.2f", st.vAvg) + " m/s · altitude: " + zText(live.zKind) +
                            " · a point per step (0.35 m), plus one every 0.5 s when moving slowly"
                    ),
                fontSize = 9.5.sp, color = T.mutedDim, lineHeight = 13.sp
            )
        }

        Spacer(Modifier.height(10.dp))

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Brush.verticalGradient(listOf(Color(0xFF0B131B), Color(0xFF070C12))))
                .border(1.dp, T.line, RoundedCornerShape(14.dp))
        ) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        // 单指拖动 = 旋转视角；双指捏合 = 缩放（看清 1–2 m 的小折返）
                        detectTransformGestures { _, pan, gestureZoom, _ ->
                            az -= pan.x / 300f
                            el = (el - pan.y / 300f).coerceIn(0.06f, 1.48f)
                            zoom = (zoom * gestureZoom).coerceIn(0.6f, 5.0f)
                        }
                    }
            ) {
                drawTrack(draw, az, el, zoom, byTime)
            }

            // 左下角图例
            Column(
                Modifier.align(Alignment.BottomStart).padding(10.dp)
            ) {
                Text(
                    tr(
                        "拖动旋转 · 双指缩放 · 颜色 = " + (if (byTime) "时间" else "水平速度") + " · 箭头 = 行进方向 · 网格 " + gridLabel(draw) +
                            (if (zExagOf(draw) > 1.15) " · 高度轴 ×" + String.format(Locale.US, "%.1f", zExagOf(draw)) else "") +
                            (if (zoom > 1.05f) " · 视图 ×" + String.format(Locale.US, "%.1f", zoom) else ""),
                        "drag to rotate · pinch to zoom · colour = " + (if (byTime) "time" else "speed") +
                            " · arrows = direction · grid " + gridLabel(draw) +
                            (if (zExagOf(draw) > 1.15) " · height ×" + String.format(Locale.US, "%.1f", zExagOf(draw)) else "") +
                            (if (zoom > 1.05f) " · view ×" + String.format(Locale.US, "%.1f", zoom) else "")
                    ),
                    fontSize = 8.5.sp, color = T.mutedDim
                )
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Dot(T.accent3); Text(tr(" 东 ", " E "), fontSize = 8.5.sp, color = T.muted)
                    Dot(T.accent2); Text(tr(" 北 ", " N "), fontSize = 8.5.sp, color = T.muted)
                    Dot(T.accent); Text(tr(" 高 ", " U "), fontSize = 8.5.sp, color = T.muted)
                    Spacer(Modifier.width(8.dp))
                    Dot(T.accent.copy(alpha = 0.45f))
                    Text(tr(" 地面投影", " ground shadow"), fontSize = 8.5.sp, color = T.muted)
                }
            }

            if (pts.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        tr("尚无轨迹", "NO TRACK YET"), fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp, color = T.mutedDim, letterSpacing = 2.sp
                    )
                }
            }

            // 右下：仰角读数
            Text(
                tr("仰角 ", "elev ") + String.format(Locale.US, "%.0f", Math.toDegrees(el.toDouble())) + "° · " +
                    tr("方位 ", "azim ") + String.format(Locale.US, "%.0f", Math.toDegrees(az.toDouble())) + "°",
                modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp),
                fontFamily = FontFamily.Monospace, fontSize = 8.5.sp, color = T.mutedDim
            )
        }

        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MiniButton(tr("俯视", "Top")) { el = 1.45f; az = 0.70f }
            MiniButton(tr("侧视", "Side")) { el = 0.10f; az = 1.57f }
            MiniButton(tr("复位", "Reset")) { az = 0.70f; el = 0.56f; zoom = 1.0f }
            MiniButton(if (byTime) tr("色:时间", "Colour: time") else tr("色:速度", "Colour: speed")) { byTime = !byTime }
            Spacer(Modifier.weight(1f))
            MiniButton(tr("清空", "Clear"), enabled = pts.isNotEmpty()) { onClear() }
            MiniButton(tr("导出", "Export"), enabled = pts.isNotEmpty()) { onExport() }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            if (live.running) tr("记录中 · 停止后曲线仍保留，可继续旋转查看", "recording · the curve stays after stop and can still be rotated")
            else tr("已停止 · 曲线可继续旋转，或清空后重新采集", "stopped · rotate freely, or clear and capture again"),
            fontSize = 9.sp, color = T.mutedDim
        )
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun Dot(c: Color) {
    Box(Modifier.size(width = 8.dp, height = 2.dp).background(c))
}

@Composable
private fun MiniButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (enabled) T.cardHi else T.card)
            .border(1.dp, if (enabled) T.line else Color(0x00000000), RoundedCornerShape(8.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 9.dp, vertical = 5.dp)
    ) {
        Text(
            label, fontSize = 9.5.sp,
            color = if (enabled) T.muted else T.mutedDim.copy(alpha = 0.5f)
        )
    }
}

private fun gridLabel(p: List<TrackPt>): String {
    val ext = extentOf(p)
    val step = pickStep(ext)
    return step.toString() + " m"
}

private fun extentOf(p: List<TrackPt>): Double {
    if (p.isEmpty()) return 30.0
    var mnx = Double.MAX_VALUE; var mxx = -Double.MAX_VALUE
    var mny = Double.MAX_VALUE; var mxy = -Double.MAX_VALUE
    for (q in p) {
        mnx = min(mnx, q.x); mxx = max(mxx, q.x)
        mny = min(mny, q.y); mxy = max(mxy, q.y)
    }
    return max(mxx - mnx, mxy - mny).coerceAtLeast(10.0)
}

private fun pickStep(ext: Double): Int {
    val steps = intArrayOf(2, 5, 10, 20, 50, 100, 200)
    for (s in steps) if (ext / s <= 8.0) return s
    return 500
}

/** 高程放大倍数：竖向占平面尺度约 40%，超过 1 时在图例里标注 */
private fun zExagOf(p: List<TrackPt>): Double {
    if (p.isEmpty()) return 1.0
    var zmin = 0.0; var zmax = 0.0
    for (q in p) { if (q.z < zmin) zmin = q.z; if (q.z > zmax) zmax = q.z }
    val zr = zmax - zmin
    if (zr <= 0.08) return 1.0
    return (extentOf(p) * 0.40 / zr).coerceIn(1.0, 15.0)
}

private fun lerp(a: Color, b: Color, t: Float): Color = Color(
    a.red + (b.red - a.red) * t,
    a.green + (b.green - a.green) * t,
    a.blue + (b.blue - a.blue) * t,
    a.alpha + (b.alpha - a.alpha) * t
)

/**
 * 正交投影：绕 Z 轴转 az、再以仰角 el 俯视。
 * u = x·cosA + y·sinA（屏幕横向），v = (−x·sinA + y·cosA)·sinE + z·cosE（屏幕纵向，向上为负）。
 */
private fun DrawScope.drawTrack(p: List<TrackPt>, az: Float, el: Float, zoom: Float, byTime: Boolean) {
    val ca = cos(az.toDouble()); val sa = sin(az.toDouble())
    val ce = cos(el.toDouble()); val se = sin(el.toDouble())

    val ext = extentOf(p)
    val step = pickStep(ext)
    // 世界包围盒：路径范围 + 网格取整，空时给一个 30 m 的空场地
    var mnx = if (p.isEmpty()) -15.0 else Double.MAX_VALUE
    var mxx = if (p.isEmpty()) 15.0 else -Double.MAX_VALUE
    var mny = if (p.isEmpty()) -15.0 else Double.MAX_VALUE
    var mxy = if (p.isEmpty()) 15.0 else -Double.MAX_VALUE
    for (q in p) {
        mnx = min(mnx, q.x); mxx = max(mxx, q.x)
        mny = min(mny, q.y); mxy = max(mxy, q.y)
    }
    val padXY = max(2.0, ext * 0.12)
    mnx -= padXY; mxx += padXY; mny -= padXY; mxy += padXY

    // 高程自动放大：让竖向大约占到平面尺度的 40%
    var zmin = 0.0; var zmax = 0.0
    for (q in p) { if (q.z < zmin) zmin = q.z; if (q.z > zmax) zmax = q.z }
    val zRange = zmax - zmin
    val xyExt = max(mxx - mnx, mxy - mny)
    val zEx = if (zRange > 0.08) (xyExt * 0.40 / zRange).coerceIn(1.0, 15.0) else 1.0

    fun proj(x: Double, y: Double, z: Double): Pair<Double, Double> {
        val u = x * ca + y * sa
        val v = (-x * sa + y * ca) * se + z * zEx * ce
        return Pair(u, v)
    }

    // 两遍：先算投影包围盒，再定比例尺
    var bbu0 = Double.MAX_VALUE; var bbu1 = -Double.MAX_VALUE
    var bbv0 = Double.MAX_VALUE; var bbv1 = -Double.MAX_VALUE
    fun feed(x: Double, y: Double, z: Double) {
        val (u, v) = proj(x, y, z)
        if (u < bbu0) bbu0 = u; if (u > bbu1) bbu1 = u
        if (v < bbv0) bbv0 = v; if (v > bbv1) bbv1 = v
    }
    for (gx in genGrid(mnx, mxx, step)) { feed(gx, mny, 0.0); feed(gx, mxy, 0.0) }
    for (gy in genGrid(mny, mxy, step)) { feed(mnx, gy, 0.0); feed(mxx, gy, 0.0) }
    for (q in p) { feed(q.x, q.y, q.z); feed(q.x, q.y, 0.0) }

    val padPx = 26f
    val sx = (size.width - 2 * padPx) / max(1e-6, bbu1 - bbu0).toFloat()
    val sy = (size.height - 2 * padPx) / max(1e-6, bbv1 - bbv0).toFloat()
    val s = min(sx, sy).coerceAtLeast(1f) * zoom
    val cu = ((bbu0 + bbu1) / 2).toFloat()
    val cv = ((bbv0 + bbv1) / 2).toFloat()

    fun scr(x: Double, y: Double, z: Double): Offset {
        val (u, v) = proj(x, y, z)
        return Offset(
            size.width / 2 + (u.toFloat() - cu) * s,
            size.height / 2 - (v.toFloat() - cv) * s
        )
    }

    // ① 地面网格（z=0）
    for (gx in genGrid(mnx, mxx, step)) {
        drawLine(Color(0xFF1B2C3A), scr(gx, mny, 0.0), scr(gx, mxy, 0.0), strokeWidth = 1f)
    }
    for (gy in genGrid(mny, mxy, step)) {
        drawLine(Color(0xFF1B2C3A), scr(mnx, gy, 0.0), scr(mxx, gy, 0.0), strokeWidth = 1f)
    }
    // 原点十字（起点所在的 0,0）
    drawLine(Color(0xFF25404F), scr(0.0, mny, 0.0), scr(0.0, mxy, 0.0), strokeWidth = 1.6f)
    drawLine(Color(0xFF25404F), scr(mnx, 0.0, 0.0), scr(mxx, 0.0, 0.0), strokeWidth = 1.6f)

    // ② 三维坐标三向标（东 / 北 / 高）
    val arm = xyExt * 0.18
    drawLine(T.accent3, scr(0.0, 0.0, 0.0), scr(arm, 0.0, 0.0), strokeWidth = 2.4f, cap = StrokeCap.Round)
    drawLine(T.accent2, scr(0.0, 0.0, 0.0), scr(0.0, arm, 0.0), strokeWidth = 2.4f, cap = StrokeCap.Round)
    drawLine(T.accent, scr(0.0, 0.0, 0.0), scr(0.0, 0.0, arm / zEx), strokeWidth = 2.4f, cap = StrokeCap.Round)

    // ③ 比例尺（右上角）：一格网格 = step 米，缩放后长度实时跟随
    run {
        val barPx = (step * s).coerceIn(18f, size.width * 0.45f)
        val x1 = size.width - 16f
        val x0 = x1 - barPx
        val by = 34f
        drawLine(T.mutedDim, Offset(x0, by), Offset(x1, by), 2f)
        drawLine(T.mutedDim, Offset(x0, by - 4f), Offset(x0, by + 4f), 1.6f)
        drawLine(T.mutedDim, Offset(x1, by - 4f), Offset(x1, by + 4f), 1.6f)
        trackText(step.toString() + " m", x1, by - 7f, 8.5f, T.mutedDim, right = true)
    }

    if (p.isEmpty()) return

    // ④ 地面投影（淡线）：判断"绕了多大圈"
    val shadow = Path()
    for ((i, q) in p.withIndex()) {
        val o = scr(q.x, q.y, 0.0)
        if (i == 0) shadow.moveTo(o.x, o.y) else shadow.lineTo(o.x, o.y)
    }
    drawPath(shadow, T.accent.copy(alpha = 0.22f), style = Stroke(width = 1.4f))

    // ⑤ 竖向落点引线：每 1/10 抽一根，帮助读出高度
    val dropEvery = max(1, p.size / 10)
    for ((i, q) in p.withIndex()) {
        if (i % dropEvery != 0) continue
        if (abs(q.z) < 0.02) continue
        drawLine(
            T.accent.copy(alpha = 0.20f), scr(q.x, q.y, q.z), scr(q.x, q.y, 0.0),
            strokeWidth = 1f
        )
    }

    // ⑥ 三维曲线本身：默认按时间进度着色（去程青、回程琥珀），也可切回按水平速度
    var vmax = 0.5
    for (q in p) if (q.v > vmax) vmax = q.v
    val n = p.size
    val stride = max(1, n / 900)
    val chunk = max(1, n / 26)
    var i = 0
    while (i < n - 1) {
        val end = min(n - 1, i + chunk)
        val col: Color
        if (byTime) {
            // 折返路线两段几何重合，只有沿时间轴的色阶能把它们分开
            val frac = ((i + end) / 2.0 / (n - 1).coerceAtLeast(1)).toFloat()
            col = lerp(T.accent, T.accent2, frac.coerceIn(0f, 1f))
        } else {
            var vs = 0.0; var c = 0
            for (k in i..end) { vs += p[k].v; c++ }
            val vAvg = if (c > 0) vs / c else 0.0
            col = lerp(T.accent, T.accent2, (vAvg / vmax).coerceIn(0.0, 1.0).toFloat())
        }
        val path = Path()
        var first = true
        var k = i
        while (k <= end) {
            val o = scr(p[k].x, p[k].y, p[k].z)
            if (first) { path.moveTo(o.x, o.y); first = false } else path.lineTo(o.x, o.y)
            k += stride
        }
        if (end == n - 1) {
            val o = scr(p[end].x, p[end].y, p[end].z)
            path.lineTo(o.x, o.y)
        }
        // 发光底 + 主线条
        drawPath(path, col.copy(alpha = 0.30f), style = Stroke(width = 6f, cap = StrokeCap.Round))
        drawPath(path, col, style = Stroke(width = 2.2f, cap = StrokeCap.Round))
        i = end
    }

    // ⑥b 方向箭头：等间隔放几枚 V 形，沿行进方向指——折返时"回来的那一段"也有方向可读
    if (n >= 8) {
        val arrows = 9
        for (k in 1..arrows) {
            val idx = ((n - 1) * k) / (arrows + 1)
            if (idx < 1) continue
            val a = scr(p[idx - 1].x, p[idx - 1].y, p[idx - 1].z)
            val b = scr(p[idx].x, p[idx].y, p[idx].z)
            val dx = b.x - a.x
            val dy = b.y - a.y
            val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
            if (len < 8f) continue
            val ux = dx / len; val uy = dy / len
            val back = 8f; val wing = 4.5f
            val head = T.text.copy(alpha = 0.8f)
            drawLine(head, b, Offset(b.x - ux * back - uy * wing, b.y - uy * back + ux * wing), 1.6f)
            drawLine(head, b, Offset(b.x - ux * back + uy * wing, b.y - uy * back - ux * wing), 1.6f)
        }
    }

    // ⑦ 起点 / 当前点
    val sp = scr(p.first().x, p.first().y, p.first().z)
    drawCircle(T.text.copy(alpha = 0.85f), radius = 5f, center = sp, style = Stroke(width = 2f))
    drawCircle(Color(0x22000000), radius = 2f, center = sp)
    val ep = scr(p.last().x, p.last().y, p.last().z)
    drawCircle(T.danger.copy(alpha = 0.35f), radius = 12f, center = ep)
    drawCircle(T.danger, radius = 4.5f, center = ep)
}

private fun genGrid(from: Double, to: Double, step: Int): List<Double> {
    val out = ArrayList<Double>()
    var v = Math.floor(from / step) * step
    while (v <= to + 1e-6) { out.add(v); v += step }
    return out
}
