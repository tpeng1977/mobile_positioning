package dev.trident.core.support

/**
 * 设备能力等级。
 *
 * 判断口径只有一条：**没有 ARCore 不等于"不支持本机"**。
 * 中国境内的普通安卓机没有 Google Play 服务，也就拿不到 ARCore；
 * 它们靠 IMU + GNSS 照样能量 1.5–10 m 的位移与折返，只是少了视觉这一路观测。
 * 所以"能不能用"由加速度计和陀螺仪决定，"好不好用"才由 ARCore 与标定决定。
 */
enum class SupportLevel {
    /** 官方标定范围：Pixel 3+，三源 + 气压计，误差带按标定值给 */
    SUPPORTED,

    /** 非 Pixel 但 ARCore 可用：三源，步长未在该机型上标定 */
    AR_READY,

    /** 无 ARCore 的普通安卓机：IMU + GNSS 两源，国内主流情况 */
    IMU_ONLY,

    /** 连陀螺仪都没有：只能记里程，方向不可用 */
    LIMITED,

    /** 模拟器 / 开发机：能跑，精度结论不作数 */
    DEVELOPMENT
}

object SupportPolicy {

    /**
     * 五档等级的唯一判定入口（纯函数，便于在 JVM 上把每种机型组合都测一遍）。
     *
     * 优先级是刻意的：先看"到底能不能测方向"，再看是不是开发机，
     * 再看是否在标定清单里，最后才看 ARCore——**缺 ARCore 排在最后**，
     * 这样一台没有 Play 服务的国产机不会被判成"不能用"。
     *
     * @param pixel 是否在 Pixel 标定清单内（含可识别的新 Pixel）
     * @param arReady ARCore 是否真的可用（"已就绪"那一档，不是"能装"）
     * @param dev 是否模拟器 / 开发机
     * @param canTrackDirection 加速度计与陀螺仪是否都在
     */
    fun level(
        pixel: Boolean,
        arReady: Boolean,
        dev: Boolean,
        canTrackDirection: Boolean
    ): SupportLevel = when {
        !canTrackDirection -> SupportLevel.LIMITED
        dev -> SupportLevel.DEVELOPMENT
        pixel -> SupportLevel.SUPPORTED
        arReady -> SupportLevel.AR_READY
        else -> SupportLevel.IMU_ONLY
    }
}
