package sk.glukoview.insulinlog.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.min

enum class DayKind {
    WEEKDAY,
    WEEKEND,
}

/**
 * Návrh / vzor dávky podľa histórie (pracovný deň vs. víkend + časové okno).
 * Nie je to dávkovací poradca — len „čo ste v podobnom čase zvykli zapisovať“.
 */
data class RoutineSuggestion(
    val insulinId: Long,
    val typicalUnits: Double,
    val sceneId: Long?,
    val sampleCount: Int,
    /** Medián minút od polnoci (lokálny čas). */
    val typicalMinuteOfDay: Int,
    val dayKind: DayKind,
) {
    val key: String
        get() = "${dayKind.name}|$insulinId|${typicalMinuteOfDay / SLOT_MINUTES}"

    companion object {
        /** Zaokrúhlenie času do slotov (pre kľúč dismiss). */
        const val SLOT_MINUTES: Int = 30
    }
}

object RoutinePatterns {
    /** Širšie okno — jedlá sa často posunú o ±1 h. */
    const val WINDOW_MINUTES: Int = 75
    /** Dva výskyty už stačia na soft návrh (nie dávkovanie). */
    const val MIN_SAMPLES: Int = 2
    const val LOOKBACK_DAYS: Long = 56
    /** Po typickom čase ešte počkáme, kým upozorníme na „chýba“. */
    const val MISSING_GRACE_MINUTES: Int = 20
    const val MAX_SUGGESTIONS: Int = 5

    fun dayKind(date: LocalDate): DayKind =
        when (date.dayOfWeek) {
            DayOfWeek.SATURDAY, DayOfWeek.SUNDAY -> DayKind.WEEKEND
            else -> DayKind.WEEKDAY
        }

    fun minuteOfDay(at: Instant, zone: ZoneId): Int {
        val t = at.atZone(zone).toLocalTime()
        return t.hour * 60 + t.minute
    }

    /** Kruhová vzdialenosť minút na 24h (0–1439). */
    fun minuteDistance(a: Int, b: Int): Int {
        val d = abs(a - b) % 1440
        return min(d, 1440 - d)
    }

    fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        val raw = if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2.0
        return (raw * 100).toInt() / 100.0
    }

    fun medianInt(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
    }

    private fun sceneMode(group: List<DoseRecord>): Long? =
        group.mapNotNull { it.sceneId }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key

    private fun toSuggestion(
        insulinId: Long,
        group: List<DoseRecord>,
        kind: DayKind,
        zone: ZoneId,
    ): RoutineSuggestion =
        RoutineSuggestion(
            insulinId = insulinId,
            typicalUnits = median(group.map { it.units }),
            sceneId = sceneMode(group),
            sampleCount = group.size,
            typicalMinuteOfDay = medianInt(group.map { minuteOfDay(it.administeredAt, zone) }),
            dayKind = kind,
        )

    /**
     * Zhlukovanie podľa času: dávky toho istého inzulínu v rovnakom dayKind,
     * ktoré sú navzájom v ±[WINDOW_MINUTES] od mediánu klastra.
     * Rieši rozpad na tvrdé 30-min sloty (17:50 vs 18:10 = jeden vzor).
     */
    fun clusterDosesByTime(
        doses: List<DoseRecord>,
        zone: ZoneId,
        windowMinutes: Int = WINDOW_MINUTES,
    ): List<List<DoseRecord>> {
        if (doses.isEmpty()) return emptyList()
        val ordered = doses.sortedBy { minuteOfDay(it.administeredAt, zone) }
        val clusters = mutableListOf<MutableList<DoseRecord>>()
        for (dose in ordered) {
            val m = minuteOfDay(dose.administeredAt, zone)
            val fit = clusters.firstOrNull { cluster ->
                val center = medianInt(cluster.map { minuteOfDay(it.administeredAt, zone) })
                minuteDistance(m, center) <= windowMinutes
            }
            if (fit != null) {
                fit.add(dose)
            } else {
                clusters.add(mutableListOf(dose))
            }
        }
        return clusters
    }

    /**
     * Návrhy pre zápis okolo [at]: rovnaký typ dňa + čas ±[WINDOW_MINUTES],
     * zoskupené podľa inzulínu, min. [MIN_SAMPLES] výskytov.
     *
     * Najprv nájde vzory (clustery), potom vyberie tie, ktorých typický čas
     * je blízko [at] — stabilnejšie než hrubý filter každej dávky na „now“.
     */
    fun suggestionsForTime(
        doses: List<DoseRecord>,
        at: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): List<RoutineSuggestion> {
        val kind = dayKind(at.atZone(zone).toLocalDate())
        val targetMin = minuteOfDay(at, zone)
        val patterns = discoverPatterns(doses, zone, now)
            .filter { it.dayKind == kind }
            .filter { minuteDistance(it.typicalMinuteOfDay, targetMin) <= WINDOW_MINUTES }

        if (patterns.isNotEmpty()) {
            return patterns
                .sortedByDescending { it.sampleCount }
                .take(MAX_SUGGESTIONS)
        }

        // Fallback: priamy filter okolo [at], ak ešte nie je dosť na clustre
        // (napr. 2 dávky v okne, ale roztrúsené cez hranicu slotu).
        val cutoff = now.minusSeconds(LOOKBACK_DAYS * 24 * 3600)
        val matched = doses.filter { d ->
            d.deletedAt == null &&
                !d.administeredAt.isBefore(cutoff) &&
                dayKind(d.administeredAt.atZone(zone).toLocalDate()) == kind &&
                minuteDistance(minuteOfDay(d.administeredAt, zone), targetMin) <= WINDOW_MINUTES
        }
        return matched
            .groupBy { it.insulinId }
            .mapNotNull { (insulinId, group) ->
                if (group.size < MIN_SAMPLES) return@mapNotNull null
                toSuggestion(insulinId, group, kind, zone)
            }
            .sortedByDescending { it.sampleCount }
            .take(MAX_SUGGESTIONS)
    }

    /**
     * Silné vzory dňa (weekday/weekend): inzulín + časový klaster (±WINDOW).
     * Použité na detekciu „obvyklá dávka ešte nie je“ a na návrhy pri zápise.
     */
    fun discoverPatterns(
        doses: List<DoseRecord>,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): List<RoutineSuggestion> {
        val cutoff = now.minusSeconds(LOOKBACK_DAYS * 24 * 3600)
        val active = doses.filter { it.deletedAt == null && !it.administeredAt.isBefore(cutoff) }
        return active
            .groupBy { d ->
                dayKind(d.administeredAt.atZone(zone).toLocalDate()) to d.insulinId
            }
            .flatMap { (key, group) ->
                val (kind, insulinId) = key
                clusterDosesByTime(group, zone)
                    .mapNotNull { cluster ->
                        if (cluster.size < MIN_SAMPLES) return@mapNotNull null
                        toSuggestion(insulinId, cluster, kind, zone)
                    }
            }
            .sortedByDescending { it.sampleCount }
    }

    /**
     * Vzory pre dnešný typ dňa, ktorých typický čas už uplynul (+ grace),
     * a dnes ešte nie je záznam tohto inzulínu v časovom okne.
     */
    fun missingUsualDoses(
        doses: List<DoseRecord>,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
        dismissedKeys: Set<String> = emptySet(),
    ): List<RoutineSuggestion> {
        val today = now.atZone(zone).toLocalDate()
        val kind = dayKind(today)
        val nowMin = minuteOfDay(now, zone)
        val dayStart = today.atStartOfDay(zone).toInstant()
        val dayEnd = today.plusDays(1).atStartOfDay(zone).toInstant()
        val todayDoses = doses.filter {
            it.deletedAt == null &&
                !it.administeredAt.isBefore(dayStart) &&
                it.administeredAt.isBefore(dayEnd)
        }

        return discoverPatterns(doses, zone, now)
            .filter { it.dayKind == kind }
            .filter { nowMin >= it.typicalMinuteOfDay + MISSING_GRACE_MINUTES }
            .filter { it.key !in dismissedKeys }
            .filter { pattern ->
                todayDoses.none { d ->
                    d.insulinId == pattern.insulinId &&
                        minuteDistance(minuteOfDay(d.administeredAt, zone), pattern.typicalMinuteOfDay) <= WINDOW_MINUTES
                }
            }
            .take(MAX_SUGGESTIONS)
    }

    fun formatClock(minuteOfDay: Int): String {
        val m = ((minuteOfDay % 1440) + 1440) % 1440
        return "%d:%02d".format(m / 60, m % 60)
    }
}
