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
    const val WINDOW_MINUTES: Int = 45
    const val MIN_SAMPLES: Int = 3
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

    /**
     * Návrhy pre zápis okolo [at]: rovnaký typ dňa + čas ±[WINDOW_MINUTES],
     * zoskupené podľa inzulínu, min. [MIN_SAMPLES] výskytov.
     */
    fun suggestionsForTime(
        doses: List<DoseRecord>,
        at: Instant,
        zone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): List<RoutineSuggestion> {
        val kind = dayKind(at.atZone(zone).toLocalDate())
        val targetMin = minuteOfDay(at, zone)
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
                val sceneId = group.mapNotNull { it.sceneId }
                    .groupingBy { it }
                    .eachCount()
                    .maxByOrNull { it.value }
                    ?.key
                RoutineSuggestion(
                    insulinId = insulinId,
                    typicalUnits = median(group.map { it.units }),
                    sceneId = sceneId,
                    sampleCount = group.size,
                    typicalMinuteOfDay = medianInt(group.map { minuteOfDay(it.administeredAt, zone) }),
                    dayKind = kind,
                )
            }
            .sortedByDescending { it.sampleCount }
            .take(MAX_SUGGESTIONS)
    }

    /**
     * Silné vzory dňa (weekday/weekend): slot 30 min + inzulín.
     * Použité na detekciu „obvyklá dávka ešte nie je“.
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
                val kind = dayKind(d.administeredAt.atZone(zone).toLocalDate())
                val slot = minuteOfDay(d.administeredAt, zone) / RoutineSuggestion.SLOT_MINUTES
                Triple(kind, d.insulinId, slot)
            }
            .mapNotNull { (key, group) ->
                if (group.size < MIN_SAMPLES) return@mapNotNull null
                val (kind, insulinId, _) = key
                val sceneId = group.mapNotNull { it.sceneId }
                    .groupingBy { it }
                    .eachCount()
                    .maxByOrNull { it.value }
                    ?.key
                RoutineSuggestion(
                    insulinId = insulinId,
                    typicalUnits = median(group.map { it.units }),
                    sceneId = sceneId,
                    sampleCount = group.size,
                    typicalMinuteOfDay = medianInt(group.map { minuteOfDay(it.administeredAt, zone) }),
                    dayKind = kind,
                )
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
