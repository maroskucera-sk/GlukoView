package sk.glukoview.insulinlog.domain

import java.time.Duration
import java.time.Instant

/** Typ miesta na mape tela (iPort / pero / CGM senzor). */
enum class SiteKind {
    IPORT,
    INJECTION,
    CGM;

    fun labelSk(): String = when (this) {
        IPORT -> "iPort"
        INJECTION -> "Vpich / pero"
        CGM -> "CGM senzor"
    }

    fun toStorage(): String = name.lowercase()

    companion object {
        fun fromStorage(value: String?): SiteKind =
            when (value?.lowercase()) {
                "iport" -> IPORT
                "cgm" -> CGM
                else -> INJECTION
            }
    }
}

/** Hrubá zóna tela — pre vizuálnu mapu. */
enum class BodyZone {
    ABDOMEN,
    THIGH,
    ARM,
    BUTTOCK,
}

/**
 * Stabilné regióny (AAPS-štýl rotácia).
 * id ide do DB / dose.injectionSite label sa skladá z kind + label.
 */
enum class BodyRegion(
    val id: String,
    val labelSk: String,
    val zone: BodyZone,
    /** Relatívne súradnice na mape (0–1, front silueta). */
    val mapX: Float,
    val mapY: Float,
) {
    ABDOMEN_LU("abdomen_lu", "Brucho ľavé horné", BodyZone.ABDOMEN, 0.38f, 0.38f),
    ABDOMEN_RU("abdomen_ru", "Brucho pravé horné", BodyZone.ABDOMEN, 0.62f, 0.38f),
    ABDOMEN_LL("abdomen_ll", "Brucho ľavé dolné", BodyZone.ABDOMEN, 0.38f, 0.48f),
    ABDOMEN_RL("abdomen_rl", "Brucho pravé dolné", BodyZone.ABDOMEN, 0.62f, 0.48f),
    THIGH_L("thigh_l", "Stehno ľavé", BodyZone.THIGH, 0.40f, 0.72f),
    THIGH_R("thigh_r", "Stehno pravé", BodyZone.THIGH, 0.60f, 0.72f),
    ARM_L("arm_l", "Rameno ľavé", BodyZone.ARM, 0.18f, 0.32f),
    ARM_R("arm_r", "Rameno pravé", BodyZone.ARM, 0.82f, 0.32f),
    BUTTOCK_L("buttock_l", "Zadok ľavý", BodyZone.BUTTOCK, 0.40f, 0.58f),
    BUTTOCK_R("buttock_r", "Zadok pravý", BodyZone.BUTTOCK, 0.60f, 0.58f);

    companion object {
        fun fromId(id: String?): BodyRegion? =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }
    }
}

data class SitePlacement(
    val localId: Long = 0,
    val uuid: String,
    val kind: SiteKind,
    val regionId: String,
    val placedAt: Instant,
    val removedAt: Instant? = null,
    val note: String? = null,
    val updatedAt: Instant = Instant.now(),
) {
    val region: BodyRegion? get() = BodyRegion.fromId(regionId)
    val isActive: Boolean get() = removedAt == null

    fun displayLabel(): String {
        val regionLabel = region?.labelSk ?: regionId
        return "${kind.labelSk()} · $regionLabel"
    }
}

data class SiteRegionStats(
    val region: BodyRegion,
    val kind: SiteKind,
    val lastPlacedAt: Instant?,
    val placementCount: Int,
    val daysSinceLast: Long?,
    val reuseOk: Boolean,
    val reuseAfterDays: Long,
)

/**
 * Soft rotácia — nie lekársky predpis.
 * iPort typicky pár dní; CGM ~10–14 dní; vpichy striedať.
 */
object SiteRotation {
    fun reuseAfterDays(kind: SiteKind): Long = when (kind) {
        SiteKind.IPORT -> 7
        SiteKind.INJECTION -> 3
        SiteKind.CGM -> 14
    }

    fun doseSiteLabel(kind: SiteKind, region: BodyRegion): String =
        "${kind.labelSk()} · ${region.labelSk}"

    fun activePlacement(placements: List<SitePlacement>, kind: SiteKind): SitePlacement? =
        placements
            .filter { it.kind == kind && it.isActive }
            .maxByOrNull { it.placedAt }

    fun statsForKind(
        placements: List<SitePlacement>,
        kind: SiteKind,
        now: Instant = Instant.now(),
    ): List<SiteRegionStats> {
        val reuse = reuseAfterDays(kind)
        val ofKind = placements.filter { it.kind == kind }
        return BodyRegion.entries.map { region ->
            val hits = ofKind.filter { it.regionId == region.id }
            val last = hits.maxByOrNull { it.placedAt }?.placedAt
            val days = last?.let { Duration.between(it, now).toDays().coerceAtLeast(0) }
            SiteRegionStats(
                region = region,
                kind = kind,
                lastPlacedAt = last,
                placementCount = hits.size,
                daysSinceLast = days,
                reuseOk = days == null || days >= reuse,
                reuseAfterDays = reuse,
            )
        }.sortedWith(
            compareByDescending<SiteRegionStats> { it.lastPlacedAt != null }
                .thenBy { it.daysSinceLast ?: Long.MAX_VALUE },
        )
    }

    fun exportSummary(
        placements: List<SitePlacement>,
        now: Instant = Instant.now(),
    ): List<String> {
        val lines = mutableListOf<String>()
        for (kind in SiteKind.entries) {
            val active = activePlacement(placements, kind)
            val stats = statsForKind(placements, kind, now)
                .filter { it.placementCount > 0 }
                .take(6)
            if (active == null && stats.isEmpty()) continue
            lines += "${kind.labelSk()}:"
            active?.let {
                lines += "  aktuálne: ${it.displayLabel()} (od ${it.placedAt})"
            }
            for (s in stats) {
                val days = s.daysSinceLast?.let { "${it}d" } ?: "—"
                val reuse = if (s.reuseOk) "OK znova" else "ešte počkať"
                lines += "  ${s.region.labelSk}: naposledy pred $days · ${s.placementCount}× · $reuse (≥${s.reuseAfterDays}d)"
            }
        }
        return lines
    }
}
