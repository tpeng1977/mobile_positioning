package dev.trident.app.ui

import java.util.Locale

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.trident.app.data.FidData
import dev.trident.app.data.FidModeRow
import kotlin.math.log10
import kotlin.math.max

private val mPaint = Paint().apply { isAntiAlias = true }

private fun DrawScope.mt(
    s: String,
    x: Float,
    y: Float,
    sizeSp: Float,
    color: Color,
    align: Paint.Align = Paint.Align.LEFT,
    bold: Boolean = false
) {
    mPaint.color = android.graphics.Color.argb(
        (color.alpha * 255).toInt(), (color.red * 255).toInt(),
        (color.green * 255).toInt(), (color.blue * 255).toInt()
    )
    mPaint.textSize = sizeSp.sp.toPx()
    mPaint.textAlign = align
    mPaint.typeface = if (bold) Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) else Typeface.MONOSPACE
    drawContext.canvas.nativeCanvas.drawText(s, x, y, mPaint)
}

private fun n1(v: Double): String = if (v >= 100) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.2f", v)

@Composable
fun MarkerScreen(fid: FidData) {
    val clean = fid.modes.firstOrNull() ?: return

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Spacer(Modifier.height(6.dp))

        // ---------- 主结论 ----------
        Panel {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Kicker(tr("靶标 + 惯导 · 稳态 ATE", "FIDUCIAL + INS · STEADY ATE"))
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            String.format(Locale.US, "%.2f", clean.ateSteady),
                            fontFamily = FontFamily.Monospace, fontSize = 44.sp,
                            fontWeight = FontWeight.SemiBold, color = T.accent
                        )
                        Text(
                            " m", fontSize = 14.sp, color = T.muted,
                            modifier = Modifier.padding(bottom = 8.dp, start = 2.dp)
                        )
                    }
                    Text(
                        String.format(Locale.US, "%.0f", fid.length) + tr(" m 隧道 · ", " m tunnel · ") +
                            String.format(Locale.US, "%.0f", fid.speed) + " m/s · " + tr("全程无 GNSS", "no GNSS at all"),
                        fontSize = 11.sp, color = T.muted
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(tr("终点误差", "END ERROR"), fontSize = 9.sp, color = T.mutedDim, letterSpacing = 1.sp)
                    Text(String.format(Locale.US, "%.3f", clean.median), style = numStyle, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(tr("全系统最差", "WORST"), fontSize = 9.sp, color = T.mutedDim, letterSpacing = 1.sp)
                    Text(String.format(Locale.US, "%.2f", clean.worst), style = numStyle, fontSize = 15.sp, color = T.muted)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Metric(String.format(Locale.US, "%.1f", clean.fixRate * 100) + "%", "", tr("采信率", "accept rate"), T.accent)
                Metric(
                    clean.falseAccepts.toString(), "",
                    tr("误采信 / 8 次", "false / 8"), if (clean.falseAccepts > 0) T.danger else T.muted
                )
                Metric(
                    (clean.rejects + clean.fixes).toString(), "",
                    tr("判定次数", "decisions"), T.accent3
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ---------- 注入实验 ----------
        Panel(
            tr("注入实验 · 稳态 ATE", "INJECTED FAULTS · STEADY ATE"),
            tr("%d 次/模式 · 10 m 一枚", "%d per mode · 10 m spacing").format(fid.trials)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height((fid.modes.size * 27 + 26).dp)
            ) { ModeBars(fid.modes, clean.ateSteady) }
            Spacer(Modifier.height(8.dp))
            Text(
                tr(
                    "唯一压不下去的是测设偏置：偏置本身 0.35 m，误差就停在 0.44 m。" +
                        "所有门限都是相对预测的，整体平移对它不可观测。",
                    "The only term that cannot be suppressed is the layout bias: with a 0.35 m bias the error stays at 0.44 m. " +
                        "All gates are relative to prediction, so a global shift is unobservable to them."
                ),
                fontSize = 10.5.sp, color = T.muted, lineHeight = 16.sp
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---------- 间距 ----------
        Panel(
            tr("布设间距 · 越稀越省，越稀越脆", "MARKER SPACING · SPARSER, CHEAPER, FRAGILE"),
            tr("稳态 ATE 与捕获瞬态", "steady ATE vs acquisition transient")
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(158.dp)
            ) { SpacingBars(fid) }
            Spacer(Modifier.height(6.dp))
            Text(
                tr(
                    "50 m 一枚时稳态仍只有 0.15 m：两次观测相隔 1.25 s，靠非完整约束（横向速度为 0）" +
                        "与重力方向把航向钉住，桥接误差只有厘米级。代价出现在捕获阶段——第一枚标记之前没有任何绝对信息。",
                    "At one marker every 50 m the steady error is still 0.15 m: observations are 1.25 s apart, and heading is held by the non-holonomic constraint " +
                        "(zero lateral velocity) plus gravity, so bridging error is centimetres. The cost is the acquisition phase — before the first marker there is no absolute information at all."
                ),
                fontSize = 10.5.sp, color = T.muted, lineHeight = 16.sp
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---------- 单源退化 ----------
        Panel(
            tr("拿掉靶标会怎样", "WHAT HAPPENS WITHOUT MARKERS"),
            tr("同一块 IMU，只差绝对观测", "same IMU, only the absolute observation removed")
        ) {
            SingleRow(tr("仅 IMU（50 s 无绝对观测）", "IMU only (50 s, no absolute fix)"), fid.imuOnly.ateSteady, fid.imuOnly.median, T.danger)
            Spacer(Modifier.height(10.dp))
            SingleRow(tr("仅靶标（无惯导桥接）", "markers only (no inertial bridging)"), fid.fidOnly.ateSteady, fid.fidOnly.median, T.accent3)
            Spacer(Modifier.height(8.dp))
            Text(
                tr(
                    "惯导单独跑 50 s 后终点偏 1.6 km——不是算法没调好，是消费级陀螺的零偏不可观测：" +
                        "没有绝对参考，航向误差随时间线性增长，位移误差按时间的平方增长。",
                    "Running inertial alone for 50 s ends 1.6 km away — not a tuning issue but the unobservable bias of a consumer gyro: " +
                        "without an absolute reference heading error grows linearly in time and position error grows with time squared."
                ),
                fontSize = 10.5.sp, color = T.muted, lineHeight = 16.sp
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---------- 误差曲线 ----------
        Panel(
            tr("误差随行程 · 综合注入样本", "ERROR ALONG THE RUN · COMBINED FAULTS"),
            tr("误读 + 损坏 + 脏污 + 旧漆 + 偏置", "misread + damaged + dirty + overpainted + bias")
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(160.dp)
            ) { DriftCurve(fid.sample.err) }
            Spacer(Modifier.height(6.dp))
            Text(
                tr(
                    "起点 10 s 内抬升到 0.5 m（损坏段连续 3 枚缺失 + 起步捕获），中段回落 0.1 m；" +
                        "20–35 s 的台阶来自脏污段与旧漆段，读到下一枚标记即回落；末段基线 0.28 m " +
                        "正是 0.25 m 测设偏置的模长——门限看不见的那一部分。",
                    "The first 10 s rise to 0.5 m (three consecutive missing markers plus acquisition), then fall back to 0.1 m; " +
                        "the steps at 20–35 s come from the dirty and over-painted markers and recover at the next read; the 0.28 m end baseline " +
                        "is exactly the norm of the 0.25 m layout bias — the part gates cannot see."
                ),
                fontSize = 10.5.sp, color = T.muted, lineHeight = 16.sp
            )
        }

        Spacer(Modifier.height(12.dp))

        // ---------- 判据 ----------
        Panel(
            tr("为什么读错会被挡住", "WHY A MISREAD IS REJECTED"),
            tr("判据不是字认得对不对，而是几何自洽", "not text recognition but geometric consistency")
        ) {
            CodeLine("Δs = (编号推出的弧长 - 惯导预测弧长) - PnP 实测距离")
            Spacer(Modifier.height(6.dp))
            Text(
                tr(
                    "读错一枚编号，弧长差立刻变成 10 m，而实测距离没有变，Δs 当场差 10 m。" +
                        "门限取 max(0.6 m, 3σ)，正常态 σ≈0.02 m，相当于 16σ；误读 3% 的实验里误采信为 0。",
                    "Misreading one ID shifts the arc-length difference by 10 m while the measured range stays put, so Δs is off by 10 m at once. " +
                        "The gate is max(0.6 m, 3σ); in the healthy case σ≈0.02 m, i.e. 16σ, and in the 3 % misread experiment false accepts stayed at zero."
                ),
                fontSize = 10.5.sp, color = T.muted, lineHeight = 16.sp
            )
        }

        Spacer(Modifier.height(18.dp))
    }
}

@Composable
private fun SingleRow(label: String, ate: Double, end: Double, color: Color) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, fontSize = 11.sp, color = T.text, modifier = Modifier.weight(1f))
            Text(
                if (ate > 100) String.format(Locale.US, "%.0f m", ate) else String.format(Locale.US, "%.2f m", ate),
                fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = color
            )
        }
        Spacer(Modifier.height(5.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(T.lineSoft, RoundedCornerShape(2.dp))
        ) {
            val frac = ((log10(max(ate, 0.01)) + 2.0) / 3.0).coerceIn(0.02, 1.0)
            Box(
                Modifier
                    .fillMaxWidth(frac.toFloat())
                    .height(3.dp)
                    .background(color, RoundedCornerShape(2.dp))
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            tr("终点 ", "end ") + (if (end > 100) String.format(Locale.US, "%.0f m", end) else String.format(Locale.US, "%.2f m", end)),
            fontSize = 9.5.sp, color = T.mutedDim
        )
    }
}

@Composable
private fun CodeLine(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(Color(0xFF0A1118), RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(text, fontFamily = FontFamily.Monospace, fontSize = 10.5.sp, color = T.accent, lineHeight = 15.sp)
    }
}

// ---------------------------------------------------------------------------------------------
// 注入实验横向条形图（含 CLEAN 基准虚线）
// ---------------------------------------------------------------------------------------------
@Composable
private fun ModeBars(modes: List<FidModeRow>, baseline: Double) {
    val maxV = max(modes.maxOf { it.ateSteady } * 1.3, baseline * 2)
    val baseLabel = tr("基准 ", "base ")
    Canvas(Modifier.fillMaxSize()) {
        val nameW = 82.dp.toPx()
        val valW = 34.dp.toPx()
        val padT = 16.dp.toPx()
        val h = size.height - padT - 8.dp.toPx()
        val barW = size.width - nameW - valW
        val rowH = h / modes.size
        val bar = (rowH * 0.44f).coerceAtMost(11.dp.toPx())

        val bx = nameW + (baseline / maxV * barW).toFloat()
        drawLine(
            color = T.accent.copy(alpha = 0.5f),
            start = Offset(bx, padT - 4.dp.toPx()),
            end = Offset(bx, padT + h),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
        )
        mt(baseLabel + n1(baseline), bx, padT - 7.dp.toPx(), 8f, T.accent, Paint.Align.CENTER)

        for ((i, m) in modes.withIndex()) {
            val cy = padT + rowH * (i + 0.45f)
            val col = if (i == 0) T.accent else if (m.ateSteady > baseline * 1.3) T.accent2 else T.accent.copy(alpha = 0.7f)
            mt(faultText(m.name), 0f, cy + 3.5.dp.toPx(), 9.5f, if (i == 0) T.text else T.muted, bold = i == 0)
            drawRoundRect(
                Color(0xFF0B1219), Offset(nameW, cy - bar / 2), Size(barW, bar),
                CornerRadius(bar / 2)
            )
            val wpx = (m.ateSteady / maxV * barW).toFloat()
            drawRoundRect(
                col, Offset(nameW, cy - bar / 2), Size(max(wpx, 2f), bar), CornerRadius(bar / 2)
            )
            mt(n1(m.ateSteady), size.width, cy + 3.5.dp.toPx(), 9.5f, col, Paint.Align.RIGHT, true)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// 间距：柱状（稳态 ATE）+ 捕获瞬态标注
// ---------------------------------------------------------------------------------------------
@Composable
private fun SpacingBars(fid: FidData) {
    val yLabel = tr("稳态 ATE / m", "steady ATE / m")
    val acq = tr("捕获 ", "acq ")
    Canvas(Modifier.fillMaxSize()) {
        val padL = 34.dp.toPx()
        val padR = 8.dp.toPx()
        val padT = 18.dp.toPx()
        val padB = 34.dp.toPx()
        val w = size.width - padL - padR
        val h = size.height - padT - padB
        val maxV = 0.4

        var g = 0.0
        while (g <= maxV + 1e-9) {
            val y = padT + h - (g / maxV * h).toFloat()
            drawLine(T.lineSoft, Offset(padL, y), Offset(padL + w, y), 1.dp.toPx())
            mt(String.format(Locale.US, "%.1f", g), padL - 5.dp.toPx(), y + 3.dp.toPx(), 8.5f, T.mutedDim, Paint.Align.RIGHT)
            g += 0.1
        }
        mt(yLabel, padL, 11.dp.toPx(), 8.5f, T.mutedDim)

        val n = fid.spacing.size
        val slot = w / n
        val bw = slot * 0.34f
        for ((i, s) in fid.spacing.withIndex()) {
            val cx = padL + slot * (i + 0.5f)
            val bh = (s.ateSteady / maxV * h).toFloat().coerceAtLeast(2f)
            drawRoundRect(
                T.accent.copy(alpha = 0.85f), Offset(cx - bw / 2, padT + h - bh), Size(bw, bh),
                CornerRadius(3.dp.toPx())
            )
            mt(n1(s.ateSteady), cx, padT + h - bh - 6.dp.toPx(), 9f, T.text, Paint.Align.CENTER, true)
            mt(String.format(Locale.US, "%.0f m", s.spacing), cx, padT + h + 14.dp.toPx(), 9.5f, T.muted, Paint.Align.CENTER)
            mt(acq + String.format(Locale.US, "%.1f", s.max), cx, padT + h + 26.dp.toPx(), 8f, T.mutedDim, Paint.Align.CENTER)
        }
    }
}

// ---------------------------------------------------------------------------------------------
// 误差随时间
// ---------------------------------------------------------------------------------------------
@Composable
private fun DriftCurve(err: List<Pair<Double, Double>>) {
    val yLabel = tr("|Δp| / m", "|Δp| / m")
    val xLabel = tr("时间 / s", "time / s")
    Canvas(Modifier.fillMaxSize()) {
        if (err.size < 2) return@Canvas
        val padL = 40.dp.toPx()
        val padR = 10.dp.toPx()
        val padT = 16.dp.toPx()
        val padB = 26.dp.toPx()
        val w = size.width - padL - padR
        val h = size.height - padT - padB

        val maxT = err.last().first.coerceAtLeast(1.0)
        val maxE = max(err.maxOf { it.second } * 1.18, 0.3)

        var g = 0.0
        while (g <= maxE) {
            val y = padT + h - (g / maxE * h).toFloat()
            drawLine(T.lineSoft, Offset(padL, y), Offset(padL + w, y), 1.dp.toPx())
            mt(String.format(Locale.US, "%.2f", g), padL - 5.dp.toPx(), y + 3.dp.toPx(), 8.5f, T.mutedDim, Paint.Align.RIGHT)
            g += if (maxE <= 0.4) 0.1 else 0.25
        }
        var d = 0.0
        while (d <= maxT) {
            val x = padL + (d / maxT * w).toFloat()
            drawLine(T.lineSoft, Offset(x, padT), Offset(x, padT + h), 1.dp.toPx())
            mt(String.format(Locale.US, "%.0f", d), x, padT + h + 13.dp.toPx(), 8.5f, T.mutedDim, Paint.Align.CENTER)
            d += 10
        }
        mt(yLabel, padL, 9.dp.toPx(), 8.5f, T.mutedDim)
        mt(xLabel, padL + w, 9.dp.toPx(), 8.5f, T.mutedDim, Paint.Align.RIGHT)

        val line = Path()
        val fill = Path()
        for ((i, p) in err.withIndex()) {
            val x = padL + (p.first / maxT * w).toFloat()
            val y = padT + h - (p.second / maxE * h).toFloat()
            if (i == 0) {
                line.moveTo(x, y); fill.moveTo(x, padT + h); fill.lineTo(x, y)
            } else {
                line.lineTo(x, y); fill.lineTo(x, y)
            }
        }
        fill.lineTo(padL + w, padT + h)
        fill.close()
        drawPath(fill, T.accent.copy(alpha = 0.10f))
        drawPath(line, T.accent, style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round))

        val peak = err.maxByOrNull { it.second }!!
        val px = padL + (peak.first / maxT * w).toFloat()
        val py = padT + h - (peak.second / maxE * h).toFloat()
        drawCircle(T.accent2, 3.dp.toPx(), Offset(px, py))
        mt("max " + String.format(Locale.US, "%.2f", peak.second), px + 6.dp.toPx(), py - 5.dp.toPx(), 8.5f, T.accent2)
    }
}
