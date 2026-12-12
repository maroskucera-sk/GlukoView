package sk.glukoview.insulinlog.domain

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

data class HypoEpisode(
    val startedAt: Instant,
    val nadirAt: Instant,
    val nadirValue: Double,
    val readingCount: Int,
)

data class DailyReportRow(
    val date: LocalDate,
    val glucoseCount: Int,
    val average: Double?,
    val tirPct: Double?,
    val belowPct: Double?,
    val abovePct: Double?,
    val min: Double?,
    val max: Double?,
    val bolusTotal: Double,
    val basalTotal: Double,
)

/**
 * Agregácie pre správu diabetológovi (TIR/deň, hypo, krátky popis rutiny).
 */
object ReportAnalytics {
    /** Max hypo epizód v PDF. */
    const val MAX_HYPO: Int = 8
    /** Medzera medzi meraniami, ktorá ukončí epizódu (min). */
    private const val HYPO_GAP_MINUTES: Long = 45

    fun hypoEpisodes(
        glucose: List<NightscoutReading>,
        unit: GlucoseUnit,
        max: Int = MAX_HYPO,
    ): List<HypoEpisode> {
        if (glucose.isEmpty()) return emptyList()
        val lo = ChartMetrics.targetLow(unit)
        val sorted = glucose.sortedBy { it.date }
        val episodes = mutableListOf<HypoEpisode>()
        var start: Instant? = null
        var nadirAt: Instant? = null
        var nadir = Double.POSITIVE_INFINITY
        var count = 0
        var lastBelow: Instant? = null

        fun flush() {
            val s = start ?: return
            val nAt = nadirAt ?: s
            if (count > 0 && nadir.isFinite()) {
                episodes += HypoEpisode(s, nAt, nadir, count)
            }
            start = null
            nadirAt = null
            nadir = Double.POSITIVE_INFINITY
            count = 0
            lastBelow = null
        }

        for (g in sorted) {
            val v = GlucoseUnits.convert(g.sgvMgdl, GlucoseUnit.MGDL, unit)
            if (v < lo) {
                val gap = lastBelow?.let { java.time.Duration.between(it, g.date).toMinutes() } ?: 0
                if (start != null && gap > HYPO_GAP_MINUTES) flush()
                if (start == null) start = g.date
                if (v < nadir) {
                    nadir = v
                    nadirAt = g.date
                }
                count++
                lastBelow = g.date
            } else {
                flush()
            }
        }
        flush()
        return episodes
            .sortedBy { it.nadirValue }
            .take(max)
            .sortedBy { it.startedAt }
    }

    fun dailyRows(
        glucose: List<NightscoutReading>,
        doses: List<DoseRecord>,
        insulins: Map<Long, InsulinType>,
        unit: GlucoseUnit,
        zone: ZoneId = ZoneId.systemDefault(),
    ): List<DailyReportRow> {
        val byDayG = glucose.groupBy { it.date.atZone(zone).toLocalDate() }
        val byDayD = doses.filter { it.deletedAt == null }
            .groupBy { it.administeredAt.atZone(zone).toLocalDate() }
        val days = (byDayG.keys + byDayD.keys).toSortedSet()
        return days.map { day ->
            val gDay = byDayG[day].orEmpty()
            val dDay = byDayD[day].orEmpty()
            val metrics = ChartMetrics.compute(gDay, dDay, insulins, unit)
            DailyReportRow(
                date = day,
                glucoseCount = metrics.readingCount,
                average = metrics.average,
                tirPct = metrics.timeInRangePct,
                belowPct = metrics.belowPct,
                abovePct = metrics.abovePct,
                min = metrics.min,
                max = metrics.max,
                bolusTotal = metrics.bolusTotal,
                basalTotal = metrics.basalTotal,
            )
        }
    }

    /** 1–2 vety z histórie rutiny (mäkké, nie alarm). */
    fun routineBlurb(
        doses: List<DoseRecord>,
        insulins: Map<Long, InsulinType>,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): String? {
        val patterns = RoutinePatterns.discoverPatterns(doses, zone, now)
            .sortedByDescending { it.sampleCount }
            .take(2)
        if (patterns.isEmpty()) return null
        val parts = patterns.map { p ->
            val name = insulins[p.insulinId]?.name ?: "inzulín"
            val clock = RoutinePatterns.formatClock(p.typicalMinuteOfDay)
            val kind = if (p.dayKind == DayKind.WEEKEND) "víkend" else "pracovný deň"
            "$name ~$clock ($kind, ${p.sampleCount}×)"
        }
        return "Časté časy podľa histórie: " + parts.joinToString("; ") + "."
    }
}
