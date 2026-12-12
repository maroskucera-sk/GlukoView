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
 * Soft tip: veľký pokles CGM bez zapísaného bolusu / rýchleho inzulínu v okolí.
 * Nie je to dávkovací poradca — len otázka „nezabudli ste zapísať rýchly inzulín?“.
 *
 * Dôležité: po zapísanom boluse je pokles často očakávaný (Fiasp/NR…) —
 * preto berieme asymetrické okno (krátko pred dávkou + dlhšie po dávke podľa DIA).
 */
object GlucoseDropHints {
    /** Minimálny pokles (mmol/L). */
    const val MIN_DROP_MMOL: Double = 2.2
    /** Maximálne okno, v ktorom sa pokles musí udiať (min). */
    const val MAX_SPAN_MINUTES: Long = 45
    /**
     * Koľko minút pred začiatkom poklesu ešte berieme bolus ako „vysvetlenie“
     * (spätný zápis / CGM oneskorenie).
     */
    const val PRE_DOSE_SLOP_MINUTES: Long = 20
    /** Predvolené pokrytie po boluse, ak chýba DIA (~typický rapid peak window). */
    const val DEFAULT_POST_DOSE_MINUTES: Long = 180
    /** Spodná / horná hranica pokrytia po dávke. */
    const val MIN_POST_DOSE_MINUTES: Long = 120
    const val MAX_POST_DOSE_MINUTES: Long = 300
    /** Pozeráme len nedávne CGM (hodiny). */
    const val LOOKBACK_HOURS: Long = 6

    private val MIN_DROP_MGDL: Double = MIN_DROP_MMOL * 18.0

    fun postDoseCoverageMinutes(insulin: InsulinType?): Long {
        val fromDia = insulin?.durationHours?.let { (it * 60.0 * 0.75).toLong() }
        val raw = fromDia ?: DEFAULT_POST_DOSE_MINUTES
        return raw.coerceIn(MIN_POST_DOSE_MINUTES, MAX_POST_DOSE_MINUTES)
    }

    /**
     * Zapísaný non-basal inzulín „vysvetľuje“ pokles, ak sa interval poklesu
     * prekrýva s oknom [dose − preSlop, dose + coverage].
     */
    fun doseExplainsDrop(
        doseAt: Instant,
        dropFrom: Instant,
        dropTo: Instant,
        coverageMinutes: Long,
        preSlopMinutes: Long = PRE_DOSE_SLOP_MINUTES,
    ): Boolean {
        val windowStart = doseAt.minus(Duration.ofMinutes(preSlopMinutes))
        val windowEnd = doseAt.plus(Duration.ofMinutes(coverageMinutes))
        // Intervaly [dropFrom, dropTo] a [windowStart, windowEnd] sa prekrývajú.
        return dropFrom.isBefore(windowEnd) && dropTo.isAfter(windowStart)
    }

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

                val explained = boluses.any { d ->
                    val coverage = postDoseCoverageMinutes(insulins[d.insulinId])
                    doseExplainsDrop(
                        doseAt = d.administeredAt,
                        dropFrom = a.date,
                        dropTo = b.date,
                        coverageMinutes = coverage,
                    )
                }
                if (explained) continue

                val candidate = UnloggedDropHint(
                    fromAt = a.date,
                    toAt = b.date,
                    fromValue = aVal,
                    toValue = bVal,
                    unit = unit,
                    dropAmount = (drop * 100).toInt() / 100.0,
                )
                if (candidate.key in dismissedKeys) continue
                val current = best
                if (current == null || candidate.dropAmount > current.dropAmount) {
                    best = candidate
                }
            }
        }
        return best
    }
}
