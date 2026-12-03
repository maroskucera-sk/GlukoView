package sk.glukoview.insulinlog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class RoutinePatternsTest {
    private val zone = ZoneId.of("Europe/Bratislava")

    @Test
    fun dayKind_weekdayVsWeekend() {
        assertEquals(DayKind.WEEKDAY, RoutinePatterns.dayKind(LocalDate.of(2026, 11, 30))) // Mon
        assertEquals(DayKind.WEEKEND, RoutinePatterns.dayKind(LocalDate.of(2026, 11, 28))) // Sat
    }

    @Test
    fun minuteDistance_wrapsMidnight() {
        assertEquals(20, RoutinePatterns.minuteDistance(10, 1430)) // 0:10 vs 23:50
        assertEquals(0, RoutinePatterns.minuteDistance(100, 100))
    }

    @Test
    fun suggestions_requireMinSamplesSameWindow() {
        val mondayEvening = ZonedDateTime.of(2026, 12, 1, 18, 0, 0, 0, zone) // Tue actually - use Mon
        // 2026-11-30 is Monday
        val doses = (0 until 4).map { week ->
            dose(
                insulinId = 10,
                units = 12.0,
                at = ZonedDateTime.of(2026, 11, 30, 18, 5, 0, 0, zone)
                    .minusWeeks(week.toLong())
                    .toInstant(),
            )
        } + dose(
            insulinId = 10,
            units = 12.0,
            at = ZonedDateTime.of(2026, 11, 29, 18, 0, 0, 0, zone).toInstant(), // Sunday — ignore
        )

        val at = ZonedDateTime.of(2026, 12, 7, 18, 10, 0, 0, zone).toInstant() // Monday
        val now = ZonedDateTime.of(2026, 12, 7, 18, 15, 0, 0, zone).toInstant()
        val tips = RoutinePatterns.suggestionsForTime(doses, at, zone, now)
        assertEquals(1, tips.size)
        assertEquals(10L, tips.first().insulinId)
        assertEquals(12.0, tips.first().typicalUnits, 0.01)
        assertTrue(tips.first().sampleCount >= 3)
    }

    @Test
    fun missingUsual_whenPastTypicalAndNotLogged() {
        val doses = (0 until 4).map { week ->
            dose(
                insulinId = 7,
                units = 10.0,
                at = ZonedDateTime.of(2026, 11, 24, 21, 30, 0, 0, zone) // Tue weekday
                    .minusWeeks(week.toLong())
                    .toInstant(),
            )
        }
        // Tuesday 22:10 — weekday, past 21:30+grace, no dose today
        val now = ZonedDateTime.of(2026, 12, 1, 22, 10, 0, 0, zone).toInstant()
        val missing = RoutinePatterns.missingUsualDoses(doses, zone, now)
        assertTrue(missing.any { it.insulinId == 7L })
    }

    @Test
    fun missingUsual_suppressedWhenDismissedOrAlreadyLogged() {
        val history = (0 until 4).map { week ->
            dose(
                insulinId = 7,
                units = 10.0,
                at = ZonedDateTime.of(2026, 11, 24, 21, 30, 0, 0, zone)
                    .minusWeeks(week.toLong())
                    .toInstant(),
            )
        }
        val now = ZonedDateTime.of(2026, 12, 1, 22, 10, 0, 0, zone).toInstant()
        val patterns = RoutinePatterns.discoverPatterns(history, zone, now)
        val key = patterns.first { it.insulinId == 7L }.key

        assertTrue(
            RoutinePatterns.missingUsualDoses(history, zone, now, dismissedKeys = setOf(key)).none { it.insulinId == 7L },
        )

        val withToday = history + dose(
            insulinId = 7,
            units = 10.0,
            at = ZonedDateTime.of(2026, 12, 1, 21, 40, 0, 0, zone).toInstant(),
        )
        assertTrue(
            RoutinePatterns.missingUsualDoses(withToday, zone, now).none { it.insulinId == 7L },
        )
    }

    private fun dose(insulinId: Long, units: Double, at: Instant) = DoseRecord(
        uuid = "u-$insulinId-$at",
        profileId = 1,
        insulinId = insulinId,
        sceneId = null,
        units = units,
        administeredAt = at,
        glucoseValue = null,
        glucoseUnit = null,
        glucoseTrend = null,
        carbsSj = null,
        carbsGrams = null,
        injectionSite = null,
        note = null,
    )
}
