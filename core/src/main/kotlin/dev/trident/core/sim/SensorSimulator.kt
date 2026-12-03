package dev.trident.core.sim

import dev.trident.core.math.M3
import dev.trident.core.math.Vec3
import dev.trident.core.model.GnssFix
import dev.trident.core.model.GnssSpec
import dev.trident.core.model.ImuSample
import dev.trident.core.model.ImuSpec
import dev.trident.core.model.SensorConfig
import dev.trident.core.model.VisionPose
import dev.trident.core.model.VisionSpec
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

data class SimDataset(
    val scenario: Scenario,
    val config: SensorConfig,
    val truth: List<TruthSample>,
    val imu: List<ImuSample>,
    val gnss: List<GnssFix>,
    val vision: List<VisionPose>,
    val pathLength: Double,
    val duration: Double
)

/**
 * 传感器仿真：由真值轨迹生成带噪声/零偏/漂移的 IMU、GNSS、视觉观测。
 * 每类传感器拥有独立的随机源，保证「只开某一组合」时观测序列本身可比。
 */
class SensorSimulator(
    private val traj: TrajectoryGenerator,
    private val imuSpec: ImuSpec = ImuSpec.CONSUMER,
    private val gnssSpec: GnssSpec = GnssSpec.OPEN_SKY,
    private val visionSpec: VisionSpec = VisionSpec.DEFAULT,
    private val seed: Long = 7L
) {

    private val imuRate = 100.0
    private val gyroNoiseDensity = imuSpec.gyroNoise
    private val accNoiseDensity = imuSpec.accNoise

    fun generate(config: SensorConfig): SimDataset {
        val truth = traj.truth
        val omegas = traj.worldAngularRate(truth)
        val imu = if (config.imu) imuStream(truth, omegas) else emptyList()
        val gnss = if (config.gnss) gnssStream(truth) else emptyList()
        val vision = if (config.vision) visionStream(truth) else emptyList()
        return SimDataset(
            scenario = traj.scenario,
            config = config,
            truth = truth,
            imu = imu,
            gnss = gnss,
            vision = vision,
            pathLength = traj.pathLength,
            duration = traj.duration
        )
    }

    // ---------------------------------------------------------------- IMU

    private fun imuStream(truth: List<TruthSample>, omegas: List<Vec3>): List<ImuSample> {
        val rng = Rng(seed * 1000 + 11)
        val decim = (1.0 / (traj.dt * imuRate)).toInt().coerceAtLeast(1)

        var bg = Vec3(rng.gauss(imuSpec.gyroBiasInit), rng.gauss(imuSpec.gyroBiasInit), rng.gauss(imuSpec.gyroBiasInit))
        var ba = Vec3(rng.gauss(imuSpec.accBiasInit), rng.gauss(imuSpec.accBiasInit), rng.gauss(imuSpec.accBiasInit))

        // 标度因数 / 轴间不正交（每次试验固定）
        val sa = DoubleArray(9) { 0.0 }
        val sg = DoubleArray(9) { 0.0 }
        for (i in 0 until 3) {
            sa[i * 4] = 1.0 + rng.gauss(imuSpec.accScaleErr)
            sg[i * 4] = 1.0 + rng.gauss(imuSpec.gyroScaleErr)
        }
        for (i in 0 until 3) for (j in 0 until 3) {
            if (i != j) {
                sa[i * 3 + j] = rng.gauss(imuSpec.accAxisMisalign)
                sg[i * 3 + j] = rng.gauss(imuSpec.gyroAxisMisalign)
            }
        }
        fun applyM(m: DoubleArray, v: Vec3) = Vec3(
            m[0] * v.x + m[1] * v.y + m[2] * v.z,
            m[3] * v.x + m[4] * v.y + m[5] * v.z,
            m[6] * v.x + m[7] * v.y + m[8] * v.z
        )

        val out = ArrayList<ImuSample>(truth.size / decim + 1)
        var lastT = -1.0
        val swayPhase = rng.nextU() * 2 * PI

        var i = 0
        while (i < truth.size) {
            val s = truth[i]
            val dt = if (lastT < 0) 0.0 else s.t - lastT
            if (dt > 0) {
                bg = bg + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * (imuSpec.gyroBiasRw * sqrt(dt))
                ba = ba + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * (imuSpec.accBiasRw * sqrt(dt))
            }
            lastT = s.t

            val r = s.q.toM3()
            // 陀螺：取与采样区间严格等长的姿态增量，避免「半区间角速度 + 整区间积分」的整流误差
            val j = minOf(i + decim, truth.size - 1)
            val span = truth[j].t - s.t
            val wBody = if (span > 1e-9) {
                var dq = s.q.conj().mul(truth[j].q)
                // 四元数双覆盖：q 与 -q 表示同一姿态。航向跨越 ±180° 时相邻样本的四元数
                // 可能出现符号翻转，直接取角会得到 ~2π 的"整圈旋转"（100 Hz 下即 628 rad/s 的假陀螺尖峰）。
                // 按最短弧选符号，是标准做法。
                if (dq.w < 0.0) dq = dev.trident.core.math.Quat(-dq.w, -dq.x, -dq.y, -dq.z)
                val n = sqrt(dq.x * dq.x + dq.y * dq.y + dq.z * dq.z)
                if (n < 1e-12) Vec3.ZERO
                else {
                    val ang = 2.0 * atan2(n, dq.w)
                    Vec3(dq.x / n, dq.y / n, dq.z / n) * (ang / span)
                }
            } else Vec3.ZERO

            // 加速度：取区间中点的姿态/加速度，代表该 10 ms 内的均值
            val m = minOf(i + decim / 2, truth.size - 1)
            val sm = truth[m]
            val rm = sm.q.toM3()
            val walkFactor = (sm.speed / 0.6).coerceIn(0.0, 1.0)
            val gait = walkFactor * (
                1.15 * sin(2 * PI * 1.75 * sm.t + swayPhase) + 0.42 * sin(2 * PI * 3.5 * sm.t)
                )
            val fWorld = sm.a + Vec3(0.0, 0.0, 9.81 + gait)
            val fBody = rm.t() * fWorld

            val accTrue = applyM(sa, fBody)
            val gyroTrue = applyM(sg, wBody)
            val accMeas = accTrue + ba + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * accNoiseDensity
            val gyroMeas = gyroTrue + bg + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * gyroNoiseDensity

            out.add(ImuSample(s.t, gyroMeas, accMeas))
            i += decim
        }
        return out
    }

    // --------------------------------------------------------------- GNSS

    private fun gnssStream(truth: List<TruthSample>): List<GnssFix> {
        val rng = Rng(seed * 1000 + 23)
        val rate = gnssSpec.rateHz
        val step = (1.0 / (traj.dt * rate)).toInt().coerceAtLeast(1)
        var bias = Vec3(
            rng.gauss(gnssSpec.biasInit), rng.gauss(gnssSpec.biasInit), rng.gauss(gnssSpec.biasInit) * 1.6
        )
        val out = ArrayList<GnssFix>()
        var lastT = -1.0
        var i = 0
        while (i < truth.size) {
            val s = truth[i]
            val dt = if (lastT < 0) 0.0 else s.t - lastT
            if (dt > 0) {
                val k = gnssSpec.biasRw * sqrt(dt)
                bias = bias + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * k
            }
            lastT = s.t
            val pos = Vec3(
                s.p.x + bias.x + rng.gauss(gnssSpec.sigmaH),
                s.p.y + bias.y + rng.gauss(gnssSpec.sigmaH),
                s.p.z + bias.z + rng.gauss(gnssSpec.sigmaV)
            )
            val vel = if (s.speed > 0.3) {
                Vec3(
                    s.v.x + rng.gauss(gnssSpec.sigmaVel),
                    s.v.y + rng.gauss(gnssSpec.sigmaVel),
                    0.0
                )
            } else Vec3.ZERO
            out.add(GnssFix(s.t, pos, gnssSpec.sigmaH, gnssSpec.sigmaV, vel, gnssSpec.sigmaVel))
            i += step
        }
        return out
    }

    // ------------------------------------------------------------- Vision

    private fun visionStream(truth: List<TruthSample>): List<VisionPose> {
        val rng = Rng(seed * 1000 + 37)
        val rate = visionSpec.rateHz
        val step = (1.0 / (traj.dt * rate)).toInt().coerceAtLeast(1)
        val initYawErr = Math.toRadians(rng.gauss(visionSpec.initYawErrDeg))
        val initPos = Vec3(rng.gauss(visionSpec.initPosErr), rng.gauss(visionSpec.initPosErr), 0.0)
        val scale = 1.0 + rng.gauss(visionSpec.scaleErr)

        var drift = Vec3.ZERO
        var yawDrift = 0.0
        val origin = truth.first().p
        val out = ArrayList<VisionPose>()

        var i = 0
        var prevDist = 0.0
        while (i < truth.size) {
            val s = truth[i]
            val dist = (s.p - origin).hNorm()
            val ds = (dist - prevDist).coerceAtLeast(0.0)
            prevDist = dist
            if (ds > 0) {
                val k = visionSpec.driftK * sqrt(ds)
                drift = drift + Vec3(rng.gauss(), rng.gauss(), 0.0) * k
                yawDrift += rng.gauss() * Math.toRadians(visionSpec.yawDriftK) * sqrt(ds / 10.0)
            }

            val d = s.p - origin
            val scaled = d * scale
            val rotated = Vec3(
                scaled.x * kotlin.math.cos(initYawErr) - scaled.y * kotlin.math.sin(initYawErr),
                scaled.x * kotlin.math.sin(initYawErr) + scaled.y * kotlin.math.cos(initYawErr),
                0.0
            )
            val pos = rotated + initPos + drift + Vec3(rng.gauss(visionSpec.posNoise), rng.gauss(visionSpec.posNoise), 0.0) + origin
            val sigmaPos = 0.01 + visionSpec.driftK * sqrt(dist + 0.5)
            val yaw = s.yaw + initYawErr + yawDrift + Math.toRadians(rng.gauss(0.15))
            out.add(
                VisionPose(
                    t = s.t,
                    pos = pos,
                    yaw = yaw,
                    sigmaPos = sigmaPos,
                    sigmaYaw = Math.toRadians(0.2) + Math.toRadians(visionSpec.yawDriftK) * sqrt(dist / 10.0)
                )
            )
            i += step
        }
        return out
    }

    companion object {
        fun identityFrame(): M3 = M3.identity()
    }
}
