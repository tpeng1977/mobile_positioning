package dev.trident.core.sim

import dev.trident.core.fid.MarkerMap
import dev.trident.core.math.Quat
import dev.trident.core.math.Vec3
import dev.trident.core.model.GnssFix
import dev.trident.core.model.GnssSpec
import dev.trident.core.model.ImuSample
import dev.trident.core.model.ImuSpec
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** 隧道试验线：2 km，两处缓和曲线，无 GNSS。 */
object TunnelRoute {

    const val LENGTH = 2000.0

    val path: List<Vec3> by lazy { build() }

    private fun curvatureAt(s: Double): Double = when {
        s < 300.0 -> 0.0
        s < 650.0 -> 1.0 / 600.0      // 左转 33.4°
        s < 1250.0 -> 0.0
        s < 1600.0 -> -1.0 / 600.0    // 右转 33.4°，回正
        else -> 0.0
    }

    private fun build(): List<Vec3> {
        val step = 0.05
        val out = ArrayList<Vec3>((LENGTH / step).toInt() + 2)
        var x = 0.0
        var y = 0.0
        var yaw = 0.0
        var s = 0.0
        out.add(Vec3(0.0, 0.0, 0.0))
        while (s < LENGTH) {
            val k = curvatureAt(s)
            yaw += k * step
            x += cos(yaw) * step
            y += sin(yaw) * step
            s += step
            out.add(Vec3(x, y, 0.0))
        }
        return out
    }

    fun tangentYaw(s: Double): Double {
        var yaw = 0.0
        var acc = 0.0
        while (acc < s) {
            val d = minOf(0.05, s - acc)
            yaw += curvatureAt(acc) * d
            acc += d
        }
        return yaw
    }

    fun pointAt(s: Double): Vec3 {
        val idx = (s / 0.05).toInt().coerceIn(0, path.size - 1)
        return path[idx]
    }
}

/** 车辆真值：40 m/s，无步态摆动，只有悬挂振动与弯道侧向加速度。 */
class VehicleTruth(
    private val speed: Double = 40.0,
    private val seed: Long = 1L,
    val dt: Double = 0.005
) {

    lateinit var truth: List<TruthSample>
        private set

    /** 与真值同索引的沿路弧长。 */
    lateinit var arc: DoubleArray
        private set

    val duration: Double get() = truth.last().t

    init {
        val rng = Rng(seed)
        val out = ArrayList<TruthSample>((TunnelRoute.LENGTH / (speed * dt)).toInt() + 400)
        val sArr = ArrayList<Double>((TunnelRoute.LENGTH / (speed * dt)).toInt() + 400)
        var t = 0.0
        var s = 0.0
        val phase = rng.nextU() * 2 * PI
        while (s < TunnelRoute.LENGTH) {
            val rampU = (t / 1.5).coerceIn(0.0, 1.0)
            val eased = rampU * rampU * (3.0 - 2.0 * rampU)
            val v = speed * eased
            // 切向加速度必须显式给出：IMU 看不到"速度剖面"本身，只看到比力。
            // 漏掉它会让滤波器认为车还在静止，而真值已经加速到 40 m/s。
            val dEased = if (t < 1.5) (6.0 * rampU - 6.0 * rampU * rampU) / 1.5 else 0.0
            val aT = speed * dEased
            val yaw = TunnelRoute.tangentYaw(s)
            val k = curvatureOf(s)
            val vibrPitch = Math.toRadians(0.18) * sin(2 * PI * 2.2 * t + phase)
            val vibrRoll = Math.toRadians(0.12) * sin(2 * PI * 5.1 * t + 0.7)
            val q = Quat.fromYawPitchRoll(yaw, vibrPitch, vibrRoll)
            val an = v * v * k
            val a = Vec3(
                cos(yaw) * aT - sin(yaw) * an,
                sin(yaw) * aT + cos(yaw) * an,
                0.0
            )
            val vel = Vec3(cos(yaw) * v, sin(yaw) * v, 0.0)
            out.add(
                TruthSample(
                    t = t,
                    p = TunnelRoute.pointAt(s),
                    v = vel,
                    a = a,
                    q = q,
                    stance = false,
                    yaw = yaw
                )
            )
            sArr.add(s)
            t += dt
            s += v * dt
        }
        truth = out
        arc = sArr.toDoubleArray()
    }

    private fun curvatureOf(s: Double): Double = when {
        s < 300.0 -> 0.0
        s < 650.0 -> 1.0 / 600.0
        s < 1250.0 -> 0.0
        s < 1600.0 -> -1.0 / 600.0
        else -> 0.0
    }
}

/** 靶标观测（相机 30 Hz 读到的那一枚）。 */
data class Detection(
    val t: Double,
    val claimedId: Int,
    val trueId: Int,
    val pos: Vec3,
    val yaw: Double,
    val sigmaPos: Double,
    val sigmaYaw: Double,
    val range: Double
)

/**
 * 注入配置：用来验证"序列匹配是否真的防得住"。
 */
data class Injection(
    /** 单枚误读成下一枚的概率（跳步歧义） */
    val pMisread: Double = 0.0,
    /** 损坏标记序号（读到就跳过） */
    val damaged: Set<Int> = emptySet(),
    /** 脏污路段（沿路弧长区间），检测率降到 15% */
    val dirtyStretch: Pair<Double, Double>? = null,
    /** 旧漆与新漆共存：这些标记会读到 oldId，坐标相差约 2 个间距 */
    val dualPaintIdx: IntRange? = null,
    /** 共模测设偏差（整体平移，门限无从发现） */
    val surveyBias: Vec3 = Vec3.ZERO,
    /** 单枚测设噪声 */
    val surveyNoise: Double = 0.02,
    /** 安装朝向偏置（度），共模 */
    val installYawBiasDeg: Double = 0.0,
    /** 基础检测成功率 */
    val pDetect: Double = 0.97
) {
    companion object {
        val CLEAN = Injection()
        val MISREAD = Injection(pMisread = 0.03)
        val DAMAGE = Injection(damaged = setOf(12, 13, 14, 33, 34, 35))
        val DIRTY = Injection(dirtyStretch = 400.0 to 520.0)
        val DUAL_PAINT = Injection(dualPaintIdx = 20..24)
        val SURVEY_BIAS = Injection(surveyBias = Vec3(0.30, 0.18, 0.0))
        val MIXED = Injection(
            pMisread = 0.02,
            damaged = setOf(12, 13, 14),
            dirtyStretch = 400.0 to 520.0,
            dualPaintIdx = 60..63,
            surveyBias = Vec3(0.25, 0.12, 0.0),
            installYawBiasDeg = 0.4
        )

        val ALL = listOf(CLEAN, MISREAD, DAMAGE, DIRTY, DUAL_PAINT, SURVEY_BIAS, MIXED)
        val NAMES = listOf("无注入", "误读跳步", "标记损坏", "脏污段", "旧漆共存", "测设偏置", "综合注入")
    }
}

data class TunnelDataset(
    val truth: List<TruthSample>,
    val arc: DoubleArray,
    val imu: List<ImuSample>,
    val gnss: List<GnssFix>,
    val detections: List<Detection>,
    val map: MarkerMap,
    val duration: Double,
    val pathLength: Double
)

/**
 * 隧道传感器仿真：100 Hz IMU、门户处 3 帧 GNSS、30 Hz 靶标检测。
 * 靶标测量给的是"本车当前位置"（标签坐标 + 相对位姿），因此一旦编号读错，
 * 隐含的绝对位置会按两枚标签的坐标差发生跳变——这正是要检验的错误模式。
 */
class TunnelSim(
    private val truthGen: VehicleTruth,
    private val map: MarkerMap,
    private val injection: Injection,
    private val imuSpec: ImuSpec = ImuSpec.CONSUMER,
    private val gnssSpec: GnssSpec = GnssSpec.OPEN_SKY,
    private val seed: Long = 7L,
    private val gnssSeconds: Double = 3.0,
    private val frameRate: Double = 30.0
) {

    fun generate(withGnss: Boolean): TunnelDataset {
        val truth = truthGen.truth
        val imu = imuStream(truth)
        val gnss = if (withGnss) gnssStream(truth) else emptyList()
        val dets = detectionStream(truth)
        return TunnelDataset(
            truth = truth,
            arc = truthGen.arc,
            imu = imu,
            gnss = gnss,
            detections = dets,
            map = map,
            duration = truthGen.duration,
            pathLength = truthGen.arc.last()
        )
    }

    private fun imuStream(truth: List<TruthSample>): List<ImuSample> {
        val rng = Rng(seed * 1000 + 11)
        val decim = (1.0 / (truthGen.dt * 100.0)).toInt().coerceAtLeast(1)
        var bg = Vec3(rng.gauss(imuSpec.gyroBiasInit), rng.gauss(imuSpec.gyroBiasInit), rng.gauss(imuSpec.gyroBiasInit))
        var ba = Vec3(rng.gauss(imuSpec.accBiasInit), rng.gauss(imuSpec.accBiasInit), rng.gauss(imuSpec.accBiasInit))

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
        var i = 0
        while (i < truth.size) {
            val s0 = truth[i]
            val dt = if (lastT < 0) 0.0 else s0.t - lastT
            if (dt > 0) {
                bg = bg + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * (imuSpec.gyroBiasRw * sqrt(dt))
                ba = ba + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * (imuSpec.accBiasRw * sqrt(dt))
            }
            lastT = s0.t

            val j = minOf(i + decim, truth.size - 1)
            val span = truth[j].t - s0.t
            val wBody = if (span > 1e-9) {
                var dq = s0.q.conj().mul(truth[j].q)
                if (dq.w < 0.0) dq = Quat(-dq.w, -dq.x, -dq.y, -dq.z)
                val n = sqrt(dq.x * dq.x + dq.y * dq.y + dq.z * dq.z)
                if (n < 1e-12) Vec3.ZERO else {
                    val ang = 2.0 * atan2(n, dq.w)
                    Vec3(dq.x / n, dq.y / n, dq.z / n) * (ang / span)
                }
            } else Vec3.ZERO

            val m = minOf(i + decim / 2, truth.size - 1)
            val sm = truth[m]
            val rm = sm.q.toM3()
            val fWorld = sm.a + Vec3(0.0, 0.0, 9.81)
            val fBody = rm.t() * fWorld

            val accMeas = applyM(sa, fBody) + ba + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * imuSpec.accNoise
            val gyroMeas = applyM(sg, wBody) + bg + Vec3(rng.gauss(), rng.gauss(), rng.gauss()) * imuSpec.gyroNoise
            out.add(ImuSample(s0.t, gyroMeas, accMeas))
            i += decim
        }
        return out
    }

    private fun gnssStream(truth: List<TruthSample>): List<GnssFix> {
        val rng = Rng(seed * 1000 + 23)
        var bias = Vec3(rng.gauss(gnssSpec.biasInit), rng.gauss(gnssSpec.biasInit), rng.gauss(gnssSpec.biasInit))
        val out = ArrayList<GnssFix>()
        val step = (1.0 / (truthGen.dt * gnssSpec.rateHz)).toInt().coerceAtLeast(1)
        var i = 0
        while (i < truth.size && truth[i].t <= gnssSeconds) {
            val s = truth[i]
            out.add(
                GnssFix(
                    s.t,
                    Vec3(
                        s.p.x + bias.x + rng.gauss(gnssSpec.sigmaH),
                        s.p.y + bias.y + rng.gauss(gnssSpec.sigmaH),
                        s.p.z
                    ),
                    gnssSpec.sigmaH, gnssSpec.sigmaV,
                    Vec3(s.v.x + rng.gauss(gnssSpec.sigmaVel), s.v.y + rng.gauss(gnssSpec.sigmaVel), 0.0),
                    gnssSpec.sigmaVel
                )
            )
            i += step
        }
        return out
    }

    private fun detectionStream(truth: List<TruthSample>): List<Detection> {
        val rng = Rng(seed * 1000 + 37)
        val step = (1.0 / (truthGen.dt * frameRate)).toInt().coerceAtLeast(1)
        val surveyNoise = HashMap<Int, Vec3>()
        val out = ArrayList<Detection>()
        var i = 0
        while (i < truth.size) {
            val s = truth[i]
            val arcS = truthGen.arc[i]
            val markerIdx = markerInWindow(arcS)
            if (markerIdx >= 0) {
                val mk = map.marker(markerIdx)
                val dirty = injection.dirtyStretch?.let { arcS in it.first..it.second } ?: false
                val p = if (dirty) injection.pDetect * 0.15 else injection.pDetect
                if (!mk.damaged && rng.nextU() < p) {
                    var claimed = mk.id
                    // 误读成下一枚：唯一的"跳步"式错误
                    if (injection.pMisread > 0.0 && rng.nextU() < injection.pMisread) claimed = mk.id + 1
                    // 旧漆共存：该段读到的是老码（坐标相差 2 个间距）
                    if (injection.dualPaintIdx?.contains(markerIdx) == true && rng.nextU() < 0.8) claimed = mk.id + 2

                    val claimedIdx = map.indexOfId(claimed)
                    val offset = if (claimedIdx != null && claimedIdx != markerIdx) {
                        map.marker(claimedIdx).p - mk.p
                    } else Vec3.ZERO
                    val perMark = surveyNoise.getOrPut(markerIdx) {
                        Vec3(rng.gauss(injection.surveyNoise), rng.gauss(injection.surveyNoise), 0.0)
                    }
                    val range = (map.sOf(markerIdx) - arcS).coerceIn(3.0, 12.0)
                    val sigma = 0.02 + 0.03 * (range / 12.0)
                    val pos = s.p + perMark + injection.surveyBias + offset +
                        Vec3(rng.gauss(sigma), rng.gauss(sigma), 0.0)
                    val yaw = s.yaw + Math.toRadians(injection.installYawBiasDeg) + Math.toRadians(rng.gauss(0.5))
                    out.add(
                        Detection(
                            t = s.t,
                            claimedId = claimed,
                            trueId = mk.id,
                            pos = pos,
                            yaw = yaw,
                            sigmaPos = sigma,
                            sigmaYaw = Math.toRadians(0.5),
                            range = range
                        )
                    )
                }
            }
            i += step
        }
        return out
    }

    /** 读窗 4–12 m：取窗口内最近的一枚（真实相机的行为）。 */
    private fun markerInWindow(arcS: Double): Int {
        val first = map.nearestIndex(arcS + 4.0)
        for (k in first until minOf(first + 3, map.size)) {
            val ds = map.sOf(k) - arcS
            if (ds in 3.5..12.5) return k
            if (ds > 12.5) break
        }
        return -1
    }
}
