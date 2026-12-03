package dev.trident.core.est

import dev.trident.core.fid.MatchEvent
import dev.trident.core.fid.SequenceMatcher
import dev.trident.core.math.Quat
import dev.trident.core.math.Vec3
import dev.trident.core.math.wrapAngle
import dev.trident.core.model.ImuSpec
import dev.trident.core.sim.TunnelDataset
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

data class FidEstimate(
    val t: Double,
    val p: Vec3,
    val yaw: Double,
    val sigmaH: Double,
    val sigmaYawDeg: Double,
    val fixes: Int,
    val rejected: Int
)

data class FidMetrics(
    val endError: Double,
    val ateRmse: Double,
    val maxError: Double,
    val p95Error: Double,
    val timeAbove1m: Double,
    val ateSteady: Double,
    val maxSteady: Double,
    val fixes: Int,
    val rejects: Int,
    val unknowns: Int,
    val openAccepts: Int,
    val falseAccepts: Int,
    val detections: Int,
    val pathLength: Double,
    val duration: Double
)

data class FidRunResult(
    val estimates: List<FidEstimate>,
    val metrics: FidMetrics,
    val events: List<MatchEvent>,
    val truth: List<Vec3>,
    val truthArc: DoubleArray
)

/**
 * 隧道/无 GNSS 场景的定位引擎：IMU + 提前测设的靶标（经序列匹配后作为绝对观测）。
 *
 * 靶标观测给的是"本车当前位置 + 航向"，因此它是真正的位置量测，而不是相对约束；
 * IMU 负责两次观测之间的桥接，序列匹配负责决定"这条观测要不要采信"。
 */
class FidRunner(
    private val ds: TunnelDataset,
    private val imuSpec: ImuSpec = ImuSpec.CONSUMER,
    private val useImu: Boolean = true,
    private val useFid: Boolean = true,
    /** 稳态统计的起点：排除门户 GNSS 与首枚靶标捕获的过渡段 */
    private val steadyFrom: Double = 3.0
) {

    private val recordDt = 0.1

    fun run(matcher: SequenceMatcher?): FidRunResult {
        val truth = ds.truth
        val estimates = ArrayList<FidEstimate>()
        val events = ArrayList<MatchEvent>()

        var detIdx = 0
        var gnssIdx = 0
        var fixes = 0
        var rejects = 0
        var falseAccepts = 0

        if (useImu) {
            val t0 = truth.first()
            val ekf = InsEkf(
                p = t0.p + Vec3(1.0, -0.6, 0.0),
                v = t0.v,
                q = Quat.fromYawPitchRoll(t0.yaw + Math.toRadians(1.5), 0.0, 0.0),
                bg = Vec3.ZERO,
                ba = Vec3.ZERO,
                spec = imuSpec
            )
            // 门户处有 3 s 的 GNSS：初始协方差取"刚拿到一帧定位"的量级
            ekf.P[0, 0] = 4.0
            ekf.P[1, 1] = 4.0
            ekf.P[3, 3] = 0.5
            ekf.P[4, 4] = 0.5
            ekf.P[8, 8] = Math.toRadians(3.0).let { it * it }

            var lastT = ds.imu.firstOrNull()?.t ?: 0.0
            var nextRecord = 0.0
            var auxTick = 0

            for (s in ds.imu) {
                val dt = s.t - lastT
                if (dt <= 0.0) { lastT = s.t; continue }
                ekf.predict(s.gyro, s.acc, dt)
                lastT = s.t

                // 车辆辅助观测（10 Hz）：
                //  1) 非完整约束：横向速度=0，经速度-航向互协方差直接约束航向；
                //  2) 重力方向：仅在比力接近 |g| 时（直道匀速）用于水平保持，σ 放宽以免弯道污染。
                auxTick++
                if (auxTick % 10 == 0) {
                    ekf.updateLateralZero(0.25)
                    val accN = (s.acc - ekf.ba).norm()
                    if (Math.abs(accN - 9.81) < 0.55) ekf.updateGravityDirection(s.acc, 0.12)
                }

                while (gnssIdx < ds.gnss.size && ds.gnss[gnssIdx].t <= s.t) {
                    val g = ds.gnss[gnssIdx]
                    ekf.updatePosition(g.pos.x, g.pos.y, g.sigmaH)
                    ekf.updateVelocity(g.vel.x, g.vel.y, g.sigmaVel)
                    gnssIdx++
                }

                if (useFid && matcher != null) {
                    while (detIdx < ds.detections.size && ds.detections[detIdx].t <= s.t) {
                        val d = ds.detections[detIdx]
                        detIdx++
                        val sPred = ds.map.projectS(ekf.p)
                        val ev = matcher.decide(d.t, d.claimedId, sPred, ekf.horizontalSigma(), d.range)
                        if (ev.applied) {
                            if (d.claimedId != d.trueId) falseAccepts++
                            if (ev.decision == dev.trident.core.fid.Decision.ACCEPT_OPEN) {
                                // 地图重定位：连续冲突说明"模型错了"，此时应让地图接管，
                                // 把位置/航向协方差放宽，使这次观测能以较大增益把状态拉回。
                                ekf.P[0, 0] = maxOf(ekf.P[0, 0], 4.0)
                                ekf.P[1, 1] = maxOf(ekf.P[1, 1], 4.0)
                                ekf.P[8, 8] = maxOf(ekf.P[8, 8], Math.toRadians(2.5).let { it * it })
                            }
                            ekf.updatePosition(d.pos.x, d.pos.y, d.sigmaPos)
                            ekf.updateYaw(d.yaw, d.sigmaYaw)
                            fixes++
                        } else {
                            rejects++
                        }
                        events.add(ev)
                    }
                } else {
                    while (detIdx < ds.detections.size && ds.detections[detIdx].t <= s.t) detIdx++
                }

                if (s.t >= nextRecord) {
                    estimates.add(
                        FidEstimate(
                            s.t, ekf.p, ekf.yaw, ekf.horizontalSigma(), ekf.yawSigmaDeg(), fixes, rejects
                        )
                    )
                    nextRecord += recordDt
                }
            }
            estimates.add(
                FidEstimate(ds.duration, ekf.p, ekf.yaw, ekf.horizontalSigma(), ekf.yawSigmaDeg(), fixes, rejects)
            )
        } else {
            // 无 IMU：平面常速滤波 + 每隔一枚的绝对观测（不再有姿态/航向概念）
            val kf = PlanarKf(truth.first().p.x + 1.0, truth.first().p.y - 0.6)
            var t = 0.0
            val dt = 0.01
            var nextRecord = 0.0
            var yawHold = truth.first().yaw
            while (t <= ds.duration + 1e-9) {
                if (t > 0.0) kf.predict(dt)
                while (detIdx < ds.detections.size && ds.detections[detIdx].t <= t) {
                    val d = ds.detections[detIdx]
                    detIdx++
                    if (!useFid || matcher == null) continue
                    val sPred = ds.map.projectS(Vec3(kf.x, kf.y, 0.0))
                    val ev = matcher.decide(d.t, d.claimedId, sPred, kf.horizontalSigma, d.range)
                    if (ev.applied) {
                        if (d.claimedId != d.trueId) falseAccepts++
                        kf.updatePosition(d.pos.x, d.pos.y, d.sigmaPos)
                        yawHold = d.yaw
                        fixes++
                    } else rejects++
                    events.add(ev)
                }
                if (t >= nextRecord) {
                    estimates.add(
                        FidEstimate(t, Vec3(kf.x, kf.y, 0.0), yawHold, kf.horizontalSigma, 0.0, fixes, rejects)
                    )
                    nextRecord += recordDt
                }
                t += dt
            }
        }

        val metrics = computeMetrics(estimates, fixes, rejects, falseAccepts, ds.detections.size)
        return FidRunResult(
            estimates = estimates,
            metrics = metrics,
            events = events,
            truth = truth.map { Vec3(it.p.x, it.p.y, 0.0) },
            truthArc = ds.arc
        )
    }

    private fun computeMetrics(
        estimates: List<FidEstimate>,
        fixes: Int,
        rejects: Int,
        falseAccepts: Int,
        detCount: Int
    ): FidMetrics {
        val dtTruth = ds.truth[1].t - ds.truth[0].t
        var sumSq = 0.0
        var maxErr = 0.0
        var above = 0
        var sumSqSteady = 0.0
        var maxSteady = 0.0
        var steadyCount = 0
        // 稳态口径：排除门户 GNSS 与首枚靶标捕获的启动过程，只统计"纯粹靠靶标+惯导"的段
        val steady = steadyFrom
        val errs = ArrayList<Double>(estimates.size)
        for (e in estimates) {
            val idx = (e.t / dtTruth).toInt().coerceIn(0, ds.truth.size - 1)
            val tp = ds.truth[idx].p
            val err = hypot(e.p.x - tp.x, e.p.y - tp.y)
            errs.add(err)
            sumSq += err * err
            if (err > maxErr) maxErr = err
            if (err > 1.0) above++
            if (e.t >= steady) {
                sumSqSteady += err * err
                steadyCount++
                if (err > maxSteady) maxSteady = err
            }
        }
        val sorted = errs.sorted()
        val p95 = if (sorted.isEmpty()) 0.0 else sorted[((sorted.size - 1) * 0.95).toInt().coerceIn(0, sorted.size - 1)]
        val end = errs.lastOrNull() ?: 0.0
        return FidMetrics(
            endError = end,
            ateRmse = if (errs.isEmpty()) 0.0 else sqrt(sumSq / errs.size),
            maxError = maxErr,
            p95Error = p95,
            timeAbove1m = above * 0.1,
            ateSteady = if (steadyCount == 0) 0.0 else sqrt(sumSqSteady / steadyCount),
            maxSteady = maxSteady,
            fixes = fixes,
            rejects = rejects,
            unknowns = 0,
            openAccepts = 0,
            falseAccepts = falseAccepts,
            detections = detCount,
            pathLength = ds.pathLength,
            duration = ds.duration
        )
    }
}
