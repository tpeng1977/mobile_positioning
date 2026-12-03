package dev.trident.bench

import dev.trident.core.est.FidMetrics
import dev.trident.core.est.FidRunner
import dev.trident.core.fid.MarkerMap
import dev.trident.core.fid.SequenceMatcher
import dev.trident.core.math.Vec3
import dev.trident.core.model.ImuSpec
import dev.trident.core.sim.Injection
import dev.trident.core.sim.TunnelRoute
import dev.trident.core.sim.TunnelSim
import dev.trident.core.sim.VehicleTruth
import java.io.File

data class FidStats(
    val name: String,
    val code: String,
    val spacing: Double,
    val runs: List<FidMetrics>
) {
    private fun List<Double>.med(): Double = if (isEmpty()) 0.0 else sorted()[size / 2]
    private fun List<Double>.p95(): Double =
        if (isEmpty()) 0.0 else sorted()[((size - 1) * 0.95).toInt().coerceIn(0, size - 1)]

    val medianEnd: Double get() = runs.map { it.endError }.med()
    val p95End: Double get() = runs.map { it.endError }.p95()
    val maxEnd: Double get() = runs.map { it.endError }.maxOrNull() ?: 0.0
    val medianAte: Double get() = runs.map { it.ateRmse }.med()
    val medianAteSteady: Double get() = runs.map { it.ateSteady }.med()
    val maxSteady: Double get() = runs.map { it.maxSteady }.maxOrNull() ?: 0.0
    val medianP95: Double get() = runs.map { it.p95Error }.med()
    val maxErr: Double get() = runs.map { it.maxError }.maxOrNull() ?: 0.0
    val falses: Int get() = runs.sumOf { it.falseAccepts }
    val fixes: Int get() = runs.sumOf { it.fixes }
    val rejects: Int get() = runs.sumOf { it.rejects }
    val dets: Int get() = runs.sumOf { it.detections }
    val timeAbove: Double get() = runs.map { it.timeAbove1m }.med()
    val fixRate: Double get() = if (dets == 0) 0.0 else fixes.toDouble() / dets
}

object FidBenchmark {

    fun trial(
        seed: Long,
        injection: Injection,
        spacing: Double,
        useImu: Boolean,
        useFid: Boolean,
        imuSpec: ImuSpec = ImuSpec.CONSUMER,
        speed: Double = 40.0,
        steadyFrom: Double = 3.0
    ): Pair<FidMetrics, dev.trident.core.est.FidRunResult> {
        val vehicle = VehicleTruth(speed = speed, seed = seed)
        val map = MarkerMap.alongPath(TunnelRoute.path, spacing, 1000, injection.damaged)
        val sim = TunnelSim(vehicle, map, injection, imuSpec = imuSpec, seed = seed)
        val ds = sim.generate(withGnss = true)
        val matcher = if (useFid) SequenceMatcher(map, gateBase = 0.6, gateK = 3.0, reinitStreak = 20) else null
        val res = FidRunner(ds, imuSpec, useImu = useImu, useFid = useFid, steadyFrom = steadyFrom).run(matcher)
        return res.metrics to res
    }

    fun run(
        name: String, code: String, injection: Injection, spacing: Double, trials: Int,
        useImu: Boolean = true, useFid: Boolean = true, baseSeed: Long = 9000L,
        speed: Double = 40.0, steadyFrom: Double = 3.0
    ): FidStats {
        val runs = ArrayList<FidMetrics>(trials)
        for (k in 0 until trials) {
            runs.add(
                trial(baseSeed + k * 17L, injection, spacing, useImu, useFid, speed = speed, steadyFrom = steadyFrom).first
            )
        }
        return FidStats(name, code, spacing, runs)
    }

    fun writeJson(
        modes: List<FidStats>,
        spacingRuns: List<FidStats>,
        baselineImu: FidStats,
        fidOnly: FidStats,
        sampleEvents: List<Triple<Double, Double, Int>>,
        sampleErr: List<Pair<Double, Double>>,
        sampleMarkers: List<Pair<Double, Double>>,
        sampleTruth: List<Pair<Double, Double>>,
        sampleEst: List<Pair<Double, Double>>,
        trials: Int,
        path: String
    ) {
        val sb = StringBuilder()
        sb.append("{\n")
        sb.append("  \"length\": ").append(TunnelRoute.LENGTH).append(",\n")
        sb.append("  \"speed\": 40.0,\n")
        sb.append("  \"trials\": ").append(trials).append(",\n")

        sb.append("  \"modes\": [")
        modes.forEachIndexed { i, s ->
            if (i > 0) sb.append(",")
            sb.append("\n    {\"name\":\"").append(s.name).append("\",\"code\":\"").append(s.code)
                .append("\",\"median\":").append(n(s.medianEnd))
                .append(",\"p95\":").append(n(s.p95End))
                .append(",\"max\":").append(n(s.maxEnd))
                .append(",\"ate\":").append(n(s.medianAte))
                .append(",\"ateSteady\":").append(n(s.medianAteSteady))
                .append(",\"worstSteady\":").append(n(s.maxSteady))
                .append(",\"p95Err\":").append(n(s.medianP95))
                .append(",\"worst\":").append(n(s.maxErr))
                .append(",\"fixRate\":").append(n(s.fixRate))
                .append(",\"falseAccepts\":").append(s.falses)
                .append(",\"fixes\":").append(s.fixes)
                .append(",\"rejects\":").append(s.rejects)
                .append(",\"timeAbove\":").append(n(s.timeAbove))
                .append("}")
        }
        sb.append("\n  ],\n")

        sb.append("  \"spacing\": [")
        spacingRuns.forEachIndexed { i, s ->
            if (i > 0) sb.append(",")
            sb.append("\n    {\"spacing\":").append(n(s.spacing))
                .append(",\"median\":").append(n(s.medianEnd))
                .append(",\"p95\":").append(n(s.p95End))
                .append(",\"max\":").append(n(s.maxEnd))
                .append(",\"ate\":").append(n(s.medianAte))
                .append(",\"ateSteady\":").append(n(s.medianAteSteady))
                .append(",\"worst\":").append(n(s.maxErr))
                .append(",\"fixRate\":").append(n(s.fixRate))
                .append("}")
        }
        sb.append("\n  ],\n")

        fun stats(s: FidStats, key: String) {
            sb.append("  \"").append(key).append("\": {")
            sb.append("\"median\":").append(n(s.medianEnd))
                .append(",\"p95\":").append(n(s.p95End))
                .append(",\"ate\":").append(n(s.medianAte))
                .append(",\"ateSteady\":").append(n(s.medianAteSteady))
                .append(",\"max\":").append(n(s.maxErr))
                .append(",\"fixRate\":").append(n(s.fixRate))
                .append("}")
        }
        stats(baselineImu, "imuOnly")
        sb.append(",\n")
        stats(fidOnly, "fidOnly")
        sb.append(",\n")

        sb.append("  \"sample\": {\n")
        sb.append("    \"markers\": ").append(pairs(sampleMarkers)).append(",\n")
        sb.append("    \"truth\": ").append(pairs(sampleTruth)).append(",\n")
        sb.append("    \"est\": ").append(pairs(sampleEst)).append(",\n")
        sb.append("    \"err\": [")
        sampleErr.forEachIndexed { i, e ->
            if (i > 0) sb.append(",")
            sb.append("[").append(n(e.first)).append(",").append(n(e.second)).append("]")
        }
        sb.append("],\n")
        sb.append("    \"events\": [")
        sampleEvents.forEachIndexed { i, e ->
            if (i > 0) sb.append(",")
            sb.append("[").append(n(e.first)).append(",").append(n(e.second)).append(",").append(e.third).append("]")
        }
        sb.append("]\n  }\n")
        sb.append("}\n")

        val f = File(path)
        f.parentFile?.mkdirs()
        f.writeText(sb.toString())
        println("已写出 ${f.absolutePath} (${f.length() / 1024} KB)")
    }

    private fun pairs(list: List<Pair<Double, Double>>): String {
        val sb = StringBuilder("[")
        list.forEachIndexed { i, p ->
            if (i > 0) sb.append(",")
            sb.append("[").append(n(p.first)).append(",").append(n(p.second)).append("]")
        }
        sb.append("]")
        return sb.toString()
    }

    private fun n(v: Double): String = if (v.isFinite()) "%.3f".format(v) else "0.000"

    fun printTable(title: String, rows: List<FidStats>) {
        println("== $title")
        val header = String.format("%-14s %8s %8s %9s %9s %8s %8s %8s", "模式", "中位(m)", "P95(m)", "ATE全段", "ATE稳态", "最差(m)", "采信率", "误采信")
        println(header)
        println("-".repeat(header.length))
        for (s in rows) {
            println(
                String.format(
                    "%-14s %8.2f %8.2f %9.2f %9.2f %8.2f %7.1f%% %6d",
                    s.name, s.medianEnd, s.p95End, s.medianAte, s.medianAteSteady, s.maxErr, s.fixRate * 100, s.falses
                )
            )
        }
        println()
    }
}
