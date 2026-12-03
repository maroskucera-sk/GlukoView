package sk.glukoview.insulinlog.domain

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class GlucoseDropHintsTest {
    private val zone = ZoneId.of("Europe/Bratislava")

    @Test
    fun findsDropWithoutBolus() {
        val t0 = ZonedDateTime.of(2026, 12, 3, 10, 0, 0, 0, zone)
        val now = t0.plusMinutes(50).toInstant()
        val glucose = listOf(
            reading(t0, 9.0),
            reading(t0.plusMinutes(5), 8.5),
            reading(t0.plusMinutes(20), 6.0),
            reading(t0.plusMinutes(30), 5.5),
        )
        val hint = GlucoseDropHints.findUnloggedRapidDrop(
            glucose = glucose,
            doses = emptyList(),
            insulins = emptyMap(),
            unit = GlucoseUnit.MMOL,
            now = now,
        )
        assertNotNull(hint)
    }

    @Test
    fun suppressedWhenBolusNearby() {
        val t0 = ZonedDateTime.of(2026, 12, 3, 10, 0, 0, 0, zone)
        val now = t0.plusMinutes(50).toInstant()
        val glucose = listOf(
            reading(t0, 9.0),
            reading(t0.plusMinutes(25), 5.5),
        )
        val insulin = InsulinType(
            id = 1,
            name = "Fiasp",
            category = InsulinCategory.BOLUS,
            colorHex = "#D84315",
            durationHours = 4.0,
            sortOrder = 0,
            isArchived = false,
        )
        val doses = listOf(
            DoseRecord(
                uuid = "b1",
                profileId = 1,
                insulinId = 1,
                sceneId = null,
                units = 3.0,
                administeredAt = t0.plusMinutes(10).toInstant(),
                glucoseValue = null,
                glucoseUnit = null,
                glucoseTrend = null,
                carbsSj = null,
                carbsGrams = null,
                injectionSite = null,
                note = null,
            ),
        )
        val hint = GlucoseDropHints.findUnloggedRapidDrop(
            glucose = glucose,
            doses = doses,
            insulins = mapOf(1L to insulin),
            unit = GlucoseUnit.MMOL,
            now = now,
        )
        assertNull(hint)
    }

    private fun reading(at: ZonedDateTime, mmol: Double) = NightscoutReading(
        sgvMgdl = GlucoseUnits.convert(mmol, GlucoseUnit.MMOL, GlucoseUnit.MGDL),
        trend = GlucoseTrend.FLAT,
        date = at.toInstant(),
        directionRaw = null,
    )
}
