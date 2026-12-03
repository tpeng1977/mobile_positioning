package dev.trident.core.fid

import dev.trident.core.math.Vec3
import kotlin.math.atan2

/**
 * 一枚提前测设好的靶标（路侧大码 / 隧道墙面码 / 地面编号）。
 *
 * @param s      沿路弧长（用于序列匹配与门限，不需要全局 xyz 一致性）
 * @param p      测设坐标（ENU，cm 级）
 * @param yawRad 靶面朝向（沿路切向）。它同时是该点的行驶方向，用于校验航向。
 */
data class Marker(
    val idx: Int,
    val id: Int,
    val s: Double,
    val p: Vec3,
    val yawRad: Double,
    val damaged: Boolean = false
)

/**
 * 靶标地图：一份"已知布局"，包括编号、坐标、朝向、版本。
 *
 * 系统的定位能力来自它，而不是来自视觉本身：视觉只负责"这是第几枚"，
 * 坐标由地图给出。地图的测设精度会一比一进入定位结果（共模误差，门限无法发现）。
 */
class MarkerMap(
    val markers: List<Marker>,
    val spacing: Double,
    val version: String = "v1"
) {

    private val byId: Map<Int, Int> = markers.associate { it.id to it.idx }

    val size: Int get() = markers.size

    fun indexOfId(id: Int): Int? = byId[id]

    fun marker(i: Int): Marker = markers[i.coerceIn(0, markers.size - 1)]

    fun sOf(i: Int): Double = marker(i).s

    /** 由估计位置反投影到路线的弧长（沿标记链做分段投影，取最近的一段）。 */
    fun projectS(p: Vec3): Double {
        if (markers.size < 2) return 0.0
        var bestS = 0.0
        var bestD = Double.MAX_VALUE
        for (i in 0 until markers.size - 1) {
            val a = markers[i].p
            val b = markers[i + 1].p
            val abx = b.x - a.x
            val aby = b.y - a.y
            val len2 = abx * abx + aby * aby
            if (len2 < 1e-9) continue
            var u = ((p.x - a.x) * abx + (p.y - a.y) * aby) / len2
            u = u.coerceIn(0.0, 1.0)
            val cx = a.x + abx * u
            val cy = a.y + aby * u
            val d = kotlin.math.hypot(cx - p.x, cy - p.y)
            if (d < bestD) {
                bestD = d
                bestS = markers[i].s + (markers[i + 1].s - markers[i].s) * u
            }
        }
        return bestS
    }

    /** 距给定弧长最近的标记序号。 */
    fun nearestIndex(s: Double): Int {
        if (markers.isEmpty()) return 0
        var lo = 0
        var hi = markers.size - 1
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (markers[mid].s < s) lo = mid + 1 else hi = mid
        }
        if (lo > 0) {
            val dPrev = kotlin.math.abs(markers[lo - 1].s - s)
            val dCur = kotlin.math.abs(markers[lo].s - s)
            if (dPrev < dCur) return lo - 1
        }
        return lo
    }

    companion object {

        /**
         * 沿路径批量布设：每 spacing 米一枚，编号从 idBase 递增。
         * 道路/隧道的做法就是"提前测好布局"，因此这里直接把路径当作测设结果。
         */
        fun alongPath(
            path: List<Vec3>,
            spacing: Double,
            idBase: Int = 1000,
            damagedIndices: Set<Int> = emptySet(),
            version: String = "v1"
        ): MarkerMap {
            val cum = DoubleArray(path.size)
            var acc = 0.0
            for (i in path.indices) {
                if (i > 0) {
                    val dx = path[i].x - path[i - 1].x
                    val dy = path[i].y - path[i - 1].y
                    acc += kotlin.math.hypot(dx, dy)
                }
                cum[i] = acc
            }
            val total = acc
            val n = (total / spacing).toInt() + 1
            val out = ArrayList<Marker>(n)
            var cursor = 0
            for (k in 0 until n) {
                val s = k * spacing
                while (cursor < path.size - 2 && cum[cursor + 1] < s) cursor++
                val seg = cum[cursor + 1] - cum[cursor]
                val u = if (seg < 1e-9) 0.0 else ((s - cum[cursor]) / seg).coerceIn(0.0, 1.0)
                val a = path[cursor]
                val b = path[cursor + 1]
                val p = Vec3(a.x + (b.x - a.x) * u, a.y + (b.y - a.y) * u, 0.0)
                out.add(
                    Marker(
                        idx = k,
                        id = idBase + k,
                        s = s,
                        p = p,
                        yawRad = atan2(b.y - a.y, b.x - a.x),
                        damaged = damagedIndices.contains(k)
                    )
                )
            }
            return MarkerMap(out, spacing, version)
        }
    }
}
