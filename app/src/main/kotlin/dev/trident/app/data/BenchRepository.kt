package dev.trident.app.data

import android.content.Context
import org.json.JSONObject

/** 一个传感器组合的蒙特卡洛统计结果 */
data class ConfigRow(
    val code: String,
    val label: String,
    val median: Double,
    val mean: Double,
    val p95: Double,
    val max: Double,
    val rms: Double,
    val ate: Double,
    val opt: Double,
    val yaw: Double,
    val trials: List<Double>
)

/** 单次示例轨迹（用于绘制） */
data class Sample(
    val loop: Double,
    val ate: Double,
    val yaw: Double,
    val truth: List<FloatArray>,
    val est: List<FloatArray>,
    val opt: List<FloatArray>
)

data class ScenarioData(
    val key: String,
    val configs: List<ConfigRow>,
    val samples: Map<String, Sample>
) {
    fun config(code: String): ConfigRow? = configs.firstOrNull { it.code == code }
    fun sample(code: String): Sample? = samples[code]
    fun pathLength(): Double {
        val t = samples.values.firstOrNull()?.truth ?: return 0.0
        var d = 0.0
        for (i in 1 until t.size) {
            val dx = (t[i][0] - t[i - 1][0]).toDouble()
            val dy = (t[i][1] - t[i - 1][1]).toDouble()
            d += Math.sqrt(dx * dx + dy * dy)
        }
        return d
    }
}

object BenchRepository {
    const val TRIALS_HINT = 12

    fun load(context: Context): List<ScenarioData> {
        val raw = context.assets.open("benchmark.json").bufferedReader().use { it.readText() }
        val root = JSONObject(raw)
        val out = ArrayList<ScenarioData>()
        val arr = root.getJSONArray("scenarios")
        for (i in 0 until arr.length()) {
            val sc = arr.getJSONObject(i)
            val key = sc.getString("scenario")
            val conds = sc.getJSONArray("configs")
            val rows = ArrayList<ConfigRow>()
            for (j in 0 until conds.length()) {
                val c = conds.getJSONObject(j)
                val tr = c.getJSONArray("trials")
                val list = ArrayList<Double>()
                for (k in 0 until tr.length()) list.add(tr.getDouble(k))
                rows.add(
                    ConfigRow(
                        c.getString("code"), c.getString("label"),
                        c.getDouble("median"), c.getDouble("mean"), c.getDouble("p95"),
                        c.getDouble("max"), c.getDouble("rms"), c.getDouble("ate"),
                        c.getDouble("optMedian"), c.getDouble("yaw"), list
                    )
                )
            }
            val sm = HashMap<String, Sample>()
            val samplesObj = root.getJSONObject("samples")
            if (samplesObj.has(key)) {
                val so = samplesObj.getJSONObject(key)
                for (code in so.keys()) {
                    val s = so.getJSONObject(code)
                    sm[code] = Sample(
                        s.getDouble("loop"), s.getDouble("ate"), s.getDouble("yaw"),
                        pts(s.getJSONArray("truth")),
                        pts(s.getJSONArray("est")),
                        pts(s.getJSONArray("opt"))
                    )
                }
            }
            out.add(ScenarioData(key, rows, sm))
        }
        return out
    }

    private fun pts(a: org.json.JSONArray): List<FloatArray> {
        val l = ArrayList<FloatArray>(a.length())
        for (i in 0 until a.length()) {
            val p = a.getJSONArray(i)
            l.add(floatArrayOf(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()))
        }
        return l
    }
}
