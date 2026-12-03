package dev.trident.core.model

import dev.trident.core.math.Vec3

/** IMU 单帧：角速度(rad/s) + 比力(m/s^2)，均在机体系。 */
data class ImuSample(val t: Double, val gyro: Vec3, val acc: Vec3)

/** GNSS 定位帧（ENU，米）。 */
data class GnssFix(
    val t: Double,
    val pos: Vec3,
    val sigmaH: Double,
    val sigmaV: Double,
    val vel: Vec3 = Vec3.ZERO,
    val sigmaVel: Double = 0.3
)

/** 视觉（VIO/ARCore 风格）位姿，输出在以首帧为原点的视觉坐标系内。 */
data class VisionPose(
    val t: Double,
    val pos: Vec3,
    val yaw: Double,
    val sigmaPos: Double,
    val sigmaYaw: Double
)

/** 传感器开关：三者可任意组合，至少开启一个。 */
data class SensorConfig(
    val imu: Boolean = true,
    val gnss: Boolean = true,
    val vision: Boolean = true
) {
    val enabledCount: Int get() = (if (imu) 1 else 0) + (if (gnss) 1 else 0) + (if (vision) 1 else 0)

    val code: String
        get() = buildList {
            if (imu) add("I")
            if (gnss) add("G")
            if (vision) add("V")
        }.joinToString("+")

    val label: String
        get() = buildList {
            if (imu) add("IMU")
            if (gnss) add("GNSS")
            if (vision) add("Vision")
        }.joinToString(" + ")

    fun isUsable(): Boolean = enabledCount >= 1

    companion object {
        val IMU_ONLY = SensorConfig(true, false, false)
        val GNSS_ONLY = SensorConfig(false, true, false)
        val VISION_ONLY = SensorConfig(false, false, true)
        val IMU_GNSS = SensorConfig(true, true, false)
        val IMU_VISION = SensorConfig(true, false, true)
        val GNSS_VISION = SensorConfig(false, true, true)
        val ALL = SensorConfig(true, true, true)

        val ALL_CONFIGS: List<SensorConfig> = listOf(
            IMU_ONLY, GNSS_ONLY, VISION_ONLY, IMU_GNSS, IMU_VISION, GNSS_VISION, ALL
        )
    }
}

/**
 * 器件等级。默认为消费级手机器件（Bosch BMI270 / ST LSM6DSO 量级）。
 * 数值含义见 core 文档：白噪声按 100 Hz 采样换算，零偏随机游走单位为 1/sqrt(s)。
 */
data class ImuSpec(
    val name: String,
    val accNoise: Double,      // m/s^2 @100Hz 白噪声
    val gyroNoise: Double,     // rad/s @100Hz 白噪声
    val accBiasInit: Double,   // m/s^2 初始零偏 1σ
    val gyroBiasInit: Double,  // rad/s 初始零偏 1σ
    val accBiasRw: Double,     // m/s^2/sqrt(s)
    val gyroBiasRw: Double,    // rad/s/sqrt(s)
    val accScaleErr: Double,   // 标度因数误差 (比例)
    val gyroScaleErr: Double,
    val accAxisMisalign: Double,
    val gyroAxisMisalign: Double
) {
    companion object {
        val CONSUMER = ImuSpec(
            name = "消费级手机 MEMS",
            accNoise = 0.0022, gyroNoise = 0.0009,
            accBiasInit = 0.045, gyroBiasInit = 0.0035,
            accBiasRw = 0.0006, gyroBiasRw = 0.00006,
            accScaleErr = 0.003, gyroScaleErr = 0.002,
            accAxisMisalign = 0.002, gyroAxisMisalign = 0.002
        )

        val INDUSTRIAL = ImuSpec(
            name = "工业级 MEMS",
            accNoise = 0.0012, gyroNoise = 0.0004,
            accBiasInit = 0.02, gyroBiasInit = 0.0015,
            accBiasRw = 0.0002, gyroBiasRw = 0.00002,
            accScaleErr = 0.0015, gyroScaleErr = 0.001,
            accAxisMisalign = 0.001, gyroAxisMisalign = 0.001
        )

        val TACTICAL = ImuSpec(
            name = "战术级 MEMS",
            accNoise = 0.0006, gyroNoise = 0.00015,
            accBiasInit = 0.008, gyroBiasInit = 0.0005,
            accBiasRw = 0.00008, gyroBiasRw = 0.000008,
            accScaleErr = 0.0008, gyroScaleErr = 0.0005,
            accAxisMisalign = 0.0005, gyroAxisMisalign = 0.0005
        )

        val ALL = listOf(CONSUMER, INDUSTRIAL, TACTICAL)
    }
}

/** 手机 GNSS 接收机（单频 L1，开阔天空）。 */
data class GnssSpec(
    val name: String = "手机 GNSS",
    val rateHz: Double = 1.0,
    val sigmaH: Double = 2.4,      // 水平 1σ (m)
    val sigmaV: Double = 4.5,
    val biasInit: Double = 1.2,    // 每次试验的常值偏差 1σ
    val biasRw: Double = 0.06,     // m/sqrt(s)
    val sigmaVel: Double = 0.25
) {
    companion object {
        val OPEN_SKY = GnssSpec()
        val URBAN = GnssSpec(name = "手机 GNSS（城市遮挡）", sigmaH = 6.5, sigmaV = 12.0, biasInit = 3.0)
        val ALL = listOf(OPEN_SKY, URBAN)
    }
}

/** 视觉惯性里程计（ARCore / VINS 类）漂移模型。 */
data class VisionSpec(
    val name: String = "VIO (ARCore 级)",
    val rateHz: Double = 10.0,
    val posNoise: Double = 0.008,
    /** 位置随机游走：σ = k * sqrt(行走距离)，k 单位 m/sqrt(m) → 1.2% @100m */
    val driftK: Double = 0.12,
    /** 航向随机游走：σ(deg) = kDeg * sqrt(s/10m) */
    val yawDriftK: Double = 0.55,
    /** 视觉坐标系与融合坐标系初始对齐误差 */
    val initPosErr: Double = 0.10,
    val initYawErrDeg: Double = 0.25,
    /** 尺度漂移（相对） */
    val scaleErr: Double = 0.01
) {
    companion object {
        val DEFAULT = VisionSpec()
        val WEAK = VisionSpec(name = "低纹理场景 VIO", driftK = 0.22, yawDriftK = 1.0, posNoise = 0.02)
        val ALL = listOf(DEFAULT, WEAK)
    }
}
