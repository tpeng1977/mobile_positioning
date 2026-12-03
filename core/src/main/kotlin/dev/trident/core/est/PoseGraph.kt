package dev.trident.core.est

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.math.sin

/**
 * 2D（x, y, θ）位姿图优化：Gauss-Newton + LM 阻尼 + Cholesky 分解。
 *
 * 前端（ESKF）输出 1~2 s 间隔的位姿节点与相邻里程计边；回环检测（或用户
 * "已回到起点"标记）额外插入一条回环边。优化把这部分闭环误差分摊到整条
 * 轨迹上，是抑制长距离漂移的标准后端（与 VINS/OKVIS 的 pose-graph 后端同构）。
 */
class PoseGraph {

    class Node(var x: Double, var y: Double, var theta: Double)

    class Edge(
        val from: Int,
        val to: Int,
        val dx: Double,
        val dy: Double,
        val dTheta: Double,
        val sigmaTrans: Double,
        val sigmaRot: Double,
        val isLoop: Boolean = false
    )

    val nodes = ArrayList<Node>()
    val edges = ArrayList<Edge>()

    fun addNode(x: Double, y: Double, theta: Double): Int {
        nodes.add(Node(x, y, theta))
        return nodes.size - 1
    }

    fun addEdge(
        from: Int, to: Int, dx: Double, dy: Double, dTheta: Double,
        sigmaTrans: Double, sigmaRot: Double, isLoop: Boolean = false
    ) {
        edges.add(Edge(from, to, dx, dy, dTheta, sigmaTrans, sigmaRot, isLoop))
    }

    fun loopError(): Double {
        if (nodes.isEmpty()) return 0.0
        val n0 = nodes.first()
        val n1 = nodes.last()
        return hypot(n1.x - n0.x, n1.y - n0.y)
    }

    /** 当前代价（加权残差平方和），用于收敛诊断。 */
    fun cost(): Double {
        var sum = 0.0
        for (e in edges) {
            val i = nodes[e.from]
            val j = nodes[e.to]
            val c = cos(i.theta)
            val s = sin(i.theta)
            val dpx = j.x - i.x
            val dpy = j.y - i.y
            val ex = c * dpx + s * dpy - e.dx
            val ey = -s * dpx + c * dpy - e.dy
            val erRaw = j.theta - i.theta - e.dTheta
            // 角度归一化用取整公式（while 循环在数值失控时会死锁）
            val er = if (erRaw.isFinite()) erRaw - 2.0 * Math.PI * Math.rint(erRaw / (2.0 * Math.PI)) else 0.0
            val wt = 1.0 / (e.sigmaTrans * e.sigmaTrans)
            val wr = 1.0 / (e.sigmaRot * e.sigmaRot)
            sum += wt * (ex * ex + ey * ey) + wr * er * er
        }
        return sum
    }

    /**
     * Levenberg–Marquardt 优化（节点 0 固定）。
     *
     * 残差 r = (e_x, e_y, e_r) 定义在节点 i 的局部系：
     *   e_x =  c·Δp_x + s·Δp_y − dx
     *   e_y = −s·Δp_x + c·Δp_y − dy
     *   e_r =  θ_j − θ_i − dθ
     * 雅可比（对 i / j 各 3×3）：
     *   J_i = [[−c, −s, −s·Δx + c·Δy], [ s, −c, −c·Δx − s·Δy], [0, 0, −1]]
     *   J_j = [[ c,  s,  0],                    [−s,  c,  0],           [0, 0,  1]]
     * 正规方程 (H + λI)·δ = −g，δ 加回节点；只有代价下降才接受步长。
     */
    fun optimize(iterations: Int = 10, initialDamping: Double = 1e-4): Double {
        val n = nodes.size
        if (n < 3) return loopError()
        val free = n - 1
        val dim = free * 3
        val h = DoubleArray(dim * dim)
        val g = DoubleArray(dim)

        var lambda = initialDamping
        var currentCost = cost()

        repeat(iterations) {
            java.util.Arrays.fill(h, 0.0)
            java.util.Arrays.fill(g, 0.0)

            for (e in edges) {
                val i = nodes[e.from]
                val j = nodes[e.to]
                val c = cos(i.theta)
                val s = sin(i.theta)
                val dpx = j.x - i.x
                val dpy = j.y - i.y

                val ex = c * dpx + s * dpy - e.dx
                val ey = -s * dpx + c * dpy - e.dy
                val erRaw = j.theta - i.theta - e.dTheta
                // 角度归一化用取整公式（while 循环在数值失控时会死锁）
                val er = if (erRaw.isFinite()) erRaw - 2.0 * Math.PI * Math.rint(erRaw / (2.0 * Math.PI)) else 0.0

                val wt = 1.0 / (e.sigmaTrans * e.sigmaTrans)
                val wr = 1.0 / (e.sigmaRot * e.sigmaRot)

                val dtx = -s * dpx + c * dpy
                val dty = -c * dpx - s * dpy

                val res = doubleArrayOf(ex, ey, er)
                val w = doubleArrayOf(wt, wt, wr)

                val bi = e.from - 1
                val bj = e.to - 1

                val ji = arrayOf(
                    doubleArrayOf(-c, -s, dtx),
                    doubleArrayOf(s, -c, dty),
                    doubleArrayOf(0.0, 0.0, -1.0)
                )
                val jj = arrayOf(
                    doubleArrayOf(c, s, 0.0),
                    doubleArrayOf(-s, c, 0.0),
                    doubleArrayOf(0.0, 0.0, 1.0)
                )

                // H_ii, H_ij, H_jj 与 g_i, g_j
                val blocks = ArrayList<Pair<Int, Array<DoubleArray>>>()
                if (bi >= 0) blocks.add(bi to ji)
                if (bj >= 0) blocks.add(bj to jj)

                for ((row0, ja) in blocks) {
                    // g[block] += Jᵀ W r
                    for (col in 0 until 3) {
                        var v = 0.0
                        for (m in 0 until 3) v += ja[m][col] * w[m] * res[m]
                        g[row0 * 3 + col] += v
                    }
                    for ((col0, jb) in blocks) {
                        for (ra in 0 until 3) for (ca in 0 until 3) {
                            var v = 0.0
                            for (m in 0 until 3) v += ja[m][ra] * w[m] * jb[m][ca]
                            h[(row0 * 3 + ra) * dim + col0 * 3 + ca] += v
                        }
                    }
                }
            }

            for (i in 0 until dim) {
                if (!h[i * dim + i].isFinite()) return loopError()
                h[i * dim + i] += lambda
            }

            var neg = DoubleArray(dim)
            for (i in 0 until dim) neg[i] = -g[i]
            val delta = choleskySolve(h, neg, dim)

            if (delta == null) {
                lambda *= 10.0
                return@repeat
            }

            var step = 0.0
            var finite = true
            for (k in 0 until free) {
                val dx = delta[k * 3]
                val dy = delta[k * 3 + 1]
                val dth = delta[k * 3 + 2]
                if (!dx.isFinite() || !dy.isFinite() || !dth.isFinite()) finite = false
                step += dx * dx + dy * dy + dth * dth
            }
            if (!finite) return loopError()

            // 试探步：先应用，代价下降则接受，否则回滚并加大阻尼
            val backup = DoubleArray(free * 3)
            for (k in 0 until free) {
                backup[k * 3] = nodes[k + 1].x
                backup[k * 3 + 1] = nodes[k + 1].y
                backup[k * 3 + 2] = nodes[k + 1].theta
            }
            for (k in 0 until free) {
                nodes[k + 1].x += delta[k * 3]
                nodes[k + 1].y += delta[k * 3 + 1]
                nodes[k + 1].theta += delta[k * 3 + 2]
            }
            val newCost = cost()
            if (newCost.isFinite() && newCost < currentCost) {
                currentCost = newCost
                lambda = maxOf(lambda / 3.0, 1e-9)
                if (step < 1e-10) return loopError()
            } else {
                for (k in 0 until free) {
                    nodes[k + 1].x = backup[k * 3]
                    nodes[k + 1].y = backup[k * 3 + 1]
                    nodes[k + 1].theta = backup[k * 3 + 2]
                }
                lambda *= 10.0
                if (lambda > 1e6) return loopError()
            }
        }
        return loopError()
    }

    /** 求解 H x = b，返回 null 表示矩阵非正定。 */
    private fun choleskySolve(h: DoubleArray, b: DoubleArray, n: Int): DoubleArray? {
        val l = DoubleArray(n * n)
        for (i in 0 until n) {
            for (j in 0..i) {
                var s = h[i * n + j]
                for (k in 0 until j) s -= l[i * n + k] * l[j * n + k]
                if (i == j) {
                    if (s <= 1e-14 || !s.isFinite()) return null
                    l[i * n + i] = sqrt(s)
                } else {
                    l[i * n + j] = s / l[j * n + j]
                }
            }
        }
        val y = DoubleArray(n)
        for (i in 0 until n) {
            var s = b[i]
            for (k in 0 until i) s -= l[i * n + k] * y[k]
            y[i] = s / l[i * n + i]
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var s = y[i]
            for (k in i + 1 until n) s -= l[k * n + i] * x[k]
            x[i] = s / l[i * n + i]
        }
        return x
    }

    /** Gauss-Newton 之后的重投影残差（仅用于诊断）。 */
    fun averageResidual(): Double {
        if (edges.isEmpty()) return 0.0
        var sum = 0.0
        for (e in edges) {
            val i = nodes[e.from]
            val j = nodes[e.to]
            val c = cos(i.theta)
            val s = sin(i.theta)
            val dpx = j.x - i.x
            val dpy = j.y - i.y
            val ex = c * dpx + s * dpy - e.dx
            val ey = -s * dpx + c * dpy - e.dy
            sum += hypot(ex, ey)
        }
        return sum / edges.size
    }

    fun maxResidual(): Double {
        var max = 0.0
        for (e in edges) {
            val i = nodes[e.from]
            val j = nodes[e.to]
            val c = cos(i.theta)
            val s = sin(i.theta)
            val dpx = j.x - i.x
            val dpy = j.y - i.y
            val ex = c * dpx + s * dpy - e.dx
            val ey = -s * dpx + c * dpy - e.dy
            val r = hypot(ex, ey)
            if (r > max) max = r
        }
        return max
    }

    companion object {
        fun wrap(a: Double): Double = abs(a).let { if (a > Math.PI) a - 2 * Math.PI else if (a < -Math.PI) a + 2 * Math.PI else a }
    }
}
