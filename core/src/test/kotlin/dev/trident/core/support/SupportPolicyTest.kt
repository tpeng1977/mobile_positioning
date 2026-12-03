package dev.trident.core.support

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * 支持等级判定测试。
 *
 * 这里守的是对外承诺：**没有 ARCore 的国产机只是"两源"，不是"不支持"**。
 * 一旦有人把 ARCore 的判断提到前面，`noGoogleServicesPhoneIsUsable` 会先红。
 */
class SupportPolicyTest {

    private fun level(
        pixel: Boolean = false,
        arReady: Boolean = false,
        dev: Boolean = false,
        canTrackDirection: Boolean = true
    ) = SupportPolicy.level(pixel, arReady, dev, canTrackDirection)

    @Test
    fun pixelWithArIsCalibrated() {
        assertEquals(SupportLevel.SUPPORTED, level(pixel = true, arReady = true))
    }

    @Test
    fun pixelWithoutArServiceIsStillCalibrated() {
        // Pixel 上 Play 服务被停用/ARCore 未装：机型仍是标定过的，不该降级成"两源"
        assertEquals(SupportLevel.SUPPORTED, level(pixel = true, arReady = false))
    }

    @Test
    fun otherPhoneWithArIsThreeSource() {
        assertEquals(SupportLevel.AR_READY, level(arReady = true))
    }

    @Test
    fun noGoogleServicesPhoneIsUsable() {
        // 国内普通机型：无 GMS / 无 ARCore，但有加速度计和陀螺仪 → 两源可跑
        assertEquals(SupportLevel.IMU_ONLY, level(arReady = false))
    }

    @Test
    fun noGyroFallsBackToDistanceOnly() {
        // 连陀螺仪都没有：方向不可用，哪怕它在 Pixel 清单里、ARCore 也在
        assertEquals(
            SupportLevel.LIMITED,
            level(pixel = true, arReady = true, canTrackDirection = false)
        )
    }

    @Test
    fun emulatorIsAlwaysDevNotUnsupported() {
        assertEquals(SupportLevel.DEVELOPMENT, level(dev = true))
        assertEquals(SupportLevel.DEVELOPMENT, level(dev = true, arReady = true))
        // 但模拟器缺陀螺仪时仍按"仅里程"报，别拿它冒充开发机结论
        assertEquals(SupportLevel.LIMITED, level(dev = true, canTrackDirection = false))
    }
}
