package dev.trident.app.data

import android.content.Context

/** 一次采集的摘要，用于"最近采集"列表与前后对比 */
data class RunRecord(
    val stamp: Long,
    val chord: Double,
    val dist: Double,
    val dz: Double,
    val steps: Int,
    val stepLen: Double,
    val dur: Double
)

/**
 * 本地轻量存储：步长标定值 + 最近 N 次采集摘要。
 * 全部写在 SharedPreferences，不引入数据库；一条记录一行，解析成本可忽略。
 */
object Prefs {
    private const val NAME = "trident_prefs"
    private const val K_STEP = "fixedStep"
    private const val K_RUNS = "runs"
    private const val MAX_RUNS = 8

    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 固定步长（米）；0 表示用 Weinberg 自动估计 */
    fun fixedStep(ctx: Context): Double = sp(ctx).getFloat(K_STEP, 0f).toDouble()

    fun setFixedStep(ctx: Context, v: Double) {
        sp(ctx).edit().putFloat(K_STEP, v.toFloat()).apply()
    }

    fun history(ctx: Context): List<RunRecord> {
        val raw = sp(ctx).getString(K_RUNS, "") ?: return emptyList()
        return raw.split("\n").mapNotNull { line ->
            val p = line.split("|")
            if (p.size < 7) return@mapNotNull null
            runCatching {
                RunRecord(
                    stamp = p[0].toLong(),
                    chord = p[1].toDouble(),
                    dist = p[2].toDouble(),
                    dz = p[3].toDouble(),
                    steps = p[4].toInt(),
                    stepLen = p[5].toDouble(),
                    dur = p[6].toDouble()
                )
            }.getOrNull()
        }.filter { it.stamp > 0L }
    }

    fun addRun(ctx: Context, r: RunRecord) {
        if (r.dur <= 0.0) return
        val list = ArrayList(history(ctx))
        list.add(0, r)
        while (list.size > MAX_RUNS) list.removeAt(list.size - 1)
        val raw = list.joinToString("\n") {
            "${it.stamp}|${fmt(it.chord)}|${fmt(it.dist)}|${fmt(it.dz)}|${it.steps}|${fmt(it.stepLen)}|${fmt(it.dur)}"
        }
        sp(ctx).edit().putString(K_RUNS, raw).apply()
    }

    fun clearRuns(ctx: Context) {
        sp(ctx).edit().remove(K_RUNS).apply()
    }

    private fun fmt(v: Double) = String.format(java.util.Locale.US, "%.3f", v)
}
