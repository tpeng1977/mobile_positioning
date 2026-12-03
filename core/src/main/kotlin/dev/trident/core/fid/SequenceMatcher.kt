package dev.trident.core.fid

import kotlin.math.abs

enum class Decision {
    ACCEPT,        // 闭集确认：候选与预期一致
    ACCEPT_OPEN,   // 开放集重捕：连续拒绝后按地图重新定位
    REJECT_FAR,    // 与预测弧长不一致（误读 / 错漆 / 二次刷漆）
    REJECT_UNKNOWN,// 编号不在图中（新增或破损导致读到非法码）
    REJECT_STALE   // 明显落后于预测（重复帧 / 后向）
}

data class MatchEvent(
    val t: Double,
    val claimedId: Int,
    val claimedIdx: Int?,
    val predictedIdx: Int,
    val predictedS: Double,
    val deltaS: Double,
    val gate: Double,
    val decision: Decision
) {
    val applied: Boolean get() = decision == Decision.ACCEPT || decision == Decision.ACCEPT_OPEN
}

/**
 * 预期引导的序列匹配器。
 *
 * 关键认识：地图已知"该依次读到哪些标记"，所以识别从"开放集识别"退化为
 * "闭集确认"——只需要判断读数与惯导预测是否落在同一枚标记上，判错需要两枚标记在
 * 时间上错序，几乎不可能发生。于是错误从"读错字符"变成"门限是否诚实"。
 *
 * 三种保护：
 *  1) 弧长门限：|Δs| ≤ max(gateBase, k·σ_pred)，σ_pred 来自滤波器自身位置不确定度；
 *  2) 连续拒绝看门狗：说明模型（而不是单次观测）出了问题，允许一次开放集重捕；
 *  3) 非法编号：不在图中的码直接拒绝并计数（新增漆、破损残码）。
 */
class SequenceMatcher(
    val map: MarkerMap,
    private val gateBase: Double = 0.5,
    private val gateK: Double = 3.0,
    /**
     * 重捕门槛：必须连续这么多次被拒（≈0.7 s @30 Hz）才允许"地图接管"。
     * 3 次太少——那只是 0.1 s 的野值，把状态按地图拉过去等于给错误的码背书。
     */
    private val reinitStreak: Int = 20,
    /**
     * 重捕的位移上限。惯导在 0.7 s 内不可能自己走偏 4 m；
     * 若残差是 20 m（二次刷漆/编号重号），那不是"我们漂了"，而是"这个码是错的"。
     */
    private val reinitRange: Double = 4.0,
    /** 重捕要求各次残差彼此一致（同一系统性偏移重复出现），防止随机野值凑数 */
    private val reinitConsistency: Double = 0.5,
    private val recordEvents: Boolean = true
) {

    var accepts: Int = 0
        private set
    var acceptsOpen: Int = 0
        private set
    var rejectsFar: Int = 0
        private set
    var rejectsUnknown: Int = 0
        private set
    var rejectsStale: Int = 0
        private set

    private var rejectStreak = 0
    private var lastRejectDelta = Double.NaN

    val events: MutableList<MatchEvent> = ArrayList()

    /** 每枚标记的接受次数，用于健康度统计（某枚长期被拒 = 地图或码有问题）。 */
    val health: MutableMap<Int, Int> = HashMap()

    fun gateFor(sigmaPred: Double): Double = maxOf(gateBase, gateK * sigmaPred)

    fun decide(t: Double, claimedId: Int, predictedS: Double, sigmaPred: Double, range: Double): MatchEvent {
        val gate = gateFor(sigmaPred)
        val predIdx = map.nearestIndex(predictedS + range)
        val idx = map.indexOfId(claimedId)

        if (idx == null) {
            rejectsUnknown++
            rejectStreak++
            val ev = MatchEvent(t, claimedId, null, predIdx, predictedS, Double.NaN, gate, Decision.REJECT_UNKNOWN)
            if (recordEvents && events.size < 4000) events.add(ev)
            return ev
        }

        // 关键判据：由编号推出的目标弧长 与 由 PnP 测出的实际距离 是否自洽。
        // 编号读错一个 → 弧长差 10 m，与实测距离矛盾 10 m，门限必然发现。
        val delta = (map.sOf(idx) - predictedS) - range
        val consistent = !lastRejectDelta.isNaN() && abs(delta - lastRejectDelta) <= reinitConsistency
        val decision = when {
            abs(delta) <= gate -> {
                rejectStreak = 0
                lastRejectDelta = Double.NaN
                accepts++
                health[claimedId] = (health[claimedId] ?: 0) + 1
                Decision.ACCEPT
            }
            rejectStreak + 1 >= reinitStreak &&
                abs(delta) <= reinitRange &&
                consistent -> {
                // 连续多次与预测冲突、且每次的偏移量几乎一样：判定"模型失效"而不是"单次野值"，
                // 由地图接管。若偏移量远超惯导在 0.7 s 内可能的漂移，则说明是码本身错了，不予重捕。
                rejectStreak = 0
                lastRejectDelta = Double.NaN
                acceptsOpen++
                health[claimedId] = (health[claimedId] ?: 0) + 1
                Decision.ACCEPT_OPEN
            }
            delta < -gate -> {
                rejectStreak++
                lastRejectDelta = delta
                rejectsStale++
                Decision.REJECT_STALE
            }
            else -> {
                rejectStreak++
                lastRejectDelta = delta
                rejectsFar++
                Decision.REJECT_FAR
            }
        }
        val ev = MatchEvent(t, claimedId, idx, predIdx, predictedS, delta, gate, decision)
        if (recordEvents && events.size < 4000) events.add(ev)
        return ev
    }

    val totalDecisions: Int
        get() = accepts + acceptsOpen + rejectsFar + rejectsUnknown + rejectsStale
}
