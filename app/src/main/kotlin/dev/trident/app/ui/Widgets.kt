package dev.trident.app.ui

import java.util.Locale

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

/** 带细边框与微弱顶部渐变的卡片容器 */
@Composable
fun Panel(
    title: String? = null,
    trailing: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(
                Brush.verticalGradient(listOf(T.cardHi, T.card))
            )
            .border(1.dp, T.line, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        if (title != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    title, fontSize = 12.sp, color = T.muted, letterSpacing = 1.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.width(10.dp))
                if (trailing != null) Text(
                    trailing, style = numStyle, fontSize = 10.sp, color = T.mutedDim,
                    textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(10.dp))
        }
        content()
    }
}

/** 指标块：数值 + 单位 + 标签 */
@Composable
fun Metric(
    value: String,
    unit: String,
    label: String,
    color: Color = T.text,
    modifier: Modifier = Modifier
) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, fontFamily = FontFamily.Monospace, fontSize = 19.sp, color = color, fontWeight = FontWeight.Medium)
            if (unit.isNotEmpty()) {
                Text(
                    " " + unit, fontSize = 10.sp, color = T.mutedDim,
                    modifier = Modifier.padding(bottom = 3.dp)
                )
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(label, fontSize = 10.sp, color = T.mutedDim, letterSpacing = 0.4.sp)
    }
}

/** 传感器开关（可禁用任意两路） */
@Composable
fun SensorChip(
    code: String,
    name: String,
    hint: String,
    on: Boolean,
    color: Color,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .height(56.dp)
            .clip(shape)
            .background(if (on) color.copy(alpha = 0.10f) else Color(0xFF0A1118))
            .border(1.dp, if (on) color.copy(alpha = 0.55f) else T.lineSoft, shape)
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 9.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (on) color else T.mutedDim.copy(alpha = 0.5f))
        )
        Spacer(Modifier.size(7.dp))
        Column {
            Text(
                name, fontSize = 12.sp, fontWeight = FontWeight.Medium,
                color = if (on) T.text else T.muted
            )
            Text(hint, fontSize = 9.sp, color = if (on) color.copy(alpha = 0.85f) else T.mutedDim)
        }
    }
}

/** 分段控件 */
@Composable
fun Segmented(options: List<String>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF0A1118))
            .border(1.dp, T.lineSoft, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        for ((i, o) in options.withIndex()) {
            val sel = i == selected
            Box(
                Modifier
                    .weight(1f)
                    .height(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (sel) T.accent.copy(alpha = 0.16f) else Color.Transparent)
                    .border(if (sel) 1.dp else 0.dp, if (sel) T.accent.copy(alpha = 0.5f) else Color.Transparent, RoundedCornerShape(8.dp))
                    .clickable { onSelect(i) },
                contentAlignment = Alignment.Center
            ) {
                Text(o, fontSize = 11.5.sp, color = if (sel) T.text else T.muted)
            }
        }
    }
}

@Composable
fun LegendDot(color: Color, label: String, dash: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(width = 14.dp, height = 2.dp)
                .background(if (dash) color.copy(alpha = 0.55f) else color)
        )
        Spacer(Modifier.size(5.dp))
        Text(label, fontSize = 9.5.sp, color = T.muted)
    }
}

@Composable
fun Kicker(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier = modifier,
        fontFamily = FontFamily.Monospace,
        fontSize = 9.sp,
        letterSpacing = 2.sp,
        color = T.mutedDim
    )
}

fun fmtSigned(v: Double, digits: Int = 2): String =
    if (abs(v) < 0.005) "0.00" else String.format(Locale.US, "%." + digits + "f", v)
