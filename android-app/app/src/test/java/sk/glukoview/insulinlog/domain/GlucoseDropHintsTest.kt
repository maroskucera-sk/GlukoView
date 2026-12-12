package sk.glukoview.insulinlog.domain

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class GlucoseDropHintsTest {
    private val zone = ZoneId.of("Europe/Bratislava")
    private val fiasp = InsulinType(
        id = 1,
        name = "Fiasp",
        category = InsulinCategory.BOLUS,
        colorHex = "#D84315",
        durationHours = 4.0,
        sortOrder = 0,
        isArchived = false,
    )
    private val tresiba = InsulinType(
        id = 2,
        name = "Tresiba",
        category = InsulinCategory.BASAL,
        colorHex = "#1565C0",
        durationHours = 42.0,
        sortOrder = 1,
        isArchived = false,
    )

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
        val doses = listOf(
            dose(1, t0.plusMinutes(10).toInstant()),
        )
        val hint = GlucoseDropHints.findUnloggedRapidDrop(
            glucose = glucose,
            doses = doses,
            insulins = mapOf(1L to fiasp),
            unit = GlucoseUnit.MMOL,
            now = now,
        )
        assertNull(hint)
    }

    @Test
    fun suppressed45MinAfterBolus_userBug() {
        // Inzulín 14:00 → očakávaný pokles okolo 14:45 nesmie spustiť tip.
        val doseAt = ZonedDateTime.of(2026, 12, 3, 14, 0, 0, 0, zone)
        val now = doseAt.plusMinutes(45).toInstant()
        val glucose = listOf(
            reading(doseAt.plusMinutes(5), 10.0),
            reading(doseAt.plusMinutes(15), 9.2),
            reading(doseAt.plusMinutes(30), 7.5),
            reading(doseAt.plusMinutes(45), 6.5),
        )
        val hint = GlucoseDropHints.findUnloggedRapidDrop(
            glucose = glucose,
            doses = listOf(dose(1, doseAt.toInstant())),
            insulins = mapOf(1L to fiasp),
            unit = GlucoseUnit.MMOL,
            now = now,
        )
        assertNull("expected drop after logged bolus must not prompt", hint)
    }

    @Test
    fun suppressedTwoHoursAfterBolus() {
        val doseAt = ZonedDateTime.of(2026, 12, 3, 12, 0, 0, 0, zone)
        val now = doseAt.plusHours(2).plusMinutes(10).toInstant()
        val dropStart = doseAt.plusHours(1).plusMinutes(40)
        val glucose = listOf(
            reading(dropStart, 9.5),
            reading(dropStart.plusMinutes(20), 6.8),
        )
        val hint = GlucoseDropHints.findUnloggedRapidDrop(
            glucose = glucose,
            doses = listOf(dose(1, doseAt.toInstant())),
            insulins = mapOf(1L to fiasp),
            unit = GlucoseUnit.MMOL,
            now = now,
        )
        assertNull(hint)
    }

    @Test
    fun basalDoesNotSuppress() {
        val t0 = ZonedDateTime.of(2026, 12, 3, 10, 0, 0, 0, zone)
        val now = t0.plusMinutes(40).toInstant()
        val glucose = listOf(
            reading(t0, 9.0),
            reading(t0.plusMinutes(25), 5.5),
        )
        val hint = GlucoseDropHints.findUnloggedRapidDrop(
            glucose = glucose,
            doses = listOf(dose(2, t0.plusMinutes(5).toInstant())),
            insulins = mapOf(2L to tresiba),
            unit = GlucoseUnit.MMOL,
            now = now,
        )
        assertNotNull(hint)
    }

    @Test
    fun stillPromptsWhenDropBeforeAnyBolus() {
        val t0 = ZonedDateTime.of(2026, 12, 3, 10, 0, 0, 0, zone)
        val now = t0.plusHours(3).toInstant()
        val glucose = listOf(
            reading(t0, 9.0),
            reading(t0.plusMinutes(20), 5.8),
        )
        // Bolus až o 2.5 h neskôr — pokles nevysvetľuje.
        val hint = GlucoseDropHints.findUnloggedRapidDrop(
            glucose = glucose,
            doses = listOf(dose(1, t0.plusMinutes(150).toInstant())),
            insulins = mapOf(1L to fiasp),
            unit = GlucoseUnit.MMOL,
            now = now,
        )
        assertNotNull(hint)
    }

    @Test
    fun doseExplainsDrop_overlapLogic() {
        val doseAt = ZonedDateTime.of(2026, 12, 3, 14, 0, 0, 0, zone).toInstant()
        val from = ZonedDateTime.of(2026, 12, 3, 14, 20, 0, 0, zone).toInstant()
        val to = ZonedDateTime.of(2026, 12, 3, 14, 45, 0, 0, zone).toInstant()
        assertTrue(
            GlucoseDropHints.doseExplainsDrop(
                doseAt = doseAt,
                dropFrom = from,
                dropTo = to,
                coverageMinutes = 180,
            ),
        )
    }

    private fun dose(insulinId: Long, at: java.time.Instant) = DoseRecord(
        uuid = "d-$insulinId-$at",
        profileId = 1,
        insulinId = insulinId,
        sceneId = null,
        units = 3.0,
        administeredAt = at,
        glucoseValue = null,
        glucoseUnit = null,
        glucoseTrend = null,
        carbsSj = null,
        carbsGrams = null,
        injectionSite = null,
        note = null,
    )

    private fun reading(at: ZonedDateTime, mmol: Double) = NightscoutReading(
        sgvMgdl = GlucoseUnits.convert(mmol, GlucoseUnit.MMOL, GlucoseUnit.MGDL),
        trend = GlucoseTrend.FLAT,
        date = at.toInstant(),
        directionRaw = null,
    )
}
