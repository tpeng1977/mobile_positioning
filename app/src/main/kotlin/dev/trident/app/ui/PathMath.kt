package dev.trident.app.ui

import java.util.Locale

import dev.trident.app.live.TrackPt
import kotlin.math.hypot
import kotlin.math.max

/** 一段轨迹的统计量（平面 + 高程都算进去） */
internal class PathStat(
    val dist: Double, val chord: Double, val dz: Double,
    val dur: Double, val vAvg: Double, val n: Int
)

internal fun statOf(p: List<TrackPt>): PathStat {
    if (p.isEmpty()) return PathStat(0.0, 0.0, 0.0, 0.0, 0.0, 0)
    var d = 0.0
    for (i in 1 until p.size) {
        d += hypot(hypot(p[i].x - p[i - 1].x, p[i].y - p[i - 1].y), p[i].z - p[i - 1].z)
    }
    val f = p.first(); val l = p.last()
    val chord = hypot(l.x - f.x, l.y - f.y)
    var zmin = Double.MAX_VALUE; var zmax = -Double.MAX_VALUE
    for (q in p) { if (q.z < zmin) zmin = q.z; if (q.z > zmax) zmax = q.z }
    val dur = max(0.0, l.t - f.t)
    return PathStat(d, chord, zmax - zmin, dur, if (dur > 1e-3) d / dur else 0.0, p.size)
}

internal fun clockStr(sec: Double): String {
    val t = sec.toInt()
    return String.format(Locale.US, "%d:%02d", t / 60, t % 60)
}
