package dev.trident.core.est

import dev.trident.core.math.Vec3
import dev.trident.core.math.wrapAngle
import dev.trident.core.model.ImuSpec
import dev.trident.core.model.SensorConfig
import dev.trident.core.sim.Rng
import dev.trident.core.sim.Scenario
import dev.trident.core.sim.SimDataset
import dev.trident.core.sim.TruthSample
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

data class Estimate(
    val t: Double,
    val p: Vec3,
    val v: Vec3,
    val yaw: Double,
    val sigmaH: Double,
    val sigmaV: Double,
    val sigmaYawDeg: Double,
    val pdrSteps: Int,
    val gnssCount: Int,
    val visionCount: Int
)

data class RunMetrics(
    val loopErrorRaw: Double,
    val loopErrorOptimized: Double,
    val ateRmse: Double,
    val ateMax: Double,
    val finalYawErrDeg: Double,
    val pathLength: Double,
    val duration: Double,
    val driftPer100m: Double,
    val pdrSteps: Int,
    val peakInflationRatio: Double
)

data class RunResult(
    val scenario: Scenario,
    val config: SensorConfig,
    val estimates: List<Estimate>,
    val optimizedPath: List<Vec3>,
    val truth: List<TruthSample>,
    val metrics: RunMetrics
) {
    val loopError: Double get() = metrics.loopErrorRaw
}

/**
 * 融合引擎：按可用传感器组合选择前端。
 *  - 含 IMU：15 维 ESKF，惯性传播 + GNSS 位置/速度 + 视觉位姿 + 步态步速 + ZUPT/ZARU；
 *  - 无 IMU：平面常速卡尔曼滤波，直接吸收 GNSS/视觉绝对位置。
 * 后端统一使用 2D 位姿图 + 回环边（用户"已回到起点"或地理围栏触发）。
 */
class FusionRunner(
    private val ds: SimDataset,
    private val imuSpec: ImuSpec = ImuSpec.CONSUMER,
    private val applyPdr: Boolean = true,
    private val useLoopClosure: Boolean = true,
    private val seed: Long = 3L
) {

    private val recordDt = 0.1

    /** 诊断用：最近一次运行构建的位姿图（含优化结果）。 */
    var debugGraph: PoseGraph? = null
        private set

    /** 诊断用：位姿图优化前后的代价。 */
    var debugCostBefore: Double = 0.0
    var debugCostAfter: Double = 0.0

    /** 诊断用：逐记录内部状态（t / 最近量测类型 / 航向方差 / 修正量范数）。 */
    val debugLog = ArrayList<String>()

    /** 诊断用：PDR 事件回调 (t, speed, dirX, dirY)。 */
    var onPdr: ((Double, Double, Double, Double) -> Unit)? = null

    /** 诊断用：最近一次运行使用的 ESKF。 */
    var debugEkf: InsEkf? = null
        private set

    fun run(): RunResult {
        val truth = ds.truth
        val config = ds.config
        val estimates: ArrayList<Estimate> = ArrayList((ds.duration / recordDt).toInt() + 4)

        val startYaw = truth.first().yaw
        val rng = Rng(seed + 91)
        val yawInitErr = Math.toRadians(rng.gauss(1.1))
        val tiltErr = Math.toRadians(rng.gauss(0.35))

        var gnssIdx = 0
        var visIdx = 0
        var stepCount = 0
        var gnssUsed = 0
        var visUsed = 0

        val pdr = PdrEngine(0.60)
        val staticDet = StaticDetector()
        var headingLpf = startYaw

        if (config.imu) {
            // 起始静止段：陀螺零偏标定 + 重力对准（工程上必备，无磁力计也可获得水平姿态）
            // 注意窗口必须落在「完全静止」区间内（消息 2.0 s 起开始走），否则摆动会污染零偏均值
            val calib = ds.imu.filter { it.t <= 1.95 }
            val gyroMean = if (calib.isEmpty()) Vec3.ZERO else Vec3(
                calib.sumOf { it.gyro.x } / calib.size,
                calib.sumOf { it.gyro.y } / calib.size,
                calib.sumOf { it.gyro.z } / calib.size
            )
            val accMean = if (calib.isEmpty()) Vec3(0.0, 0.0, 9.81) else Vec3(
                calib.sumOf { it.acc.x } / calib.size,
                calib.sumOf { it.acc.y } / calib.size,
                calib.sumOf { it.acc.z } / calib.size
            )
            val fb = accMean.normalized()
            val roll = Math.atan2(fb.y, fb.z)
            val pitch = -Math.asin(fb.x.coerceIn(-1.0, 1.0))

            val ekf = InsEkf(
                p = truth.first().p,
                v = Vec3.ZERO,
                q = dev.trident.core.math.Quat.fromYawPitchRoll(
                    startYaw + yawInitErr, pitch + tiltErr, roll - tiltErr
                ),
                bg = gyroMean,
                spec = imuSpec
            )
            ekf.initializeStatic(gyroMean)
            debugEkf = ekf
            var lastT = ds.imu.firstOrNull()?.t ?: 0.0
            var nextRecord = 0.0

            for (s in ds.imu) {
                val dt = s.t - lastT
                if (dt <= 0.0) {
                    lastT = s.t
                    continue
                }
                ekf.predict(s.gyro, s.acc, dt)
                lastT = s.t

                val accNorm = s.acc.norm()
                val gyroNorm = s.gyro.norm()

                // GNSS
                while (gnssIdx < ds.gnss.size && ds.gnss[gnssIdx].t <= s.t) {
                    val g = ds.gnss[gnssIdx]
                    ekf.updatePosition(g.pos.x, g.pos.y, g.sigmaH)
                    if (g.vel.hNorm() > 0.02) ekf.updateVelocity(g.vel.x, g.vel.y, g.sigmaVel)
                    gnssUsed++
                    gnssIdx++
                }

                // 视觉
                while (visIdx < ds.vision.size && ds.vision[visIdx].t <= s.t) {
                    val vp = ds.vision[visIdx]
                    ekf.updatePosition(vp.pos.x, vp.pos.y, vp.sigmaPos)
                    ekf.updateYaw(vp.yaw, vp.sigmaYaw)
                    visUsed++
                    visIdx++
                }

                // 静止检测 → ZUPT + 重力对齐
                if (staticDet.update(s.t, accNorm, gyroNorm)) {
                    ekf.staticUpdate(s.acc, 0.025, 0.4)
                }

                // PDR 步速
                if (applyPdr) {
                    val ev = pdr.onSample(s.t, accNorm)
                    if (ev != null) {
                        stepCount = pdr.stepCount
                        val yawRef = headingLpf
                        val dir = Vec3(cos(yawRef), sin(yawRef), 0.0)
                        val sigma = (0.10 * ev.speed).coerceAtLeast(0.04)
                        // 步长位移矢量：方向取自滤波器自身航向（因此不含独立的航向信息）。
                        // 有绝对速度参考（GNSS 地速）时，垂直方向放松，避免与 COG 硬碰硬；
                        // 完全没有绝对航向/速度参考时，垂直方向收紧并屏蔽航向增益，
                        // 否则"自参考"残差会被反复解释成航向误差而把航向拖飞。
                        val absVel = config.gnss
                        val absYaw = config.vision
                        val yawSigma = Math.toRadians(maxOf(ekf.yawSigmaDeg(), 1.5))
                        val sPerp = if (absVel) {
                            maxOf(0.22 * ev.speed, 0.05)
                        } else {
                            0.15 * ev.speed
                        }
                        ekf.updateStepVector(ev.speed, yawRef, sigma, sPerp, blockYaw = !absYaw && !absVel)
                        onPdr?.invoke(s.t, ev.speed, dir.x, dir.y)
                    }
                }

                // 航向低通（抑制迈步摆动）
                val yawNow = ekf.yaw
                headingLpf += (wrapAngle(yawNow - headingLpf)) * (dt / 0.55)

                if (s.t >= nextRecord) {
                    estimates.add(
                        Estimate(
                            s.t, ekf.p, ekf.v, ekf.yaw, ekf.horizontalSigma(), ekf.velocitySigma(),
                            ekf.yawSigmaDeg(), stepCount, gnssUsed, visUsed
                        )
                    )
                    if (debugLog.size < 20000) {
                        var dxn = 0.0
                        for (q in ekf.lastDx) dxn += q * q
                        debugLog.add(
                            "t=" + s.t + " kind=" + ekf.lastKind +
                                " p88=" + ekf.pAt(8, 8) + " p00=" + ekf.pAt(0, 0) +
                                " dx=" + kotlin.math.sqrt(dxn) +
                                " v=" + ekf.v.norm() + " sYaw=" + ekf.yawSigmaDeg()
                        )
                    }
                    nextRecord += recordDt
                }
            }
            // 补录终点
            estimates.add(
                Estimate(
                    ds.duration, ekf.p, ekf.v, ekf.yaw, ekf.horizontalSigma(), ekf.velocitySigma(),
                    ekf.yawSigmaDeg(), stepCount, gnssUsed, visUsed
                )
            )
        } else {
            val kf = PlanarKf(truth.first().p.x, truth.first().p.y)
            var t = 0.0
            val dt = 0.01
            var nextRecord = 0.0
            while (t <= ds.duration + 1e-9) {
                if (t > 0.0) kf.predict(dt)
                while (gnssIdx < ds.gnss.size && ds.gnss[gnssIdx].t <= t) {
                    val g = ds.gnss[gnssIdx]
                    kf.updatePosition(g.pos.x, g.pos.y, g.sigmaH)
                    gnssUsed++
                    gnssIdx++
                }
                while (visIdx < ds.vision.size && ds.vision[visIdx].t <= t) {
                    val vp = ds.vision[visIdx]
                    kf.updatePosition(vp.pos.x, vp.pos.y, vp.sigmaPos)
                    visUsed++
                    visIdx++
                }
                if (t >= nextRecord) {
                    estimates.add(
                        Estimate(
                            t, Vec3(kf.x, kf.y, 0.0), kf.velocity, 0.0,
                            kf.horizontalSigma, kf.velocitySigma, 0.0, 0, gnssUsed, visUsed
                        )
                    )
                    nextRecord += recordDt
                }
                t += dt
            }
        }

        val backend = if (useLoopClosure) buildPoseGraph(estimates, config) else null
        val optimizedPath = backend ?: estimates.map { it.p }

        val metrics = computeMetrics(estimates, optimizedPath, config, stepCount)
        return RunResult(ds.scenario, config, estimates, optimizedPath, truth, metrics)
    }

    private fun buildPoseGraph(estimates: List<Estimate>, config: SensorConfig): List<Vec3>? {
        if (estimates.size < 10) return null
        val g = PoseGraph()
        val sampled = ArrayList<Estimate>()
        var next = 0.0
        for (e in estimates) {
            if (e.t >= next) {
                sampled.add(e)
                next += 2.0
            }
        }
        if (sampled.last() != estimates.last()) sampled.add(estimates.last())

        for ((i, e) in sampled.withIndex()) g.addNode(e.p.x, e.p.y, e.yaw)
        val sigT = when {
            config.imu && config.vision -> 0.10
            config.imu && config.gnss -> 0.12
            config.imu -> 0.20
            config.vision && config.gnss -> 0.25
            config.vision -> 0.15
            else -> 0.6
        }
        val sigR = Math.toRadians(if (config.vision) 0.6 else 2.0)
        for (i in 0 until sampled.size - 1) {
            val a = sampled[i]
            val b = sampled[i + 1]
            val dx = b.p.x - a.p.x
            val dy = b.p.y - a.p.y
            val cosA = cos(a.yaw)
            val sinA = sin(a.yaw)
            val lx = cosA * dx + sinA * dy
            val ly = -sinA * dx + cosA * dy
            g.addEdge(i, i + 1, lx, ly, wrapAngle(b.yaw - a.yaw), sigT, sigR)
        }
        // 回环边：终点 ↔ 起点，"人已回到出发点"给出位置重合约束（航向不作约束）
        g.addEdge(
            sampled.size - 1, 0,
            0.0, 0.0, 0.0,
            if (config.imu) 0.15 else 0.35,
            1e6,
            isLoop = true
        )
        debugCostBefore = g.cost()
        g.optimize()
        debugGraph = g
        debugCostAfter = g.cost()
        return g.nodes.map { Vec3(it.x, it.y, 0.0) }
    }

    private fun computeMetrics(
        estimates: List<Estimate>,
        optimized: List<Vec3>,
        config: SensorConfig,
        steps: Int
    ): RunMetrics {
        val first = estimates.first()
        val last = estimates.last()
        val raw = hypot(last.p.x - first.p.x, last.p.y - first.p.y)

        val dtTruth = ds.truth[1].t - ds.truth[0].t
        var sumSq = 0.0
        var maxErr = 0.0
        var n = 0
        for (e in estimates) {
            val idx = (e.t / dtTruth).toInt().coerceIn(0, ds.truth.size - 1)
            val tp = ds.truth[idx].p
            val err = hypot(e.p.x - tp.x, e.p.y - tp.y)
            sumSq += err * err
            if (err > maxErr) maxErr = err
            n++
        }
        val ate = if (n > 0) sqrt(sumSq / n) else 0.0

        val truthYawEnd = ds.truth.last().yaw
        val yawErr = Math.toDegrees(abs(wrapAngle(last.yaw - truthYawEnd)))

        val opt = if (optimized.size >= 2) {
            hypot(optimized.last().x - optimized.first().x, optimized.last().y - optimized.first().y)
        } else raw

        val peakInfl = if (estimates.size > 3) {
            val maxS = estimates.maxOf { it.sigmaH }
            val endS = estimates.last().sigmaH
            if (endS > 1e-6) maxS / endS else 0.0
        } else 0.0

        return RunMetrics(
            loopErrorRaw = raw,
            loopErrorOptimized = opt,
            ateRmse = ate,
            ateMax = maxErr,
            finalYawErrDeg = yawErr,
            pathLength = ds.pathLength,
            duration = ds.duration,
            driftPer100m = if (ds.pathLength > 1) raw / ds.pathLength * 100.0 else raw,
            pdrSteps = steps,
            peakInflationRatio = peakInfl
        )
    }
}
