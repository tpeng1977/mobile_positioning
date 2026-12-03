package dev.trident.app.data

import android.content.Context
import android.os.Build
import com.google.ar.core.ArCoreApk

/** 支持的机型清单：只对 Google Pixel 3 及以上做精度标定 */
data class PixelModel(
    val code: String,
    val name: String,
    val year: Int,
    /** Pixel 4 起为 L1+L5 双频，多普勒速度比单频稳 */
    val dualGnss: Boolean
)

enum class SupportLevel {
    /** 官方支持范围：Pixel 3+ */
    SUPPORTED,

    /** 模拟器/开发机：能跑，但精度不作数 */
    DEVELOPMENT,

    /** 其他机型：可以安装，但不在标定范围 */
    UNSUPPORTED
}

enum class ArStatus {
    INSTALLED,
    NEEDS_SERVICE,
    NOT_CAPABLE,
    UNKNOWN
}

data class DeviceInfo(
    val maker: String,
    val model: String,
    val code: String,
    val sdk: Int,
    val pixel: PixelModel?,
    val level: SupportLevel
) {
    val displayName: String get() = pixel?.name ?: model
    val dualGnss: Boolean? get() = pixel?.dualGnss ?: if (level == SupportLevel.SUPPORTED) sdk >= 29 else null
}

object DeviceSupport {

    /**
     * 代号 → 机型。Pixel 3 (2018) 是支持范围的下界：它之后的机型全部通过 ARCore 认证，
     * 也都带气压计，因此"三源 + 高程"在这条线上是标配，不需要在真机上做能力降级。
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

    fun detect(): DeviceInfo {
        val maker = Build.MANUFACTURER ?: ""
        val model = Build.MODEL ?: ""
        val code = (Build.DEVICE ?: "").lowercase()
        val sdk = Build.VERSION.SDK_INT
        val pixel = table.firstOrNull { it.code == code }

        val level = when {
            pixel != null -> SupportLevel.SUPPORTED
            // 比较新的 Pixel（代号还没进表）按品牌 + 命名 + API 判断，避免新机被误判成不支持
            maker.equals("Google", true) && model.startsWith("Pixel", true) && sdk >= 28 ->
                SupportLevel.SUPPORTED
            isEmulator() -> SupportLevel.DEVELOPMENT
            else -> SupportLevel.UNSUPPORTED
        }
        return DeviceInfo(maker, model, code, sdk, pixel, level)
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
