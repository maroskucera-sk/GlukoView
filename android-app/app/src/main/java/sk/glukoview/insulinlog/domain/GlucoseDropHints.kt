package sk.glukoview.insulinlog.domain

import java.time.Duration
import java.time.Instant

data class UnloggedDropHint(
    /** Začiatok poklesu. */
    val fromAt: Instant,
    /** Koniec / najnižšia časť poklesu. */
    val toAt: Instant,
    val fromValue: Double,
    val toValue: Double,
    val unit: GlucoseUnit,
    val dropAmount: Double,
) {
    val key: String
        get() = "drop|${fromAt.epochSecond}|${toAt.epochSecond}"
}

/**
 * Soft tip: veľký pokles CGM bez zapísaného bolusu v okolí.
 * Nie je to dávkovací poradca — len otázka „nezabudli ste zapísať rýchly inzulín?“.
 */
object GlucoseDropHints {
    /** Minimálny pokles (mmol/L). */
    const val MIN_DROP_MMOL: Double = 2.2
    /** Maximálne okno, v ktorom sa pokles musí udiať (min). */
    const val MAX_SPAN_MINUTES: Long = 45
    /** Okolie bez bolusu (± min). */
    const val BOLUS_GAP_MINUTES: Long = 45
    /** Pozeráme len nedávne CGM (hodiny). */
    const val LOOKBACK_HOURS: Long = 6

    private val MIN_DROP_MGDL: Double = MIN_DROP_MMOL * 18.0

    fun findUnloggedRapidDrop(
        glucose: List<NightscoutReading>,
        doses: List<DoseRecord>,
        insulins: Map<Long, InsulinType>,
        unit: GlucoseUnit,
        now: Instant = Instant.now(),
        dismissedKeys: Set<String> = emptySet(),
    ): UnloggedDropHint? {
        if (glucose.size < 2) return null
        val cutoff = now.minus(Duration.ofHours(LOOKBACK_HOURS))
        val sorted = glucose
            .filter { !it.date.isBefore(cutoff) && !it.date.isAfter(now) }
            .sortedBy { it.date }
        if (sorted.size < 2) return null

        val minDrop = if (unit == GlucoseUnit.MMOL) MIN_DROP_MMOL else MIN_DROP_MGDL
        val boluses = doses.filter { d ->
            d.deletedAt == null && insulins[d.insulinId]?.category != InsulinCategory.BASAL
        }

        var best: UnloggedDropHint? = null
        for (i in 0 until sorted.lastIndex) {
            val a = sorted[i]
            val aVal = GlucoseUnits.convert(a.sgvMgdl, GlucoseUnit.MGDL, unit)
            for (j in i + 1 until sorted.size) {
                val b = sorted[j]
                val spanMin = Duration.between(a.date, b.date).toMinutes()
                if (spanMin <= 0) continue
                if (spanMin > MAX_SPAN_MINUTES) break
                val bVal = GlucoseUnits.convert(b.sgvMgdl, GlucoseUnit.MGDL, unit)
                val drop = aVal - bVal
                if (drop < minDrop) continue

                val mid = a.date.plusSeconds(Duration.between(a.date, b.date).seconds / 2)
                val hasBolusNearby = boluses.any { d ->
                    val gap = Duration.between(d.administeredAt, mid).abs().toMinutes()
                    gap <= BOLUS_GAP_MINUTES
                }
                if (hasBolusNearby) continue

                val candidate = UnloggedDropHint(
                    fromAt = a.date,
                    toAt = b.date,
                    fromValue = aVal,
                    toValue = bVal,
                    unit = unit,
                    dropAmount = (drop * 100).toInt() / 100.0,
                )
                if (candidate.key in dismissedKeys) continue
                if (best == null || candidate.dropAmount > best.dropAmount) {
                    best = candidate
                }
            }
        }
        return best
    }
}
