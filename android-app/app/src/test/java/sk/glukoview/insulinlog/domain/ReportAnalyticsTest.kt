package sk.glukoview.insulinlog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ReportAnalyticsTest {
    private val zone = ZoneId.of("Europe/Bratislava")

    @Test
    fun hypoEpisodes_groupsConsecutiveLows() {
        val base = ZonedDateTime.of(2026, 12, 1, 2, 0, 0, 0, zone)
        val glucose = listOf(
            reading(base, 3.2),
            reading(base.plusMinutes(5), 3.0),
            reading(base.plusMinutes(10), 3.4),
            reading(base.plusHours(3), 5.5),
            reading(base.plusHours(4), 2.9),
        )
        val episodes = ReportAnalytics.hypoEpisodes(glucose, GlucoseUnit.MMOL)
        assertEquals(2, episodes.size)
        assertTrue(episodes.all { it.nadirValue < 3.9 })
        assertTrue(episodes[0].startedAt.isBefore(episodes[1].startedAt))
    }

    @Test
    fun dailyRows_includeTirAndInsulin() {
        val day = ZonedDateTime.of(2026, 12, 1, 12, 0, 0, 0, zone)
        val glucose = listOf(
            reading(day, 5.0),
            reading(day.plusHours(1), 11.0),
            reading(day.plusHours(2), 4.0),
        )
        val insulin = InsulinType(
            id = 1,
            name = "NovoRapid",
            category = InsulinCategory.BOLUS,
            colorHex = "#D84315",
            durationHours = 4.0,
            sortOrder = 0,
            isArchived = false,
        )

        val doses = listOf(
            DoseRecord(
                uuid = "a",
                profileId = 1,
                insulinId = 1,
                sceneId = null,
                units = 4.0,
                administeredAt = day.toInstant(),
                glucoseValue = null,
                glucoseUnit = null,
                glucoseTrend = null,
                carbsSj = null,
                carbsGrams = null,
                injectionSite = null,
                note = null,
            ),
        )
        val rows = ReportAnalytics.dailyRows(glucose, doses, mapOf(1L to insulin), GlucoseUnit.MMOL, zone)
        assertEquals(1, rows.size)
        assertEquals(4.0, rows.first().bolusTotal, 0.01)
        assertTrue(rows.first().tirPct != null && rows.first().tirPct!! > 0)
    }

    private fun reading(at: ZonedDateTime, mmol: Double): NightscoutReading {
        val mgdl = GlucoseUnits.convert(mmol, GlucoseUnit.MMOL, GlucoseUnit.MGDL)
        return NightscoutReading(
            sgvMgdl = mgdl,
            trend = GlucoseTrend.FLAT,
            date = at.toInstant(),
            directionRaw = null,
        )

    }
}
