package dev.trident.core.csv

/**
 * 轨迹重采样：在"一步一点"的真实样本之间补出固定间隔的点，便于与外部真值对齐。
 *
 * 拆到 :core 是因为它是纯算术，能被 JVM 单测钉住；Android 侧只负责取样、
 * 拼表头和落盘。
 *
 * 设计原则：**不丢测量**。算法是"走样本、填中间"——每个真实样本一定出现在输出里
 * 且标记 `interp = false`，样本之间按 1/[hz] 的间隔线性插值（`interp = true`）。
 * 这样做的好处是：
 * - 真实时间戳一个都不丢（轨迹下采样时最怕的就是这个）；
 * - 网格间隔有界：最大不超过 1.5 个步长；
 * - 下游可以只筛 `interp == 0` 复原原始轨迹。
 */
object TrackResample {

    /** 一个采样行；[interp] 为 true 表示这一行的位置是插出来的，不是量出来的。 */
    data class Row(
        val t: Double,
        val x: Double,
        val y: Double,
        val z: Double,
        val v: Double,
        val interp: Boolean
    )

    /** 输入点：只要求按时间升序，间隔不等没关系 */
    data class Pt(val t: Double, val x: Double, val y: Double, val z: Double, val v: Double)

    /**
     * 在 [pts] 之间按 [hz] 的间隔补点。
     *
     * - `hz <= 0` 或点数不足 2：原样返回，全部标 `interp = false`。
     * - 真实样本永远保留，且相邻网格点到样本的距离不超过半个步长，
     *   因此输出间隔落在 `[0.5, 1.5] × (1/hz)` 之间。
     * - 两个样本相隔超过 [maxInterpSpan] 秒（默认 3 s，等于空档判定门槛）时
     *   **不跨界插值**：那段时间本来就没有观测（转身/站着），与其画一条匀速直线，
     *   不如留个洞，让 `# gap` 行去解释。
     * - 估计行数超过 [maxRows] 时整体按整数倍放大步长，防止极端参数把内存打爆。
     *
     * @throws IllegalArgumentException hz 为负数或非有限值
     */
    fun resample(
        pts: List<Pt>,
        hz: Double,
        maxRows: Int = 200_000,
        maxInterpSpan: Double = 3.0
    ): List<Row> {
        require(hz >= 0.0 && hz.isFinite()) { "hz must be finite and non-negative" }
        require(maxRows > 2) { "maxRows must be > 2" }

        if (pts.isEmpty()) return emptyList()
        val raw = pts.map { Row(it.t, it.x, it.y, it.z, it.v, false) }
        if (pts.size < 2 || hz == 0.0) return raw

        val span = pts.last().t - pts.first().t
        if (span <= 0.0) return raw

        var step = 1.0 / hz
        val estRows = span / step + pts.size
        if (estRows > maxRows) {
            step *= kotlin.math.ceil(estRows / maxRows)
        }
        val half = step * 0.5

        val out = ArrayList<Row>((span / step).toInt() + pts.size + 2)
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            out.add(Row(a.t, a.x, a.y, a.z, a.v, false))
            if (b.t <= a.t) continue
            // 空档里没有观测，不凭空画匀速直线
            if (maxInterpSpan > 0.0 && b.t - a.t > maxInterpSpan) continue
            // 从样本 a 起铺网格，但离 b 太近（不足半步）就不铺了，交给 b 自己去落
            var k = 1
            while (true) {
                val t = a.t + k * step
                if (t >= b.t - half) break
                val f = ((t - a.t) / (b.t - a.t)).coerceIn(0.0, 1.0)
                out.add(
                    Row(
                        t,
                        lerp(a.x, b.x, f), lerp(a.y, b.y, f), lerp(a.z, b.z, f), lerp(a.v, b.v, f),
                        true
                    )
                )
                k++
            }
        }
        val last = pts.last()
        out.add(Row(last.t, last.x, last.y, last.z, last.v, false))
        return out
    }

    private fun lerp(a: Double, b: Double, f: Double) = a + (b - a) * f
}
