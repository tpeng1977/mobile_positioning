package dev.trident.app.live

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import dev.trident.core.math.Quat
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * 一个窗口（约 0.1 s）内累积的视觉运动增量。
 *
 * 全部是"帧不变"量——不依赖 ARCore 世界系与地图系的相对朝向，也不依赖手机安装角：
 *  - [dist] 水平位移标量（米），ARCore 世界 Y 轴即重力反方向，故水平面为 X–Z；
 *  - [dyaw] 绕垂直轴的转角（弧度，右手向上为正），相对旋转与坐标架朝向无关。
 */
data class VioSample(
    val t: Double,
    val dt: Double,
    val dist: Double,
    val dyaw: Double,
    val tracking: Boolean
)

/**
 * ARCore 视觉里程计源：不渲染、不上屏，仅取 6DoF 位姿做运动增量。
 *
 * 因为只取位姿，所以用一个 1×1 的离屏 pbuffer + 外部纹理就能满足 ARCore 的
 * GL 上下文要求，全屏 Compose UI 完全不参与。会话跑在独立 HandlerThread 上。
 */
class ArCoreSource(private val ctx: Context) {

    var onSample: ((VioSample) -> Unit)? = null
    /** 状态回调：code 为语言无关的状态码（供 UI 双语渲染），detail 仅用于异常原因 */
    var onStatus: ((code: String, detail: String) -> Unit)? = null

    private val thread = HandlerThread("arcore-vio").apply { start() }
    private val handler = Handler(thread.looper)

    private var session: Session? = null
    private var eglDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var texId = 0

    private var running = false
    private var failed = false

    private var prevT = -1.0
    private var prevX = 0.0
    private var prevZ = 0.0
    private var prevQ: Quat? = null

    private var winT = 0.0
    private var winD = 0.0
    private var winYaw = 0.0
    private var winStart = 0.0

    private var frames = 0
    private var lostFrames = 0

    /** 供 UI 显示：连续 25 次 update() 里丢了多少帧，用来判断跟踪质量。 */
    var lostRatio = 0.0
        private set

    fun start() {
        if (running || failed) return
        running = true
        handler.post { runCatching { boot() }.onFailure { fail(it) } }
    }

    fun stop() {
        running = false
        handler.post {
            runCatching { session?.pause() }
            runCatching { session?.close() }
            session = null
            releaseEgl()
            emitStatus("off", "")
        }
    }

    fun shutdown() {
        stop()
        thread.quitSafely()
    }

    // ---------------------------------------------------------------- boot

    private fun boot() {
        // 1. 设备/服务可用性
        val status = runCatching { ArCoreApk.getInstance().checkAvailability(ctx) }.getOrNull()
        if (status == null || !status.isSupported) {
            val code = when (status) {
                ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> "no_capability"
                ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED,
                ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD -> "no_gplay"
                ArCoreApk.Availability.UNKNOWN_CHECKING,
                ArCoreApk.Availability.UNKNOWN_TIMED_OUT,
                ArCoreApk.Availability.UNKNOWN_ERROR -> "no_gplay"
                else -> "no_capability"
            }
            failed = true
            running = false
            emitStatus(code, status?.name ?: "CHECK_FAILED")
            return
        }

        // 2. 离屏 GL 上下文（ARCore 需要 current 的 GL 上下文才能绑定相机纹理）
        if (!initEgl()) {
            failed = true
            running = false
            emitStatus("egl", "")
            return
        }

        // 3. 会话
        val s = Session(ctx)
        session = s
        val cfg = Config(s).apply {
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            focusMode = Config.FocusMode.FIXED        // 车载/步行都在 2 m 外，固定焦点比追焦稳
            planeFindingMode = Config.PlaneFindingMode.DISABLED
            cloudAnchorMode = Config.CloudAnchorMode.DISABLED
            depthMode = if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) {
                Config.DepthMode.DISABLED
            } else Config.DepthMode.DISABLED
        }
        s.configure(cfg)

        texId = newExternalTexture()
        s.setCameraTextureName(texId)
        try {
            s.resume()
        } catch (t: Throwable) {
            failed = true
            running = false
            emitStatus("session", t.message ?: t.javaClass.simpleName)
            return
        }

        emitStatus("starting", "")
        prevT = -1.0
        winT = 0.0
        handler.post(frameLoop)
    }

    private var trackAnnounced = false

    private val frameLoop = object : Runnable {
        override fun run() {
            if (!running) return
            try {
                step()
            } catch (t: Throwable) {
                fail(t)
                return
            }
            // 30 Hz 足够跟踪，功耗却是 60 Hz 的一半：连续测 30 分钟差别很明显
            handler.postDelayed(this, 30L)
        }
    }

    private fun step() {
        val s = session ?: return
        val frame = s.update()
        val cam = frame.camera
        frames++
        if (frames % 25 == 0) {
            // 每 25 帧统计一次就要清零，否则 lostFrames 只增不减，
            // 丢帧率会超过 100%，把"跟踪良好"也显示成丢失。
            lostRatio = (lostFrames.toDouble() / 25.0).coerceIn(0.0, 1.0)
            lostFrames = 0
        }

        if (cam.trackingState != TrackingState.TRACKING) {
            lostFrames++
            prevT = -1.0            // 丢跟踪则丢弃窗口，避免把"重定位跳变"当成位移
            winT = 0.0
            return
        }
        if (!trackAnnounced) {
            trackAnnounced = true
            emitStatus("tracking", "")
        }

        val pose = cam.pose
        val tr = pose.translation
        val qr = pose.rotationQuaternion          // [x, y, z, w]
        val q = Quat(qr[3].toDouble(), qr[0].toDouble(), qr[1].toDouble(), qr[2].toDouble()).normalized()
        val t = frame.timestamp / 1e9

        if (prevT < 0.0) {
            prevT = t; prevX = tr[0].toDouble(); prevZ = tr[2].toDouble(); prevQ = q
            winStart = t
            return
        }

        val dt = (t - prevT).coerceAtLeast(1e-4)
        val dx = tr[0].toDouble() - prevX
        val dz = tr[2].toDouble() - prevZ
        prevX = tr[0].toDouble(); prevZ = tr[2].toDouble()

        // 相对旋转绕垂直轴的转角：θ = atan2(2wy, w²−y²)
        val qRel = prevQ!!.conj().mul(q).normalized()
        val dyaw = atan2(2.0 * qRel.w * qRel.y, qRel.w * qRel.w - qRel.y * qRel.y)

        prevT = t
        prevQ = q
        winT += dt
        winD += sqrt(dx * dx + dz * dz)
        winYaw += dyaw

        if (winT >= 0.1) {
            onSample?.invoke(VioSample(t = t, dt = winT, dist = winD, dyaw = winYaw, tracking = true))
            winT = 0.0
            winD = 0.0
            winYaw = 0.0
        }
    }

    private fun fail(t: Throwable) {
        failed = true
        running = false
        emitStatus("error", t.message ?: t.javaClass.simpleName)
        // 失败路径也要把会话与 GL 资源收干净，否则反复开关视觉会累积摄像头/纹理泄漏
        runCatching { session?.pause() }
        runCatching { session?.close() }
        session = null
        releaseEgl()
    }

    private fun emitStatus(code: String, detail: String) = onStatus?.invoke(code, detail)

    // ---------------------------------------------------------------- EGL

    private fun initEgl(): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) return false
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) return false

        val cfgAttr = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        val cfg = arrayOfNulls<android.opengl.EGLConfig>(1)
        val num = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, cfgAttr, 0, cfg, 0, 1, num, 0) || num[0] == 0) return false

        eglContext = EGL14.eglCreateContext(
            eglDisplay, cfg[0], EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0
        )
        if (eglContext == EGL14.EGL_NO_CONTEXT) return false

        eglSurface = EGL14.eglCreatePbufferSurface(
            eglDisplay, cfg[0],
            intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0
        )
        if (eglSurface == EGL14.EGL_NO_SURFACE) return false

        return EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)
    }

    private fun releaseEgl() {
        runCatching {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
            }
        }
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglContext = EGL14.EGL_NO_CONTEXT
        eglSurface = EGL14.EGL_NO_SURFACE
    }

    private fun newExternalTexture(): Int {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, ids[0])
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        return ids[0]
    }
}
