package dev.trident.bench

import dev.trident.core.model.GnssSpec
import dev.trident.core.model.ImuSpec
import dev.trident.core.model.SensorConfig
import dev.trident.core.model.VisionSpec
import dev.trident.core.sim.Scenario
import dev.trident.core.sim.Injection
import dev.trident.core.sim.TunnelRoute
import java.io.File
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.getOrNull(0) == "fid-diag") {
        val spacing = args.getOrNull(1)?.toDoubleOrNull() ?: 10.0
        runFidDiag(spacing, args.getOrNull(2) ?: "clean")
        return
    }
    if (args.getOrNull(0) == "fid-speed") {
        runFidSpeed()
        return
    }
    if (args.getOrNull(0) == "fid") {
        val trials = args.getOrNull(1)?.toIntOrNull() ?: 8
        val outPath = args.getOrNull(2) ?: "bench-out/fiducial.json"
        runFid(trials, outPath)
        return
    }
    val trials = args.getOrNull(0)?.toIntOrNull() ?: 20
    val outPath = args.getOrNull(1) ?: "bench-out/benchmark.json"
    val imuSpec = ImuSpec.CONSUMER

    println("TRIDENT · 多源融合定位基准")
    println("IMU: ${imuSpec.name} | GNSS: ${GnssSpec.OPEN_SKY.name} | Vision: ${VisionSpec.DEFAULT.name}")
    println("试验次数: $trials / 组合")
    println()

    val t0 = System.currentTimeMillis()
    val allStats = LinkedHashMap<String, MutableList<ConfigStats>>()
    val samples = LinkedHashMap<String, MutableList<RunSample>>()

    for (scenario in Scenario.ALL) {
        println("== 场景: ${scenario.label} (${scenario.detail})")
        val stats = Benchmark.run(scenario, trials = trials, imuSpec = imuSpec) { msg -> if (trials <= 12) println(msg) }
        allStats[scenario.name] = stats.toMutableList()
        val sam = samples.getOrPut(scenario.name) { ArrayList() }
        for (c in SensorConfig.ALL_CONFIGS) {
            sam.add(Benchmark.sampleRun(scenario, c, seed = 424242L + c.code.hashCode().toLong()))
        }
        printTable(stats)
    }

    val elapsed = (System.currentTimeMillis() - t0) / 1000.0
    println("总耗时 ${"%.1f".format(elapsed)} s")

    val json = buildJson(trials, imuSpec, allStats, samples)
    val file = File(outPath)
    file.parentFile?.mkdirs()
    file.writeText(json)
    println("已写出 ${file.absolutePath} (${file.length() / 1024} KB)")
}

private fun runFidDiag(spacing: Double, mode: String) {
    val inj = when (mode) {
        "damage" -> Injection.DAMAGE
        "misread" -> Injection.MISREAD
        else -> Injection.CLEAN
    }
    val (m, res) = FidBenchmark.trial(9000L, inj, spacing, true, true)
    println("spacing=$spacing mode=$mode end=${m.endError} ate=${m.ateRmse} ateSteady=${m.ateSteady} max=${m.maxError} maxSteady=${m.maxSteady} fixes=${m.fixes} rej=${m.rejects}")
    val dt = 0.005
    var next = 0.0
    for (e in res.estimates) {
        if (e.t >= next) {
            val i = (e.t / dt).toInt().coerceIn(0, res.truth.size - 1)
            val err = kotlin.math.hypot(e.p.x - res.truth[i].x, e.p.y - res.truth[i].y)
            println(String.format("t=%5.1f err=%7.2f sH=%6.2f fix=%d rej=%d", e.t, err, e.sigmaH, e.fixes, e.rejected))
            next += 0.5
        }
    }
    println("--- events (first 40) ---")
    res.events.take(40).forEach {
        println(String.format("t=%5.2f id=%d pred=%d dS=%8.2f gate=%5.2f %s", it.t, it.claimedId, it.predictedIdx, it.deltaS, it.gate, it.decision))
    }
}

private fun runFidSpeed() {
    println("TRIDENT · 速度 × 间距扫描（2 km 隧道 / 无 GNSS / 单次试验）")
    val speedsKmh = listOf(10, 30, 60, 120)
    val spacings = listOf(10.0, 50.0)
    val rows = ArrayList<FidStats>()
    for (kmh in speedsKmh) {
        val v = kmh / 3.6
        for (sp in spacings) {
            // 稳态起点：首枚靶标进入视野之后（3 s + 约 1.5 个间距的行驶时间）
            val sf = 3.0 + 1.5 * sp / v
            val st = FidBenchmark.run(
                "S${sp.toInt()}", "I+L", Injection.CLEAN, sp, 1,
                speed = v, steadyFrom = sf
            )
            rows.add(st)
            println(
                String.format(
                    "  v=%3d km/h  S=%4.0f m  端=%7.3f m  稳态ATE=%7.3f m  最差=%7.3f m  时间=%5.1f s  采信=%5.1f%%",
                    kmh, sp, st.medianEnd, st.medianAteSteady, st.maxErr, st.runs.first().duration, st.fixRate * 100
                )
            )
        }
    }
    println()
    FidBenchmark.printTable("速度 × 间距", rows)

    println()
    println("固定时间间隔（每 1.25 s 一枚靶标，S = v·1.25）")
    val rows2 = ArrayList<FidStats>()
    for (kmh in speedsKmh) {
        val v = kmh / 3.6
        val sp = v * 1.25
        val st = FidBenchmark.run(
            "T1.25", "I+L", Injection.CLEAN, sp, 1,
            speed = v, steadyFrom = 3.0 + 1.5 * sp / v
        )
        rows2.add(st)
        println(
            String.format(
                "  v=%3d km/h  S=%5.1f m  端=%7.3f m  稳态ATE=%7.3f m  最差=%7.3f m  采信=%5.1f%%",
                kmh, sp, st.medianEnd, st.medianAteSteady, st.maxErr, st.fixRate * 100
            )
        )
    }
    println()
    FidBenchmark.printTable("等时间间隔", rows2)
}

private fun runFid(trials: Int, outPath: String) {
    println("TRIDENT · 靶标 + 序列匹配（隧道 2 km / 40 m/s / 无 GNSS）")
    println("试验次数: $trials / 模式\n")

    val t0 = System.currentTimeMillis()
    val modes = ArrayList<FidStats>()
    for ((i, inj) in Injection.ALL.withIndex()) {
        modes.add(FidBenchmark.run(Injection.NAMES[i], "I+L", inj, 10.0, trials))
    }
    val baseline = FidBenchmark.run("仅 IMU", "I", Injection.CLEAN, 10.0, trials, useImu = true, useFid = false)
    val fidOnly = FidBenchmark.run("仅靶标", "L", Injection.CLEAN, 10.0, trials, useImu = false, useFid = true)
    val spacingRuns = listOf(10.0, 25.0, 50.0).map {
        FidBenchmark.run("间距 ${it.toInt()} m", "I+L", Injection.CLEAN, it, trials)
    }

    FidBenchmark.printTable("注入试验（10 m 间距，I+L）", modes)
    FidBenchmark.printTable("单源对照", listOf(baseline, fidOnly))
    FidBenchmark.printTable("间距敏感性（无注入）", spacingRuns)

    val sample = FidBenchmark.trial(24680L, Injection.MIXED, 10.0, true, true)
    val res = sample.second
    val events = res.events.map { e ->
        Triple(e.t, if (e.deltaS.isFinite()) e.deltaS else 999.0, when (e.decision) {
            dev.trident.core.fid.Decision.ACCEPT -> 0
            dev.trident.core.fid.Decision.ACCEPT_OPEN -> 4
            dev.trident.core.fid.Decision.REJECT_FAR -> 1
            dev.trident.core.fid.Decision.REJECT_UNKNOWN -> 2
            dev.trident.core.fid.Decision.REJECT_STALE -> 3
        })
    }
    val errSeries = res.estimates.map { e ->        val idx = ((e.t / 0.005).toInt()).coerceIn(0, res.truth.size - 1)
        e.t to kotlin.math.hypot(e.p.x - res.truth[idx].x, e.p.y - res.truth[idx].y)
    }
    val markers = res.estimates.let {
        val total = TunnelRoute.LENGTH
        (0..(total / 200.0).toInt()).map { k ->
            val s = k * 200.0
            val p = TunnelRoute.pointAt(s)
            p.x to p.y
        }
    }
    val truthXY = res.truth.filterIndexed { i, _ -> i % 40 == 0 }.map { it.x to it.y }
    val estXY = res.estimates.filterIndexed { i, _ -> i % 4 == 0 }.map { it.p.x to it.p.y }

    FidBenchmark.writeJson(
        modes, spacingRuns, baseline, fidOnly,
        events, errSeries, markers, truthXY, estXY,
        trials, outPath
    )
    println("总耗时 ${"%.1f".format((System.currentTimeMillis() - t0) / 1000.0)} s")
}

private fun printTable(stats: List<ConfigStats>) {
    val header = String.format("%-14s %8s %8s %8s %8s %8s %8s %8s", "组合", "中位(m)", "均值(m)", "P95(m)", "最大(m)", "ATE(m)", "回环后(m)", "航向(°)")
    println(header)
    println("-".repeat(header.length))
    for (s in stats) {
        println(
            String.format(
                "%-14s %8.2f %8.2f %8.2f %8.2f %8.2f %8.2f %8.1f",
                s.config.label, s.median, s.mean, s.p95, s.max, s.ateMedian, s.optMedian, s.yawMedian
            )
        )
    }
    println()
}

private fun num(v: Double): String = if (v.isFinite()) "%.3f".format(v) else "0.000"

private fun buildJson(
    trials: Int,
    imuSpec: ImuSpec,
    stats: Map<String, List<ConfigStats>>,
    samples: Map<String, List<RunSample>>
): String {
    val sb = StringBuilder()
    sb.append("{\n")
    sb.append("  \"imuSpec\": \"").append(imuSpec.name).append("\",\n")
    sb.append("  \"trials\": ").append(trials).append(",\n")
    sb.append("  \"scenarios\": [\n")
    var si = 0
    for ((scen, list) in stats) {
        sb.append("    {\n")
        sb.append("      \"scenario\": \"").append(scen).append("\",\n")
        sb.append("      \"configs\": [\n")
        for ((i, c) in list.withIndex()) {
            sb.append("        {\"code\":\"").append(c.config.code)
                .append("\",\"label\":\"").append(c.config.label)
                .append("\",\"median\":").append(num(c.median))
                .append(",\"mean\":").append(num(c.mean))
                .append(",\"p95\":").append(num(c.p95))
                .append(",\"max\":").append(num(c.max))
                .append(",\"rms\":").append(num(c.rms))
                .append(",\"ate\":").append(num(c.ateMedian))
                .append(",\"optMedian\":").append(num(c.optMedian))
                .append(",\"yaw\":").append(num(c.yawMedian))
                .append(",\"trials\":[").append(c.trials.joinToString(",") { num(it.loopError) }).append("]}")
            if (i < list.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("      ]\n")
        sb.append("    }")
        if (si < stats.size - 1) sb.append(",")
        sb.append("\n")
        si++
    }
    sb.append("  ],\n")

    sb.append("  \"samples\": {\n")
    var sj = 0
    for ((scen, list) in samples) {
        sb.append("    \"").append(scen).append("\": {\n")
        for ((i, s) in list.withIndex()) {
            sb.append("      \"").append(s.code).append("\": {")
            sb.append("\"loop\":").append(num(s.loopError)).append(",")
            sb.append("\"ate\":").append(num(s.ate)).append(",")
            sb.append("\"yaw\":").append(num(s.yawErr)).append(",")
            sb.append("\"truth\":").append(points(s.truth)).append(",")
            sb.append("\"est\":").append(points(s.est)).append(",")
            sb.append("\"opt\":").append(points(s.optimized))
            sb.append("}")
            if (i < list.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("    }")
        if (sj < samples.size - 1) sb.append(",")
        sb.append("\n")
        sj++
    }
    sb.append("  }\n")
    sb.append("}\n")
    return sb.toString()
}

private fun points(list: List<dev.trident.core.math.Vec3>): String {
    val sb = StringBuilder("[")
    for ((i, p) in list.withIndex()) {
        if (i > 0) sb.append(",")
        sb.append("[").append(num(p.x)).append(",").append(num(p.y)).append("]")
    }
    sb.append("]")
    return sb.toString()
}
