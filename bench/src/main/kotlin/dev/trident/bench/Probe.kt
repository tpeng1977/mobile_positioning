package dev.trident.bench

import dev.trident.core.est.FusionRunner
import dev.trident.core.model.GnssSpec
import dev.trident.core.model.ImuSpec
import dev.trident.core.model.SensorConfig
import dev.trident.core.model.VisionSpec
import dev.trident.core.sim.Scenario
import dev.trident.core.sim.SensorSimulator
import dev.trident.core.sim.TrajectoryGenerator

private fun f2(v: Double) = String.format("%.2f", v)

fun main() {
    for (scen in Scenario.ALL) {
        println("== " + scen.name)
        val seeds = (0 until 12).map { 1000L + it * 31 + scen.ordinal * 100003 }
        val configs = listOf(
            SensorConfig.IMU_ONLY, SensorConfig.GNSS_ONLY, SensorConfig.VISION_ONLY,
            SensorConfig.IMU_GNSS, SensorConfig.IMU_VISION, SensorConfig.GNSS_VISION, SensorConfig.ALL
        )
        println("seed      " + configs.joinToString(" ") { it.code.padEnd(14) })
        for (s in seeds) {
            val cells = configs.map { c ->
                val ds = SensorSimulator(
                    TrajectoryGenerator(scen, s), ImuSpec.CONSUMER, GnssSpec.OPEN_SKY, VisionSpec.DEFAULT, s
                ).generate(c)
                val r = FusionRunner(ds, ImuSpec.CONSUMER, true, true, s).run()
                val m = r.metrics
                (f2(m.loopErrorRaw) + "/" + f2(m.ateRmse) + "/" + String.format("%.0f", m.finalYawErrDeg)).padEnd(14)
            }
            println("$s  " + cells.joinToString(" "))
        }
    }
}
