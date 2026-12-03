package dev.trident.app.data

import android.content.Context
import org.json.JSONObject

/** 一种注入场景（误读、损坏、旧漆共存…）下的靶标+惯导统计 */
data class FidModeRow(
    val name: String,
    val median: Double,
    val p95: Double,
    val ate: Double,
    val ateSteady: Double,
    val worst: Double,
    val fixRate: Double,
    val falseAccepts: Int,
    val fixes: Int,
    val rejects: Int
)

/** 布设间距敏感性 */
data class FidSpacingRow(
    val spacing: Double,
    val median: Double,
    val ate: Double,
    val ateSteady: Double,
    val max: Double,
    val fixRate: Double
)

/** 单源对照（仅 IMU / 仅靶标） */
data class FidSingle(
    val median: Double,
    val p95: Double,
    val ate: Double,
    val ateSteady: Double,
    val max: Double,
    val fixRate: Double
)

/** 一次示例运行的逐时刻误差（秒, 米）与匹配事件（秒, Δs, 判定码） */
data class FidSampleRun(
    val err: List<Pair<Double, Double>>,
    val truth: List<FloatArray>,
    val est: List<FloatArray>,
    val events: List<Pair<Double, Int>>
)

data class FidData(
    val length: Double,
    val speed: Double,
    val trials: Int,
    val modes: List<FidModeRow>,
    val spacing: List<FidSpacingRow>,
    val imuOnly: FidSingle,
    val fidOnly: FidSingle,
    val sample: FidSampleRun
)

object FidRepository {

    fun load(context: Context): FidData? = runCatching {
        val raw = context.assets.open("fiducial.json").bufferedReader().use { it.readText() }
        val root = JSONObject(raw)

        val modes = ArrayList<FidModeRow>()
        val ma = root.getJSONArray("modes")
        for (i in 0 until ma.length()) {
            val o = ma.getJSONObject(i)
            modes.add(
                FidModeRow(
                    o.getString("name"),
                    o.getDouble("median"), o.getDouble("p95"), o.getDouble("ate"),
                    o.optDouble("ateSteady", o.getDouble("ate")), o.getDouble("worst"),
                    o.getDouble("fixRate"), o.getInt("falseAccepts"),
                    o.getInt("fixes"), o.getInt("rejects")
                )
            )
        }

        val spacing = ArrayList<FidSpacingRow>()
        val sa = root.getJSONArray("spacing")
        for (i in 0 until sa.length()) {
            val o = sa.getJSONObject(i)
            spacing.add(
                FidSpacingRow(
                    o.getDouble("spacing"), o.getDouble("median"), o.getDouble("ate"),
                    o.optDouble("ateSteady", o.getDouble("ate")), o.optDouble("worst", o.getDouble("max")),
                    o.getDouble("fixRate")
                )
            )
        }

        fun single(key: String): FidSingle {
            val o = root.getJSONObject(key)
            return FidSingle(
                o.getDouble("median"), o.getDouble("p95"), o.getDouble("ate"),
                o.optDouble("ateSteady", o.getDouble("ate")), o.getDouble("max"),
                o.getDouble("fixRate")
            )
        }

        val s = root.getJSONObject("sample")
        val err = ArrayList<Pair<Double, Double>>()
        val ea = s.getJSONArray("err")
        for (i in 0 until ea.length()) {
            val p = ea.getJSONArray(i)
            err.add(p.getDouble(0) to p.getDouble(1))
        }
        val ev = ArrayList<Pair<Double, Int>>()
        val eva = s.getJSONArray("events")
        for (i in 0 until eva.length()) {
            val p = eva.getJSONArray(i)
            ev.add(p.getDouble(0) to p.getInt(2))
        }

        FidData(
            length = root.getDouble("length"),
            speed = root.getDouble("speed"),
            trials = root.getInt("trials"),
            modes = modes,
            spacing = spacing,
            imuOnly = single("imuOnly"),
            fidOnly = single("fidOnly"),
            sample = FidSampleRun(err, pts(s.getJSONArray("truth")), pts(s.getJSONArray("est")), ev)
        )
    }.getOrNull()

    private fun pts(a: org.json.JSONArray): List<FloatArray> {
        val l = ArrayList<FloatArray>(a.length())
        for (i in 0 until a.length()) {
            val p = a.getJSONArray(i)
            l.add(floatArrayOf(p.getDouble(0).toFloat(), p.getDouble(1).toFloat()))
        }
        return l
    }
}
