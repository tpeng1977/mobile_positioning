package dev.trident.app.live

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import dev.trident.app.data.RunRecord
import dev.trident.core.est.InsEkf
import dev.trident.core.est.PdrEngine
import dev.trident.core.est.StaticDetector
import dev.trident.core.math.Quat
import dev.trident.core.math.Vec3
import dev.trident.core.model.ImuSpec
import java.util.Locale
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** 轨迹点：相对起点的 ENU（z 为相对高程），v 为该时刻水平速度 */
data class TrackPt(val t: Double, val x: Double, val y: Double, val z: Double, val v: Double)

/** 采集条一句话的来源（文案由 UI 按语言渲染，引擎只给结构化事实） */
enum class NoteKind { IDLE, CALIBRATING, CALIBRATED, CALIBRATED_WEAK, STOPPED, AUTO_STOPPED, CLEARED, GNSS_OFF, CALIB_RUNNING, CALIB_FAILED }

/** 视觉通道状态：语言无关的状态码 */
enum class VioKind { OFF, STOPPED, STARTING, TRACKING, NO_CAMERA, NO_GPLAY, NO_CAPABILITY, EGL_FAIL, SESSION_FAIL, ERROR }

/** 高程来源 */
enum class ZKind { NONE, BARO, GNSS }

/** 自检行：key 由 UI 翻译，value 是纯数值/单位 */
data class Health(val key: String, val ok: Boolean, val value: String)

data class LiveState(
    val running: Boolean = false,
    val calibrated: Boolean = false,
    val imuHz: Double = 0.0,
    val gnssFixes: Int = 0,
    val gnssOn: Boolean = false,
    val x: Double = 0.0,
    val y: Double = 0.0,
    val yawDeg: Double = 0.0,
    val speed: Double = 0.0,
    val steps: Int = 0,
    /** 最近一步的步长（m）与步频（Hz），用来解释里程是怎么算出来的 */
    val stepLen: Double = 0.0,
    val cadence: Double = 0.0,
    val travelled: Double = 0.0,
    /** 视觉（ARCore VIO）通道状态 */
    val vioKind: VioKind = VioKind.OFF,
    val vioDetail: String = "",
    /** 视觉累计里程（米），用于与 GNSS/惯导里程对照 */
    val vioDist: Double = 0.0,
    /** 视觉观测已被滤波采纳的次数 */
    val vioUpdates: Int = 0,
    /** 视觉更新率（Hz） */
    val vioHz: Double = 0.0,
    /** 相对起点的高程（米） */
    val z: Double = 0.0,
    /** 高程来源 */
    val zKind: ZKind = ZKind.NONE,
    /** 本次采集的完整三维轨迹（自由路径，不限形状） */
    val track: List<TrackPt> = emptyList(),
    /** 最近 2.4 s 的加速度模长波形，用于诊断步态检测 */
    val wave: List<Float> = emptyList(),
    val noteKind: NoteKind = NoteKind.IDLE,
    /** 标定后的陀螺零偏（rad/s） */
    val gyroBias: Double = 0.0,
    /** 步长标定目标距离（0 表示不在标定） */
    val calibTarget: Double = 0.0,
    /** GNSS 水平精度（m）与卫星数 */
    val gnssAcc: Double = 0.0,
    val gnssSats: Int = 0,
    /** 当前使用的固定步长（0 = Weinberg 自动） */
    val fixedStep: Double = 0.0,
    /** 本次采集已进行的秒数（运行中实时走表，站着不动也会计时） */
    val runSec: Double = 0.0
)

/**
 * 真机实时融合：直接复用 :core 的 15 维 ESKF + PDR + ZUPT，
 * 输入为设备 IMU（加速度计 + 陀螺仪）与 GNSS（LocationManager），
 * 与离线基准使用的是同一套滤波器代码，保证"实验即产品"。
 */
class LiveEngine(private val ctx: Context) : SensorEventListener, LocationListener {

    private val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    private var ekf = InsEkf(spec = ImuSpec.CONSUMER)
    private var pdr = PdrEngine(0.45)
    private var staticDet = StaticDetector()

    /** 个人步长（米），0 表示按 Weinberg 自动估计 */
    private var fixedStep = 0.0
    private var calibTarget = 0.0

    private var calibN = 0
    private var accSum = Vec3.ZERO
    private var gyroSum = Vec3.ZERO
    private var calibrated = false
    /** 标定窗口里没有一段真正的静止（边走边按开始），零偏可信度下降，要在界面上说清楚 */
    private var calibWeak = false
    private var calibStartT = 0.0
    private var gyroBias = 0.0

    private var lastT = 0.0
    private var t0 = 0.0
    private var steps = 0
    /** 清空轨迹时记下已走的步数，之后的步数从 0 重新计 */
    private var stepBase = 0
    private var travelled = 0.0
    private var imuCount = 0
    private var rateT = 0.0
    private var gnssFixes = 0
    private var gnssAcc = 0.0
    private var gnssSats = 0
    private var origin: Vec3? = null
    private var gnssPos: Vec3? = null
    private var lastEmit = 0.0
    /** 上一次步态事件时刻；超过 1 s 没有新步，就必须把速度拉回 0 */
    private var lastStepT = Double.NaN
    /** PDR 积分位置：每一步按"步长 + 航向"直接推进，作为位置级观测拉回滤波器 */
    private var pdrX = 0.0
    private var pdrY = 0.0
    private var lastGyro = Vec3.ZERO
    private var lastAcc = Vec3.ZERO
    private var noteKind = NoteKind.IDLE
    private var active = false

    // ---- 三维轨迹（自由路径，任意形状）----
    private val track = ArrayList<TrackPt>()
    private var trackBaseX = 0.0
    private var trackBaseY = 0.0
    private var zSm = 0.0
    private var zAlt0 = Double.NaN
    private var zKind = ZKind.NONE
    private var hasPressure = false

    // ---- 步态波形（最近 2.4 s，100 Hz）----
    private val wave = FloatArray(240)
    private var waveHead = 0

    // ---- 视觉通道（ARCore VIO）----
    private var arcore: ArCoreSource? = null
    private var vioRequested = false
    private var vioKind = VioKind.OFF
    private var vioDetail = ""
    private var vioDist = 0.0
    private var vioUpdates = 0
    private var vioSamples = 0
    private var vioSpan = 0.0
    private var yawRef = 0.0
    private var yawRefSet = false
    private var yawFlip = 1.0
    private var yawRejects = 0
    private var camRetry = 0
    private var lastVioT = 0.0
    private val main = android.os.Handler(Looper.getMainLooper())

    /** 卫星视图：只数"参与解算"的卫星，这是 GNSS 质量卡最实在的一列 */
    private val gnssCb: GnssStatus.Callback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            var used = 0
            var total = 0
            for (i in 0 until status.satelliteCount) {
                total++
                if (status.usedInFix(i)) used++
            }
            gnssSatsTotal = total
            if (used > 0) gnssSats = used
        }
    }
    private var gnssSatsTotal = 0

    var onState: ((LiveState) -> Unit)? = null

    init {
        // 自检面板在未启动时也要如实显示气压计是否存在
        hasPressure = sm.getDefaultSensor(Sensor.TYPE_PRESSURE) != null
        if (hasPressure) zKind = ZKind.BARO
        fixedStep = dev.trident.app.data.Prefs.fixedStep(ctx)
    }

    fun hasGyro(): Boolean = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
    fun hasAccel(): Boolean = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    fun canGnss(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun canCamera(): Boolean =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    /** 设置个人步长（0 = 恢复自动估计）；下一次开始采集生效 */
    fun setFixedStep(v: Double) {
        fixedStep = v
        dev.trident.app.data.Prefs.setFixedStep(ctx, v)
        emit(force = true)
    }

    /** 开始一次步长标定：走完 d 米后调用 finishCalib() */
    fun startCalib(d: Double) {
        calibTarget = d
        start(withVision = false)
        noteKind = NoteKind.CALIB_RUNNING
        emit(force = true)
    }

    /** 结束标定：步长 = 目标距离 / 步数；步数太少返回 null */
    fun finishCalib(): Double? {
        val n = steps
        val d = calibTarget
        stop()
        calibTarget = 0.0
        if (d <= 0.0 || n < 5) {
            noteKind = NoteKind.CALIB_FAILED
            emit(force = true)
            return null
        }
        val len = (d / n).coerceIn(0.30, 1.20)
        setFixedStep(len)
        noteKind = NoteKind.CALIBRATED
        emit(force = true)
        return len
    }

    @SuppressLint("MissingPermission")
    fun start(withVision: Boolean = false) {
        // 已经在跑就别再注册一遍传感器：重复 registerListener 会让采样事件翻倍，
        // 后续 stop 也只能摘掉一次，等于把监听器永远留在系统里。
        if (active) return
        // 上一轮如果还挂着 ARCore 会话（异常路径没走到 detach），先释放再开新的一段
        if (arcore != null) detachVision()
        active = true
        ekf = InsEkf(spec = ImuSpec.CONSUMER)
        pdr = PdrEngine(0.45, fixedStep = fixedStep)
        staticDet = StaticDetector()
        calibrated = false
        calibN = 0
        calibWeak = false
        calibStartT = 0.0
        gyroBias = 0.0
        accSum = Vec3.ZERO
        gyroSum = Vec3.ZERO
        lastT = 0.0
        t0 = 0.0
        steps = 0
        stepBase = 0
        lastStepT = Double.NaN
        travelled = 0.0
        imuCount = 0
        rateT = 0.0
        gnssFixes = 0
        gnssAcc = 0.0
        gnssSats = 0
        origin = null
        gnssPos = null
        vioDist = 0.0
        vioUpdates = 0
        vioSamples = 0
        vioSpan = 0.0
        yawRefSet = false
        yawFlip = 1.0
        yawRejects = 0
        track.clear()
        waveHead = 0
        java.util.Arrays.fill(wave, 0f)
        // 起点即原点：本次采集的位移一律相对按下"开始采集"时的位置
        trackBaseX = ekf.p.x
        trackBaseY = ekf.p.y
        pdrX = ekf.p.x
        pdrY = ekf.p.y
        zSm = 0.0
        zAlt0 = Double.NaN
        zKind = if (hasPressure) ZKind.BARO else ZKind.NONE
        noteKind = NoteKind.CALIBRATING

        sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
        // 气压计提供相对高程，让轨迹真正是三维的（没有气压计则退回 GNSS 高程）
        sm.getDefaultSensor(Sensor.TYPE_PRESSURE)?.let { p ->
            hasPressure = true
            zKind = ZKind.BARO
            sm.registerListener(this, p, SensorManager.SENSOR_DELAY_UI)
        }

        if (canGnss()) {
            runCatching {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this, Looper.getMainLooper())
            }
            // 卫星数只有 GnssStatus 给得准：Location.extras 里的 satellites 在多数机型上是空的
            // 第二个参数是 Handler（不是 Looper），必须显式给主线程 Handler
            runCatching { lm.registerGnssStatusCallback(gnssCb, android.os.Handler(Looper.getMainLooper())) }
        }
        vioRequested = withVision
        if (withVision) attachVision() else vioKind = VioKind.OFF
        emit(force = true)
    }

    /** 运行中开关视觉通道。 */
    fun setVision(on: Boolean) {
        if (on == vioRequested) return
        vioRequested = on
        if (on) attachVision() else detachVision()
        emit(force = true)
    }

    private fun ensureCamera(): Boolean {
        if (canCamera()) return true
        (ctx as? android.app.Activity)?.let {
            androidx.core.app.ActivityCompat.requestPermissions(it, arrayOf(Manifest.permission.CAMERA), 1002)
        }
        vioKind = VioKind.NO_CAMERA
        return false
    }

    private fun attachVision() {
        if (!ensureCamera()) {
            // 刚弹完权限框，用户授权后自动重试；连续 3 次仍无权限就放弃
            if (camRetry < 3) {
                camRetry++
                main.postDelayed({
                    if (vioRequested && arcore == null) attachVision()
                }, 4500L)
            }
            return
        }
        camRetry = 0
        val src = arcore ?: ArCoreSource(ctx).also { arcore = it }
        src.onStatus = { code, detail ->
            // ARCore 回调在它自己的线程上：状态字段统一在主线程写，避免读到半更新的值
            main.post {
                // 已经关掉视觉还想"补发"状态（例如 stop() 后的 "off"）就不要写回界面，
                // 否则刚显示"已停止"的通道会被迟到的回调改成"出错"。
                if (!vioRequested && code != "off") return@post
                vioKind = when (code) {
                    "starting" -> VioKind.STARTING
                    "tracking" -> VioKind.TRACKING
                    "no_gplay" -> VioKind.NO_GPLAY
                    "no_capability" -> VioKind.NO_CAPABILITY
                    "egl" -> VioKind.EGL_FAIL
                    "session" -> VioKind.SESSION_FAIL
                    "off" -> VioKind.OFF
                    else -> VioKind.ERROR
                }
                vioDetail = detail
                emit()
            }
        }
        src.onSample = { s -> main.post { onVio(s) } }
        vioKind = VioKind.STARTING
        src.start()
    }

    private fun detachVision() {
        arcore?.shutdown()
        arcore = null
        vioKind = VioKind.STOPPED
        vioDetail = ""
    }

    /**
     * 视觉增量进入滤波器。两路观测都是"帧不变"量，不需要任何坐标系对齐：
     * ① 水平位移标量 → 速度观测（抑制 IMU 的尺度漂移）；
     * ② 绕垂直轴转角 → 相对航向伪观测，把陀螺随机游走钉住。
     */
    private fun onVio(s: VioSample) {
        if (!s.dist.isFinite() || !s.dyaw.isFinite() || !s.dt.isFinite() || s.dt <= 0.0) return
        vioSamples++
        vioSpan += s.dt
        vioDist += s.dist
        lastVioT = s.t
        if (!calibrated) return
        val dt = s.dt.coerceIn(0.04, 0.30)
        val v = s.dist / dt

        if (v > 0.25) {
            ekf.updateSpeed(v, maxOf(0.04 * v, 0.10))
        }

        if (!yawRefSet) {
            yawRef = ekf.yaw
            yawRefSet = true
        }
        val dPsi = yawFlip * s.dyaw
        val target = yawRef + dPsi
        val res = wrapPi(target - ekf.yaw)
        if (abs(res) > Math.toRadians(10.0)) {
            // 符号或尺度不一致：先拒收，连续 12 次后翻转一次符号（防"视觉和陀螺互相拉扯"）
            yawRejects++
            if (yawRejects >= 12 && yawFlip > 0.0) {
                yawFlip = -1.0
                yawRejects = 0
            }
        } else {
            ekf.updateYaw(target, Math.toRadians(0.6))
            yawRejects = 0
            vioUpdates++
        }
        yawRef = ekf.yaw
    }

    private fun wrapPi(a: Double): Double {
        if (!a.isFinite()) return 0.0
        var r = a % (2.0 * Math.PI)
        if (r > Math.PI) r -= 2.0 * Math.PI
        if (r < -Math.PI) r += 2.0 * Math.PI
        return r
    }

    fun stop(auto: Boolean = false) {
        // 先把停止瞬间的位置补进轨迹，否则最后几步会丢在采样间隔里
        if (active && calibrated) record(nowT())
        // 一步没走、但确实录了一段时间的会话（现场常用来验证 GNSS/视觉链路）也留一个终点，
        // 让「最近采集」里能看到"0 m / 6 s"这样一条有据可查的记录，而不是什么都没有。
        if (active && calibrated && track.size == 1 && nowT() >= 2.0) record(nowT(), force = true)
        active = false
        sm.unregisterListener(this)
        runCatching { lm.removeUpdates(this) }
        runCatching { lm.unregisterGnssStatusCallback(gnssCb) }
        detachVision()
        vioRequested = false
        vioKind = VioKind.OFF
        // 标定被打断（用户按了采集条的"结束"而不是"结束标定"）时要把目标清掉，
        // 否则算法页会永远停在"标定中"，步数一直往上跳。
        val abortedCalib = calibTarget > 0.0
        calibTarget = 0.0
        noteKind = when {
            abortedCalib -> NoteKind.CALIB_FAILED
            auto -> NoteKind.AUTO_STOPPED
            else -> NoteKind.STOPPED
        }
        emit(force = true)
    }

    private fun nowT(): Double = if (t0 > 0.0) SystemClock.elapsedRealtimeNanos() / 1e9 - t0 else 0.0

    private fun emit(force: Boolean = false) {
        if (active && calibrated) record(nowT())
        onState?.invoke(current())
    }

    /** 当前状态快照：界面首次加载、语言切换后重绘都用它 */
    fun current(): LiveState {
        return LiveState(
            running = active,
            calibrated = calibrated,
            imuHz = if (rateT > 0.0) imuCount.toDouble() / rateT else 0.0,
            gnssFixes = gnssFixes,
            gnssOn = canGnss(),
            x = pdrX - trackBaseX, y = pdrY - trackBaseY,
            z = zSm, zKind = zKind,
            track = track.toList(),
            wave = waveOrdered(),
            yawDeg = Math.toDegrees(ekf.yaw),
            speed = ekf.v.hNorm(),
            steps = steps,
            stepLen = pdr.lastLength,
            cadence = if (pdr.lastPeriod > 0.0) 1.0 / pdr.lastPeriod else 0.0,
            travelled = travelled,
            vioKind = vioKind,
            vioDetail = vioDetail,
            vioDist = vioDist,
            vioUpdates = vioUpdates,
            vioHz = if (vioSpan > 0.0) vioSamples.toDouble() / vioSpan else 0.0,
            noteKind = noteKind,
            gyroBias = gyroBias,
            calibTarget = calibTarget,
            gnssAcc = gnssAcc,
            gnssSats = gnssSats,
            fixedStep = fixedStep,
            runSec = if (active && t0 > 0.0) nowT() else 0.0
        )
    }

    private fun waveOrdered(): List<Float> {
        val out = ArrayList<Float>(wave.size)
        var i = waveHead
        repeat(wave.size) {
            out.add(wave[i])
            i = (i + 1) % wave.size
        }
        return out
    }

    fun visionSummary(): VioKind = vioKind

    fun isRunning(): Boolean = active

    /** 清空轨迹：以当前位置为新原点重新计数，运行中也能直接重来 */
    fun clearTrack() {
        track.clear()
        trackBaseX = ekf.p.x
        trackBaseY = ekf.p.y
        pdrX = ekf.p.x
        pdrY = ekf.p.y
        zSm = 0.0
        zAlt0 = Double.NaN
        travelled = 0.0
        // pdr.stepCount 是累计值，清空后要减去当前值，否则"0 m 却 8 步"
        stepBase = pdr.stepCount
        steps = 0
        noteKind = NoteKind.CLEARED
        emit(force = true)
    }

    /**
     * 轨迹落点：位移超过 0.35 m 落一点；长时间停留（≥1 s）也要求真走过 0.15 m，
     * 既保证曲线形状（转弯处天然变密），又不会把静止抖动画成来回折线。
     */
    private fun record(t: Double, force: Boolean = false) {
        val x = pdrX - trackBaseX
        val y = pdrY - trackBaseY
        val last = track.lastOrNull()
        val d = if (last == null) Double.MAX_VALUE else hypot(x - last.x, y - last.y)
        // 静止抖动不应进折线：时间兜底也要走过 0.15 m 才算一次真实移动
        if (force || last == null || d >= 0.35 || (t - last.t >= 1.0 && d >= 0.15)) {
            // 长测时按二分抽稀，保住形状又不让 10 Hz 重组被上万点拖慢
            if (track.size >= MAX_POINTS) {
                val kept = ArrayList<TrackPt>(track.size / 2 + 1)
                for (i in track.indices step 2) kept.add(track[i])
                track.clear()
                track.addAll(kept)
            }
            track.add(TrackPt(t, x, y, zSm, ekf.v.hNorm()))
        }
    }

    /** 气压计：绝对高度按国际标准大气换算，再对首个样本取相对值。 */
    private fun onPressure(hPa: Double) {
        if (hPa <= 0.0) return
        val alt = 44330.0 * (1.0 - Math.pow(hPa / 1013.25, 0.1903))
        if (zAlt0.isNaN()) {
            zAlt0 = alt
            zSm = 0.0
            return
        }
        val dz = alt - zAlt0
        zSm += 0.22 * (dz - zSm)
        if (abs(zSm) < 0.03) zSm = 0.0
    }

    override fun onSensorChanged(e: SensorEvent) {
        val now = e.timestamp / 1e9
        if (t0 == 0.0) t0 = now
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                lastAcc = Vec3(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
                if (!calibrated) {
                    if (calibStartT == 0.0) calibStartT = now
                    val accN = lastAcc.norm()
                    // 部分设备（含模拟器）不上报重力大小，accN 会接近 0：此时不能拿
                    // "≈9.81" 判静止，只能退回纯陀螺判据，并把确认窗口拉长一倍。
                    val gravityKnown = accN > 4.0
                    val still = lastGyro.norm() < 0.15 &&
                        (!gravityKnown || abs(accN - 9.81) < 0.55)
                    val need = if (gravityKnown) 40 else 80
                    if (still) {
                        accSum = accSum + lastAcc
                        gyroSum = gyroSum + lastGyro
                        calibN++
                    } else if (calibN > 0) {
                        accSum = Vec3.ZERO
                        gyroSum = Vec3.ZERO
                        calibN = 0
                    }
                    if (calibN >= need) finishCalibration()
                    else if (now - calibStartT > 3.0) finishCalibration(force = true)
                    return
                }
            }
            Sensor.TYPE_GYROSCOPE -> {
                lastGyro = Vec3(e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
                return
            }
            Sensor.TYPE_PRESSURE -> {
                onPressure(e.values[0].toDouble())
                return
            }
        }
        if (!calibrated) return
        if (lastT == 0.0) {
            lastT = now
            return
        }
        val dt = (now - lastT).coerceIn(0.0, 0.05)
        if (dt <= 0.0) return
        lastT = now
        val t = now - t0

        ekf.predict(lastGyro, lastAcc, dt)

        val accNorm = lastAcc.norm()
        val gyroNorm = lastGyro.norm()
        wave[waveHead] = accNorm.toFloat()
        waveHead = (waveHead + 1) % wave.size
        if (staticDet.update(t, accNorm, gyroNorm)) {
            ekf.staticUpdate(lastAcc, 0.03, 0.5)
        }

        val ev = pdr.onSample(t, accNorm)
        if (ev != null) {
            steps = pdr.stepCount - stepBase
            lastStepT = t
            // ① 位置由步长直接推进（PDR 航位推算）：一步就是一步的距离，
            //    不再让速度积分去"猜"——低端 IMU 在两步之间积分出来的位移没有意义。
            val c = kotlin.math.cos(ekf.yaw)
            val s = kotlin.math.sin(ekf.yaw)
            pdrX += c * ev.length
            pdrY += s * ev.length
            // 滤波器位置跟随 PDR，保持内部一致（GNSS 只用来定绝对原点与速度，不逐帧拽位置）
            ekf.p = Vec3(pdrX, pdrY, ekf.p.z)

            // ② 速度仍按步频更新，保证显示与短时平滑（不参与位移累加）
            val sigma = maxOf(0.15 * ev.speed, 0.18)
            val absVel = gnssPos != null
            val sPerp = if (absVel) maxOf(0.22 * ev.speed, 0.30) else maxOf(0.30 * ev.speed, 0.30)
            ekf.updateStepVector(ev.speed, ekf.yaw, sigma, sPerp, blockYaw = !absVel)

            travelled += ev.length

            // 步行不可能超过 2 m/s（步长上限 0.85 m + 周期下限 0.42 s 已保证此项，这里再兜一层）
            val vh = ekf.v.hNorm()
            if (vh > 2.0) {
                val k = 2.0 / vh
                ekf.v = Vec3(ekf.v.x * k, ekf.v.y * k, ekf.v.z)
            }
        } else {
            // 没有新步 = 人不在走。若不把速度拉回 0，滤波器会带着最后一步的
            // 1 m/s 一直积分下去：实际只走了 1.5 m，几十秒后能积出七八米的假位移。
            if (lastStepT.isNaN()) {
                // 按下"开始采集"后人还站着：先压住零速，别让重力泄漏自由积分
                if (t < 2.0) ekf.updateSpeed(0.0, 0.30)
            } else if (t - lastStepT > 1.0 && ekf.v.hNorm() > 0.05) {
                ekf.updateSpeed(0.0, 0.25)
            }
        }

        imuCount++
        rateT += dt
        if (t - lastEmit >= 0.1) {
            lastEmit = t
            emit()
        }
    }

    private fun finishCalibration(force: Boolean = false) {
        calibWeak = calibN < 5
        val n = calibN.coerceAtLeast(1)
        val g = if (calibN > 0) gyroSum / n.toDouble() else Vec3.ZERO
        val a = if (calibN > 0) accSum / n.toDouble() else lastAcc
        val norm = a.norm().coerceAtLeast(1e-6)
        val roll = atan2(a.y, a.z)
        val pitch = -asin((a.x / norm).coerceIn(-1.0, 1.0))
        ekf.q = Quat.fromYawPitchRoll(0.0, pitch, roll).normalized()
        ekf.initializeStatic(g)
        calibrated = true
        gyroBias = g.norm()
        noteKind = if (calibWeak) NoteKind.CALIBRATED_WEAK else NoteKind.CALIBRATED
        emit(force = true)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onLocationChanged(location: Location) {
        if (!calibrated) return
        if (!location.latitude.isFinite() || !location.longitude.isFinite()) return
        val east = location.longitude * 111320.0 * cos(Math.toRadians(location.latitude))
        val north = location.latitude * 110540.0
        val raw = Vec3(east, north, 0.0)
        // 首个定位只用来定原点，**不动**滤波器位置：位置始终是相对起点的 PDR 坐标，
        // 早先这里把 ekf.p 归零，会让"清空轨迹"后再次来定位时位置跳一下。
        if (origin == null) origin = raw
        gnssPos = raw - (origin ?: raw)
        gnssFixes++
        if (location.hasAccuracy() && location.accuracy.isFinite()) {
            gnssAcc = location.accuracy.toDouble()
        }
        val extrasSats = location.extras?.getInt("satellites", 0) ?: 0
        if (extrasSats > 0) gnssSats = extrasSats
        if (!hasPressure && location.hasAltitude()) {
            val alt = location.altitude
            if (zAlt0.isNaN()) zAlt0 = alt else {
                zKind = ZKind.GNSS
                val dz = (alt - zAlt0).coerceIn(-30.0, 30.0)
                zSm += 0.12 * (dz - zSm)
            }
        }
        // 注意：这里刻意**不**把 GNSS 的绝对位置灌进滤波器位置。
        // 民用 GNSS 的 3–5 m 绝对误差，对本应用要测的 1.5–10 m 位移是灾难：
        // 每来一帧就拽一次位置，站着不动也会"走"出好几米。GNSS 只用于
        // ①定原点 ②测速（多普勒速度比位置精度高一个量级）③高程兜底。
        // 只信"干净"的定位：精度差于 25 m（楼内/树下/刚冷启）或多普勒速度超过 3 m/s
        // （明显不是步行，多半是定位跳变）时，仍旧计入定位数与精度显示，但不拿它去拽速度。
        val gpsTrust = (!location.hasAccuracy() || location.accuracy <= 25f) &&
            (!location.hasSpeed() || location.speed <= 3.0f)
        if (gpsTrust && location.hasSpeed() && location.speed.isFinite() && location.speed > 0.4 &&
            location.bearing.isFinite()
        ) {
            val course = Math.toRadians(location.bearing.toDouble())
            ekf.updateVelocity(location.speed * sin(course), location.speed * cos(course), 0.35)
        }
        emit()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    @Deprecated("Deprecated in Java")
    override fun onProviderEnabled(provider: String) {}

    @Deprecated("Deprecated in Java")
    override fun onProviderDisabled(provider: String) {
        noteKind = NoteKind.GNSS_OFF
    }

    /** 传感器自检：语言无关的 key + 是否可用 + 纯数值 */
    fun health(): List<Health> {
        val imu = imuCount > 0 && rateT > 0.0
        return listOf(
            Health("accel", hasAccel(), if (imu) fmt(imuCount.toDouble() / rateT, 0) + " Hz" else ""),
            Health("gyro", hasGyro(), if (calibrated) fmt(gyroBias, 4) + " rad/s" else ""),
            Health("baro", hasPressure, ""),
            Health("gnss", canGnss(), if (gnssFixes > 0) gnssFixes.toString() else ""),
            Health("camera", canCamera(), ""),
            Health("vision", vioKind == VioKind.TRACKING, "")
        )
    }

    /** 本次采集的摘要，用于"最近采集"历史 */
    fun runRecord(): RunRecord? {
        // 一步都没走的采集也算一次会话（例如只验证 GNSS/视觉链路），
        // 但完全没动过（<0.5 m 且 <3 s）的不进历史，免得列表被空记录刷满。
        if (track.size < 2) return null
        if (steps <= 0 && travelled < 0.5 && nowT() < 2.0) return null
        val f = track.first()
        val l = track.last()
        val chord = hypot(l.x - f.x, l.y - f.y)
        var zmin = Double.MAX_VALUE
        var zmax = -Double.MAX_VALUE
        for (q in track) {
            if (q.z < zmin) zmin = q.z
            if (q.z > zmax) zmax = q.z
        }
        return RunRecord(
            stamp = System.currentTimeMillis(),
            chord = chord,
            dist = travelled,
            dz = zmax - zmin,
            steps = steps,
            stepLen = pdr.lastLength,
            dur = (nowT() - f.t).coerceAtLeast(0.0)
        )
    }

    /** 导出 CSV：时间 / 东 / 北 / 高 / 水平速度，首几行是本次采集的元信息 */
    fun csv(): String {
        val sb = StringBuilder()
        sb.append("# TRIDENT free-path track export\n")
        sb.append("# version ").append(dev.trident.app.BuildConfig.VERSION_NAME)
            .append("  build ").append(dev.trident.app.BuildConfig.BUILD_STAMP).append('\n')
        sb.append("# device ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append("  api ").append(Build.VERSION.SDK_INT).append('\n')
        sb.append("# steps ").append(steps).append("  step_len_m ").append(fmt(pdr.lastLength, 3))
            .append("  step_mode ").append(if (fixedStep > 0.0) fmt(fixedStep, 3) else "auto")
            .append("  path_m ").append(fmt(travelled, 5)).append('\n')
        sb.append("# imu_hz ").append(fmt(if (rateT > 0.0) imuCount.toDouble() / rateT else 0.0, 1))
            .append("  points ").append(track.size).append('\n')
        sb.append("t_s,east_m,north_m,up_m,speed_mps\n")
        for (q in track) {
            sb.append(fmt(q.t, 3)).append(',')
                .append(fmt(q.x, 4)).append(',')
                .append(fmt(q.y, 4)).append(',')
                .append(fmt(q.z, 3)).append(',')
                .append(fmt(q.v, 3)).append('\n')
        }
        return sb.toString()
    }

    private fun fmt(v: Double, d: Int) = String.format(Locale.US, "%." + d + "f", v)

    companion object {
        /** 单次采集最多保留的轨迹点；超过就二分抽稀，保证 10 Hz 界面重组不卡 */
        private const val MAX_POINTS = 12000

        fun enabledCount(imu: Boolean, gnss: Boolean, vision: Boolean) =
            (if (imu) 1 else 0) + (if (gnss) 1 else 0) + (if (vision) 1 else 0)
    }
}
