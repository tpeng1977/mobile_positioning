package dev.trident.bench

import dev.trident.core.est.FusionRunner
import dev.trident.core.math.Vec3
import dev.trident.core.model.GnssSpec
import dev.trident.core.model.ImuSpec
import dev.trident.core.model.SensorConfig
import dev.trident.core.model.VisionSpec
import dev.trident.core.sim.Scenario
import dev.trident.core.sim.SensorSimulator
import dev.trident.core.sim.TrajectoryGenerator
import kotlin.math.sqrt

data class Trial(
    val loopError: Double,
    val loopErrorOptimized: Double,
    val ate: Double,
    val yawErr: Double
)

data class ConfigStats(
    val config: SensorConfig,
    val scenario: Scenario,
    val trials: List<Trial>
) {
    private fun List<Double>.sortedStats(): Triple<Double, Double, Double> {
        if (isEmpty()) return Triple(0.0, 0.0, 0.0)
        val s = sorted()
        val median = s[s.size / 2]
        val p95 = s[((s.size - 1) * 0.95).toInt().coerceIn(0, s.size - 1)]
        return Triple(median, p95, s.last())
    }

    val median: Double get() = trials.map { it.loopError }.sortedStats().first
    val p95: Double get() = trials.map { it.loopError }.sortedStats().second
    val max: Double get() = trials.map { it.loopError }.sortedStats().third
    val mean: Double get() = trials.map { it.loopError }.average()
    val rms: Double get() = sqrt(trials.map { it.loopError * it.loopError }.average())
    val ateMedian: Double get() = trials.map { it.ate }.sortedStats().first
    val optMedian: Double get() = trials.map { it.loopErrorOptimized }.sortedStats().first
    val yawMedian: Double get() = trials.map { it.yawErr }.sortedStats().first
}

object Benchmark {

    fun run(
        scenario: Scenario,
        configs: List<SensorConfig> = SensorConfig.ALL_CONFIGS,
        trials: Int = 24,
        imuSpec: ImuSpec = ImuSpec.CONSUMER,
        gnssSpec: GnssSpec = GnssSpec.OPEN_SKY,
        visionSpec: VisionSpec = VisionSpec.DEFAULT,
        baseSeed: Long = 1000L,
        onProgress: (String) -> Unit = {}
    ): List<ConfigStats> {
        val out = ArrayList<ConfigStats>()
        val seeds = (0 until trials).map { k -> baseSeed + k * 31L + scenario.ordinal * 100003L }
        val trajs = seeds.map { TrajectoryGenerator(scenario, it) }
        for ((ci, config) in configs.withIndex()) {
            val results = ArrayList<Trial>(trials)
            val t0 = System.currentTimeMillis()
            for (k in 0 until trials) {
                val seed = seeds[k]
                val sim = SensorSimulator(trajs[k], imuSpec, gnssSpec, visionSpec, seed)
                val ds = sim.generate(config)
                val res = FusionRunner(ds, imuSpec, applyPdr = true, useLoopClosure = true, seed = seed).run()
                results.add(
                    Trial(res.metrics.loopErrorRaw, res.metrics.loopErrorOptimized, res.metrics.ateRmse, res.metrics.finalYawErrDeg)
                )
                onProgress("  ${config.code} trial ${k + 1}/$trials → ${"%.2f".format(res.metrics.loopErrorRaw)} m")
            }
            val ms = (System.currentTimeMillis() - t0)
            out.add(ConfigStats(config, scenario, results))
            onProgress("  ${config.code} 用时 ${ms} ms")
        }
        return out
    }

    /** 取一次代表性运行，用于报告/应用里的轨迹对比图。 */
    fun sampleRun(
        scenario: Scenario,
        config: SensorConfig,
        seed: Long,
        imuSpec: ImuSpec = ImuSpec.CONSUMER,
        gnssSpec: GnssSpec = GnssSpec.OPEN_SKY,
        visionSpec: VisionSpec = VisionSpec.DEFAULT
    ): RunSample {
        val traj = TrajectoryGenerator(scenario, seed)
        val sim = SensorSimulator(traj, imuSpec, gnssSpec, visionSpec, seed)
        val ds = sim.generate(config)
        val res = FusionRunner(ds, imuSpec, applyPdr = true, useLoopClosure = true, seed = seed).run()
        val truth = decimate(res.truth.map { Vec3(it.p.x, it.p.y, 0.0) }, 4)
        val est = res.estimates.map { it.p }
        return RunSample(config.code, truth, est, res.optimizedPath, res.metrics.loopErrorRaw, res.metrics.ateRmse, res.metrics.finalYawErrDeg)
    }

    private fun decimate(list: List<Vec3>, step: Int): List<Vec3> {
        val out = ArrayList<Vec3>(list.size / step + 1)
        var i = 0
        while (i < list.size) {
            out.add(list[i])
            i += step
        }
        if (out.last() != list.last()) out.add(list.last())
        return out
    }
}

data class RunSample(
    val code: String,
    val truth: List<Vec3>,
    val est: List<Vec3>,
    val optimized: List<Vec3>,
    val loopError: Double,
    val ate: Double,
    val yawErr: Double
)
