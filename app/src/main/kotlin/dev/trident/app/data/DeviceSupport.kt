package dev.trident.app.data

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.Build
import com.google.ar.core.ArCoreApk
import dev.trident.core.support.SupportLevel
import dev.trident.core.support.SupportPolicy

/** 支持的机型清单：只对 Google Pixel 3 及以上做精度标定 */
data class PixelModel(
    val code: String,
    val name: String,
    val year: Int,
    /** Pixel 4 起为 L1+L5 双频，多普勒速度比单频稳 */
    val dualGnss: Boolean
)

// 支持等级的定义与判定规则在 :core 里（纯 Kotlin、可在 JVM 上穷举测试），
// 这里只负责把 Android 侧的传感器家底与 ARCore 状态喂进去。

enum class ArStatus {
    INSTALLED,
    NEEDS_SERVICE,
    NOT_CAPABLE,
    UNKNOWN
}

/** 传感器家底：国内机型差异最大的就是这几项，界面要按实际有的说 */
data class SensorCaps(
    val accel: Boolean,
    val gyro: Boolean,
    val baro: Boolean,
    val mag: Boolean
) {
    /** 没有陀螺仪就没有航向积分，PDR 只能算里程不能算方向 */
    val canTrackDirection: Boolean get() = accel && gyro
}

data class DeviceInfo(
    val maker: String,
    val model: String,
    val code: String,
    val sdk: Int,
    val pixel: PixelModel?,
    val level: SupportLevel,
    val caps: SensorCaps = SensorCaps(true, false, false, false)
) {
    val displayName: String get() = pixel?.name ?: model
    val dualGnss: Boolean? get() = pixel?.dualGnss ?: if (level == SupportLevel.SUPPORTED) sdk >= 29 else null
}

object DeviceSupport {

    /**
     * 代号 → 机型。Pixel 3 (2018) 是标定范围的下界，不是"能不能用"的下界：
     * 其他机器照样跑，只是误差带按两源给，见 [SupportLevel]。
     */
    private val table = listOf(
        PixelModel("blueline", "Pixel 3", 2018, false),
        PixelModel("crosshatch", "Pixel 3 XL", 2018, false),
        PixelModel("sargo", "Pixel 3a", 2019, false),
        PixelModel("bonito", "Pixel 3a XL", 2019, false),
        PixelModel("flame", "Pixel 4", 2019, true),
        PixelModel("coral", "Pixel 4 XL", 2019, true),
        PixelModel("sunfish", "Pixel 4a", 2020, true),
        PixelModel("bramble", "Pixel 4a (5G)", 2020, true),
        PixelModel("redfin", "Pixel 5", 2020, true),
        PixelModel("barbet", "Pixel 5a", 2021, true),
        PixelModel("oriole", "Pixel 6", 2021, true),
        PixelModel("raven", "Pixel 6 Pro", 2021, true),
        PixelModel("bluejay", "Pixel 6a", 2022, true),
        PixelModel("panther", "Pixel 7", 2022, true),
        PixelModel("cheetah", "Pixel 7 Pro", 2022, true),
        PixelModel("lynx", "Pixel 7a", 2023, true),
        PixelModel("felix", "Pixel Fold", 2023, true),
        PixelModel("shiba", "Pixel 8", 2023, true),
        PixelModel("husky", "Pixel 8 Pro", 2023, true),
        PixelModel("akita", "Pixel 8a", 2024, true),
        PixelModel("tokay", "Pixel 9", 2024, true),
        PixelModel("caiman", "Pixel 9 Pro", 2024, true),
        PixelModel("komodo", "Pixel 9 Pro XL", 2024, true),
        PixelModel("comet", "Pixel 9 Pro Fold", 2024, true)
    )

    private fun isEmulator(): Boolean =
        Build.FINGERPRINT.startsWith("generic") ||
            Build.FINGERPRINT.startsWith("unknown") ||
            Build.MODEL.contains("Emulator", true) ||
            Build.MODEL.contains("Android SDK built for", true) ||
            Build.HARDWARE.contains("goldfish") ||
            Build.HARDWARE.contains("ranchu") ||
            Build.PRODUCT.contains("sdk_gphone", true)

    /** 型号与传感器家底：不碰 ARCore（那条要跨进程查包，会阻塞），留给 [levelFor] */
    fun detect(ctx: Context): DeviceInfo {
        val maker = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: ""
        val code = (Build.DEVICE ?: "").lowercase()
        val sdk = Build.VERSION.SDK_INT
        val pixel = table.firstOrNull { it.code == code }
        val caps = sensorCaps(ctx)
        val base = when {
            pixel != null -> SupportLevel.SUPPORTED
            // 比较新的 Pixel（代号还没进表）按品牌 + 命名 + API 判断，避免新机被误判成不支持
            maker.equals("Google", true) && model.startsWith("Pixel", true) && sdk >= 28 ->
                SupportLevel.SUPPORTED
            isEmulator() -> SupportLevel.DEVELOPMENT
            else -> SupportLevel.IMU_ONLY
        }
        return DeviceInfo(
            maker, model, code, sdk, pixel,
            level = if (caps.canTrackDirection) base else SupportLevel.LIMITED,
            caps = caps
        )
    }

    /**
     * 用 ARCore 的真实可用性把等级收一档。
     * 拿不到 AR 服务时不要判"不支持本机"——对国内的普通手机，无 ARCore 是常态，
     * 它只是少一条通道，不是不能用。规则本体在 [SupportPolicy]。
     */
    fun levelFor(device: DeviceInfo, ar: ArStatus): SupportLevel = SupportPolicy.level(
        pixel = device.level == SupportLevel.SUPPORTED,
        arReady = ar == ArStatus.INSTALLED,
        dev = device.level == SupportLevel.DEVELOPMENT,
        canTrackDirection = device.caps.canTrackDirection
    )

    private fun sensorCaps(ctx: Context): SensorCaps {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            ?: return SensorCaps(false, false, false, false)
        return SensorCaps(
            accel = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
            gyro = sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null,
            baro = sm.getDefaultSensor(Sensor.TYPE_PRESSURE) != null,
            mag = sm.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null
        )
    }

    /** ARCore 服务的真实可用性：Pixel 上通常是"已装"，缺的是 Play 服务被停用或版本太旧 */
    fun arStatus(ctx: Context): ArStatus = runCatching {
        when (ArCoreApk.getInstance().checkAvailability(ctx)) {
            ArCoreApk.Availability.SUPPORTED_INSTALLED -> ArStatus.INSTALLED
            ArCoreApk.Availability.SUPPORTED_NOT_INSTALLED,
            ArCoreApk.Availability.SUPPORTED_APK_TOO_OLD -> ArStatus.NEEDS_SERVICE
            ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE -> ArStatus.NOT_CAPABLE
            else -> ArStatus.UNKNOWN
        }
    }.getOrDefault(ArStatus.UNKNOWN)
}
