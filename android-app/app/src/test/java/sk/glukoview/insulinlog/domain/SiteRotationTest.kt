package sk.glukoview.insulinlog.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.temporal.ChronoUnit

class SiteRotationTest {
    @Test
    fun doseSiteLabel_includesKindAndRegion() {
        val label = SiteRotation.doseSiteLabel(SiteKind.IPORT, BodyRegion.ABDOMEN_LU)
        assertTrue(label.contains("iPort"))
        assertTrue(label.contains("Brucho"))
    }

    @Test
    fun activePlacement_latestOpenWins() {
        val older = placement(SiteKind.IPORT, BodyRegion.ABDOMEN_LU, Instant.parse("2026-12-01T10:00:00Z"))
        val newer = placement(SiteKind.IPORT, BodyRegion.ABDOMEN_RU, Instant.parse("2026-12-05T10:00:00Z"))
        val closed = placement(
            SiteKind.IPORT,
            BodyRegion.THIGH_FRONT_L,
            Instant.parse("2026-12-06T10:00:00Z"),
            removed = Instant.parse("2026-12-07T10:00:00Z"),
        )
        val active = SiteRotation.activePlacement(listOf(older, newer, closed), SiteKind.IPORT)
        assertEquals(BodyRegion.ABDOMEN_RU.id, active?.regionId)
    }

    @Test
    fun stats_reuseOkAfterThreshold() {
        val now = Instant.parse("2026-12-12T12:00:00Z")
        val recent = placement(
            SiteKind.CGM,
            BodyRegion.ARM_FRONT_L,
            now.minus(3, ChronoUnit.DAYS),
        )
        val old = placement(
            SiteKind.CGM,
            BodyRegion.ARM_FRONT_R,
            now.minus(20, ChronoUnit.DAYS),
        )
        val stats = SiteRotation.statsForKind(listOf(recent, old), SiteKind.CGM, now)
        val left = stats.first { it.region == BodyRegion.ARM_FRONT_L }
        val right = stats.first { it.region == BodyRegion.ARM_FRONT_R }
        assertFalse(left.reuseOk)
        assertTrue(right.reuseOk)
        assertEquals(14, left.reuseAfterDays)
    }

    @Test
    fun regions_splitFrontAndBack() {
        assertTrue(BodyRegion.onSide(BodySide.FRONT).all { it.side == BodySide.FRONT })
        assertTrue(BodyRegion.onSide(BodySide.BACK).all { it.side == BodySide.BACK })
        assertTrue(BodyRegion.ABDOMEN_LU.side == BodySide.FRONT)
        assertTrue(BodyRegion.BUTTOCK_L.side == BodySide.BACK)
        assertEquals(BodySide.FRONT.labelSk(), "Pred")
        assertEquals(BodySide.BACK.labelSk(), "Zad")
    }

    @Test
    fun active_nullWhenNone() {
        assertNull(SiteRotation.activePlacement(emptyList(), SiteKind.INJECTION))
    }

    private fun placement(
        kind: SiteKind,
        region: BodyRegion,
        at: Instant,
        removed: Instant? = null,
    ) = SitePlacement(
        uuid = "u-$kind-${region.id}-$at",
        kind = kind,
        regionId = region.id,
        placedAt = at,
        removedAt = removed,
    )
}
