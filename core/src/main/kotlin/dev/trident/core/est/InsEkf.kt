package dev.trident.core.est

import dev.trident.core.math.M3
import dev.trident.core.math.Mat
import dev.trident.core.math.Quat
import dev.trident.core.math.Vec3
import dev.trident.core.math.toEuler
import dev.trident.core.math.wrapAngle
import dev.trident.core.model.ImuSpec

/**
 * 15 维误差状态卡尔曼滤波（ESKF），误差状态：
 *   δp(0..2) δv(3..5) δθ(6..8) δbg(9..11) δba(12..14)
 *
 * 名义状态：p, v, q, bg, ba。
 * 传播：q ← q ⊗ exp((ω-δbg)dt)，v ← v + (R(a-ba)+g)dt，p ← p + v dt + ½ a dt²。
 * 误差传播矩阵 F = I + A dt + ½ A² dt²（Solà 2017 的 ESKF 形式），
 * 协方差采用预分配缓冲区原地更新，保证 100 Hz 实时运行无 GC 抖动。
 */
class InsEkf(
    var p: Vec3 = Vec3.ZERO,
    var v: Vec3 = Vec3.ZERO,
    var q: Quat = Quat.IDENTITY,
    var bg: Vec3 = Vec3.ZERO,
    var ba: Vec3 = Vec3.ZERO,
    private val spec: ImuSpec = ImuSpec.CONSUMER,
    private val gravity: Double = 9.81
) {

    companion object {
        const val N = 15
        const val POS = "pos"
        const val VEL = "vel"
        const val YAW = "yaw"
        const val GRAV = "grav"
        const val SPD = "spd"
        const val NHC = "nhc"

        /** 各状态方差上限，防止数值灾难（同时保证门限不会被彻底锁死）。 */
        val CAP: DoubleArray = doubleArrayOf(
            1.0e4, 1.0e4, 1.0e4,      // 位置 ≤ 100 m 标准差
            100.0, 100.0, 25.0,       // 速度 ≤ 10 m/s
            0.2742, 0.2742,           // roll/pitch ≤ 30°
            4.39,                     // yaw ≤ 120°
            0.01, 0.01, 0.01,         // 陀螺零偏 ≤ 0.1 rad/s
            1.0, 1.0, 1.0             // 加速度零偏 ≤ 1 m/s²
        )
    }

    /** 门限拒绝时按观测到的状态维度膨胀方差，为重捕创造条件。 */
    private fun inflateObserved(h: Mat, mask: IntArray? = null) {
        for (i in 0 until N) {
            if (mask != null && !mask.contains(i)) continue
            var observed = false
            for (r in 0 until h.rows) {
                if (h[r, i] != 0.0) { observed = true; break }
            }
            if (!observed) continue
            val d = P[i, i]
            val next = if (!d.isFinite() || d <= 0.0) CAP[i] * 0.01 else d * 3.0
            P[i, i] = minOf(next, CAP[i])
        }
    }

    var P: Mat = Mat.zeros(N, N)
        private set

    private val matA = DoubleArray(N * N)
    private val matA2 = DoubleArray(N * N)
    private val matF = DoubleArray(N * N)
    private val tmpFP = DoubleArray(N * N)

    init {
        resetCovariance()
    }

    fun resetCovariance() {
        val pv = Mat.zeros(N, N)
        val pVar = 0.02 * 0.02
        val vVar = 0.02 * 0.02
        for (i in 0 until 3) {
            pv[i, i] = pVar
            pv[3 + i, 3 + i] = vVar
        }
        pv[6, 6] = Math.toRadians(0.5).let { it * it }
        pv[7, 7] = Math.toRadians(0.5).let { it * it }
        pv[8, 8] = Math.toRadians(1.2).let { it * it }
        for (i in 0 until 3) {
            pv[9 + i, 9 + i] = spec.gyroBiasInit * spec.gyroBiasInit
            pv[12 + i, 12 + i] = spec.accBiasInit * spec.accBiasInit
        }
        P = pv
    }

    val yaw: Double get() = q.toM3().toEuler().x

    val attitude: Vec3 get() = q.toM3().toEuler()

    fun horizontalSigma(): Double = kotlin.math.sqrt(P[0, 0] + P[1, 1])

    fun velocitySigma(): Double = kotlin.math.sqrt(P[3, 3] + P[4, 4])

    fun yawSigmaDeg(): Double = Math.toDegrees(kotlin.math.sqrt(P[8, 8]))

    /** 诊断：最近一次量测更新的类型与修正量。 */
    var lastKind: String = ""
    var lastDx: DoubleArray = DoubleArray(N)
        private set

    /** 诊断：协方差异常放大的事件记录。 */
    val debugEvents = ArrayList<String>()

    var dbgD2: Double = 0.0

    /** 诊断：被限幅的量测更新次数。 */
    var dbgClamped: Int = 0

    fun pAt(i: Int, j: Int): Double = P[i, j]

    /** 静止初始化：用前 2 s 静止段的陀螺均值作为零偏先验，并收紧姿态/零偏协方差。 */
    fun initializeStatic(gyroBiasEstimate: Vec3) {
        bg = gyroBiasEstimate
        ba = Vec3.ZERO
        v = Vec3.ZERO
        for (i in 0 until 3) {
            P[3 + i, 3 + i] = 1e-4
        }
        P[6, 6] = Math.toRadians(0.25).let { it * it }
        P[7, 7] = Math.toRadians(0.25).let { it * it }
        P[8, 8] = Math.toRadians(1.2).let { it * it }
        for (i in 0 until 3) {
            P[9 + i, 9 + i] = 8e-4 * 8e-4
            P[12 + i, 12 + i] = 0.05 * 0.05
        }
    }

    /** 一步惯性传播（dt 秒）。 */
    fun predict(gyro: Vec3, acc: Vec3, dt: Double) {
        val w = gyro - bg
        val f = acc - ba
        q = q.mul(Quat.fromRotVec(w * dt)).normalized()
        val r = q.toM3()
        val aw = r * f
        val aWorld = aw + Vec3(0.0, 0.0, -gravity)
        p = p + v * dt + aWorld * (0.5 * dt * dt)
        v = v + aWorld * dt

        java.util.Arrays.fill(matA, 0.0)
        for (i in 0 until 3) matA[i * N + 3 + i] = 1.0
        // ∂v̇/∂δθ（机体系误差）= -[R f]× · R，不是 -[R f]×（那是世界系约定）
        val skewAwR = M3.skew(aw).times(r)
        for (i in 0 until 3) for (j in 0 until 3) matA[(3 + i) * N + 6 + j] = -skewAwR[i, j]
        for (i in 0 until 3) for (j in 0 until 3) matA[(3 + i) * N + 12 + j] = -r[i, j]
        // 局部（机体系）误差约定：δθ̇ = -[w]× δθ - δbg，与 q ← q ⊗ exp(δθ) 一致
        val skewW = M3.skew(w)
        for (i in 0 until 3) for (j in 0 until 3) matA[(6 + i) * N + 6 + j] = -skewW[i, j]
        for (i in 0 until 3) matA[(6 + i) * N + 9 + i] = -1.0

        mulNN(matA2, matA, matA)

        val half = 0.5 * dt * dt
        for (i in 0 until N) for (j in 0 until N) {
            val base = if (i == j) 1.0 else 0.0
            matF[i * N + j] = base + matA[i * N + j] * dt + matA2[i * N + j] * half
        }

        // P ← F P Fᵀ
        mulNN(tmpFP, matF, P.a)
        val pa = P.a
        for (i in 0 until N) {
            for (j in 0 until N) {
                var sum = 0.0
                for (k in 0 until N) sum += tmpFP[i * N + k] * matF[j * N + k]
                pa[i * N + j] = sum
            }
        }

        // 过程噪声（按 100 Hz 采样标准差）
        val sa2 = spec.accNoise * spec.accNoise
        val sg2 = spec.gyroNoise * spec.gyroNoise
        val dt2 = dt * dt
        val dt4 = dt2 * dt2
        for (i in 0 until 3) {
            pa[i * N + i] += sa2 * dt4 / 4.0
            pa[i * N + 3 + i] += sa2 * dt2 / 2.0
            pa[(3 + i) * N + i] += sa2 * dt2 / 2.0
            pa[(3 + i) * N + 3 + i] += sa2
            pa[(6 + i) * N + 6 + i] += sg2 * dt2
            pa[(9 + i) * N + 9 + i] += spec.gyroBiasRw * spec.gyroBiasRw * dt
            pa[(12 + i) * N + 12 + i] += spec.accBiasRw * spec.accBiasRw * dt
        }
        if (!p.x.isFinite() || !p.y.isFinite()) { p = Vec3.ZERO }
        if (!v.x.isFinite() || !v.y.isFinite()) { v = Vec3.ZERO }
        sanitizeCov()
    }

    private fun mulNN(dst: DoubleArray, a: DoubleArray, b: DoubleArray) {
        java.util.Arrays.fill(dst, 0.0)
        for (i in 0 until N) {
            val ro = i * N
            for (k in 0 until N) {
                val v = a[ro + k]
                if (v == 0.0) continue
                val bo = k * N
                for (j in 0 until N) dst[ro + j] += v * b[bo + j]
            }
        }
    }

    /**
     * 通用量测更新（Joseph 形式，保证协方差正定）。
     * @param blockYaw true 时禁用对航向误差 δθz 的修正（用于「航向自参考」的伪量测，
     *   例如由滤波器自身航向导出的 PDR 速度方向，它不携带独立的航向信息）。
     */
    /**
     * 解 S·X = B（S 为对称正定的小方阵）。采用部分主元高斯-约当消元，
     * 判据用相对阈值（相对 |S| 的最大元素），比绝对阈值稳健得多；
     * 遇到奇异或非有限时返回 null，由调用方跳过本次量测。
     */
    fun solveSpd(sM: Mat, bM: Mat): Mat? {
        val m = sM.rows
        val nb = bM.cols
        val aug = Mat(m, m + nb)
        var scale = 0.0
        for (i in 0 until m) {
            for (j in 0 until m) {
                val v = sM[i, j]
                if (!v.isFinite()) return null
                aug[i, j] = v
                scale = maxOf(scale, kotlin.math.abs(v))
            }
            for (j in 0 until nb) {
                val v = bM[i, j]
                if (!v.isFinite()) return null
                aug[i, m + j] = v
            }
        }
        if (scale <= 0.0) return null
        val tol = 1e-12 * scale
        for (col in 0 until m) {
            var piv = col
            var best = kotlin.math.abs(aug[col, col])
            for (r in col + 1 until m) {
                val v = kotlin.math.abs(aug[r, col])
                if (v > best) { best = v; piv = r }
            }
            if (best < tol) return null
            if (piv != col) {
                for (j in 0 until m + nb) {
                    val t = aug[col, j]
                    aug[col, j] = aug[piv, j]
                    aug[piv, j] = t
                }
            }
            val d = aug[col, col]
            for (j in col until m + nb) aug[col, j] /= d
            for (r in 0 until m) {
                if (r == col) continue
                val f = aug[r, col]
                if (f == 0.0) continue
                for (j in col until m + nb) aug[r, j] -= f * aug[col, j]
            }
        }
        val x = Mat(m, nb)
        for (i in 0 until m) for (j in 0 until nb) {
            val v = aug[i, m + j]
            if (!v.isFinite()) return null
            x[i, j] = v
        }
        return x
    }

    private fun update(
        residual: DoubleArray,
        h: Mat,
        rMeas: Mat,
        blockYaw: Boolean = false,
        blockBias: Boolean = false,
        gate: Double = 0.0,
        kind: String = "",
        inflateMask: IntArray? = null
    ) {
        lastKind = kind
        val p88Before = P[8, 8]
        val phT = P * h.t()
        val s = h * phT + rMeas
        val rhs = phT.t()

        // 卡方门限（Mahalanobis）：剔除与当前状态强烈不一致的外源量测，
        // 防止个别野值把航向/零偏拖飞（顶级融合系统的标配）。
        if (gate > 0.0) {
            val m = residual.size
            val rr = Mat(m, 1)
            for (i in 0 until m) rr[i, 0] = residual[i]
            val z = solveSpd(s, rr) ?: return
            var d2 = 0.0
            for (i in 0 until m) d2 += residual[i] * z[i, 0]
            dbgD2 = d2
            val lim = gate * 40.0
            if (!d2.isFinite() || d2 > lim) {
                // 不一致：先膨胀相关状态方差再跳过，避免"过度自信→拒绝一切修正"的死锁；
                // 少量几次膨胀后量测自然会被接受，把状态拉回来。
                inflateObserved(h, inflateMask)
                return
            }
        }

        var sol = solveSpd(s, rhs)
        if (sol == null) {
            // 数值退化：加抖动再试一次
            val s2 = s.copy()
            for (i in 0 until s2.rows) s2[i, i] += 1e-6
            sol = solveSpd(s2, rhs)
        }
        if (sol == null) return // 跳过本次量测，避免 NaN 扩散
        val k = sol.t().let { kk ->
            if (blockYaw || blockBias) {
                val k2 = kk.copy()
                for (j in 0 until kk.cols) {
                    if (blockYaw) {
                        k2[6, j] = 0.0
                        k2[7, j] = 0.0
                        k2[8, j] = 0.0
                    }
                    if (blockBias) for (i in 9 until 15) k2[i, j] = 0.0
                }
                k2
            } else kk
        }
        for (i in 0 until residual.size) if (!residual[i].isFinite()) return
        var kk = k
        var dx = kk * residual
        for (i in 0 until N) if (!dx[i].isFinite()) return

        // 单次量测修正幅度限幅：任何一次更新都不允许把航向拉过 3°、速度拉过 1.5 m/s，
        // 这是工程上防止"一次野值更新毁掉整个滤波器"的标准保险
        var ratio = 1.0
        for (i in 0 until 3) {
            ratio = maxOf(ratio, kotlin.math.abs(dx[i]) / 5.0)
            ratio = maxOf(ratio, kotlin.math.abs(dx[3 + i]) / 1.5)
            ratio = maxOf(ratio, kotlin.math.abs(dx[6 + i]) / 0.052)
        }
        for (i in 9 until 12) ratio = maxOf(ratio, kotlin.math.abs(dx[i]) / 0.01)
        for (i in 12 until 15) ratio = maxOf(ratio, kotlin.math.abs(dx[i]) / 0.2)
        if (ratio > 1.0) {
            val sc = 1.0 / ratio
            for (i in 0 until N) for (j in 0 until kk.cols) kk[i, j] *= sc
            dx = kk * residual
            dbgClamped++
        }
        lastDx = dx

        p = p + Vec3(dx[0], dx[1], dx[2])
        v = v + Vec3(dx[3], dx[4], dx[5])
        q = q.mul(Quat.fromRotVec(Vec3(dx[6], dx[7], dx[8]))).normalized()
        bg = bg + Vec3(dx[9], dx[10], dx[11])
        ba = ba + Vec3(dx[12], dx[13], dx[14])

        val ikh = Mat.identity(N) - kk * h
        P = (ikh * P * ikh.t() + kk * rMeas * kk.t()).symmetrize()
        if ((!P[8, 8].isFinite() || P[8, 8] < 0.0 || (p88Before > 0.0 && P[8, 8] / p88Before > 4.0)) && debugEvents.size < 300) {
            var kmax = 0.0
            for (i in 0 until N) for (j in 0 until kk.cols) kmax = maxOf(kmax, kotlin.math.abs(kk[i, j]))
            debugEvents.add(
                "kind=" + kind + " d2=" + dbgD2 + " kmax=" + kmax +
                    " p88 " + p88Before + " -> " + P[8, 8] +
                    " ref=" + (kotlin.math.abs(residual[0])) + " p00=" + P[0, 0] + " p33=" + P[3, 3]
            )
        }
        sanitizeCov()
    }

    /**
     * 协方差净化：对角上下限 + 相关系数不超过 ±1 + 非有限清零。
     * 这是防止"矩阵被野值破坏成非正定后越跑越歪"的最后一道闸门。
     */
    private fun sanitizeCov() {
        for (i in 0 until N) {
            if (!P[i, i].isFinite()) P[i, i] = 1e-6
            if (P[i, i] < 1e-12) P[i, i] = 1e-12
            if (P[i, i] > CAP[i]) P[i, i] = CAP[i]
            for (j in 0 until N) if (!P[i, j].isFinite()) P[i, j] = 0.0
        }
        for (i in 0 until N) for (j in i + 1 until N) {
            val lim = kotlin.math.sqrt(P[i, i] * P[j, j]) * 0.99
            if (kotlin.math.abs(P[i, j]) > lim) {
                val sv = if (P[i, j] > 0) lim else -lim
                P[i, j] = sv
                P[j, i] = sv
            }
        }
    }

    /** 水平位置量测（GNSS / 视觉共用）。 */
    fun updatePosition(mx: Double, my: Double, sigma: Double) {
        val h = Mat.zeros(2, N)
        h[0, 0] = 1.0
        h[1, 1] = 1.0
        val r = Mat.diag(doubleArrayOf(sigma * sigma, sigma * sigma))
        update(doubleArrayOf(mx - p.x, my - p.y), h, r, gate = 25.0, kind = POS)
    }

    /** 水平速度量测（GNSS 多普勒 / PDR 步速）。 */
    fun updateVelocity(
        mx: Double,
        my: Double,
        sigma: Double,
        blockYaw: Boolean = false,
        blockBias: Boolean = false
    ) {
        val h = Mat.zeros(2, N)
        h[0, 3] = 1.0
        h[1, 4] = 1.0
        val r = Mat.diag(doubleArrayOf(sigma * sigma, sigma * sigma))
        update(doubleArrayOf(mx - v.x, my - v.y), h, r, blockYaw, blockBias, gate = 25.0, kind = VEL)
    }

    /** 航向量测（视觉 VIO 输出绝对航向）。 */
    fun updateYaw(yawMeas: Double, sigma: Double) {
        val h = Mat.zeros(1, N)
        h[0, 8] = 1.0
        val r = Mat.diag(doubleArrayOf(sigma * sigma))
        update(doubleArrayOf(wrapAngle(yawMeas - yaw)), h, r, gate = 16.0, kind = YAW)
    }

    /**
     * 重力方向量测（静止/支撑相）：观测机体系下的重力单位矢量，直接约束横滚/俯仰。
     * 观测方程 y = Rᵀu，线性化得 H_θ = Rᵀ[u]×。
     */
    fun updateGravityDirection(acc: Vec3, sigma: Double) {
        val u = Vec3(0.0, 0.0, 1.0)
        val r0 = q.toM3()
        val expected = r0.t() * u
        val measured = (acc - ba).normalized()
        if (measured.norm() < 1e-6) return
        val residual = doubleArrayOf(measured.x - expected.x, measured.y - expected.y)
        val h = Mat.zeros(2, N)
        // 局部误差约定：δ(Rᵀu) = [Rᵀu]× δθ
        val g = M3.skew(expected)
        for (i in 0 until 2) for (j in 0 until 3) h[i, 6 + j] = g[i, j]
        val rm = Mat.diag(doubleArrayOf(sigma * sigma, sigma * sigma))
        // 重力方向只能观测横滚/俯仰（绕重力轴的旋转是零空间）。门限拒绝时若按 H 的全部列膨胀，
        // 会把航向方差一起放大（几次之后航向 σ 冲到 100°+，等于把航向自由度放开），因此只膨胀 6、7。
        update(residual, h, rm, gate = 16.0, kind = GRAV, inflateMask = intArrayOf(6, 7))
    }

    /**
     * 步速（标量）量测：只观测水平速度模长 |v|，不携带任何方向/航向信息。
     *
     * 这是 PDR 步长约束的正确形式：若用「由滤波器自身航向导出的速度矢量」作量测，
     * 它既与 GNSS 速度矢量相互矛盾（方向不同即为两个互相冲突的观测），
     * 又会让滤波器把自己的速度残差解释成航向误差——两处都会把航向拖飞。
     * 标量形式下 H = vᵀ/|v| 自动退化为"沿速度方向施加修正"，方向完全由其它源决定。
     */
    fun updateSpeed(speed: Double, sigma: Double) {
        val vn = v.hNorm()
        if (vn < 0.15) return
        val h = Mat.zeros(1, N)
        h[0, 3] = v.x / vn
        h[0, 4] = v.y / vn
        val r = Mat.diag(doubleArrayOf(sigma * sigma))
        update(doubleArrayOf(speed - vn), h, r, gate = 16.0, kind = SPD)
    }

    /** Vehicle non-holonomic constraint: body lateral velocity is zero. */
    fun updateLateralZero(sigma: Double) {
        if (v.hNorm() < 3.0) return
        val yawNow = yaw
        val nx = -kotlin.math.sin(yawNow)
        val ny = kotlin.math.cos(yawNow)
        val lateral = v.x * nx + v.y * ny
        val h = Mat.zeros(1, N)
        h[0, 3] = nx
        h[0, 4] = ny
        val r = Mat.diag(doubleArrayOf(sigma * sigma))
        update(doubleArrayOf(-lateral), h, r, gate = 16.0, kind = NHC)
    }

    /**
     * 步长位移矢量量测（各向异性噪声）：沿航向方向可信（步长误差），垂直航向方向
     * 的不确定度等于航向角不确定度 → 用与航向对齐的 R 表达。
     *
     * 这样既保留了「人走路时速度沿机头方向」这一强约束（IMU 单源时是稳定速度方向的
     * 关键），又不会与 GNSS 的地速矢量（COG）产生互相冲突的两个硬约束——因为垂直方向
     * 的权重天然被航向不确定度限制住了。
     */
    fun updateStepVector(
        speed: Double,
        heading: Double,
        sigmaAlong: Double,
        sigmaPerp: Double,
        blockYaw: Boolean = false
    ) {
        val c = kotlin.math.cos(heading)
        val s = kotlin.math.sin(heading)
        val h = Mat.zeros(2, N)
        h[0, 3] = 1.0
        h[1, 4] = 1.0
        val a2 = sigmaAlong * sigmaAlong
        val p2 = sigmaPerp * sigmaPerp
        val r = Mat(2, 2)
        r[0, 0] = a2 * c * c + p2 * s * s
        r[0, 1] = (a2 - p2) * c * s
        r[1, 0] = r[0, 1]
        r[1, 1] = a2 * s * s + p2 * c * c
        update(
            doubleArrayOf(c * speed - v.x, s * speed - v.y), h, r,
            blockYaw = blockYaw, gate = 16.0, kind = SPD
        )
    }

    /** 零速修正（ZUPT）。 */
    fun zeroVelocityUpdate(sigma: Double = 0.03) {
        updateVelocity(0.0, 0.0, sigma)
    }

    /** 仅在静态时执行的完整静止约束（速度 + 重力方向）。 */
    fun staticUpdate(acc: Vec3, velSigma: Double = 0.025, tiltSigmaDeg: Double = 0.4) {
        zeroVelocityUpdate(velSigma)
        updateGravityDirection(acc, Math.toRadians(tiltSigmaDeg))
    }
}
