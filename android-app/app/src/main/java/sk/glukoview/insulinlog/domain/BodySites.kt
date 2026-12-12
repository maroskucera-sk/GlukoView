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

/** Predná / zadná strana tela — ako AAPS Site Rotation (Front / Back). */
enum class BodySide {
    FRONT,
    BACK;

    fun labelSk(): String = when (this) {
        FRONT -> "Pred"
        BACK -> "Zad"
    }
}

/** Hrubá zóna tela — pre vizuálnu mapu. */
enum class BodyZone {
    ABDOMEN,
    THIGH,
    ARM,
    BUTTOCK,
    LOWER_BACK,
}

/**
 * Stabilné regióny (AAPS-štýl: Pred / Zad).
 * id ide do DB / dose.injectionSite label sa skladá z kind + label.
 * Súradnice sú relatívne (0–1) na siluete danej strany.
 */
enum class BodyRegion(
    val id: String,
    val labelSk: String,
    val zone: BodyZone,
    val side: BodySide,
    val mapX: Float,
    val mapY: Float,
) {
    // —— Pred —— (ľavá strana diagramu = pacientova ľavá)
    ABDOMEN_LU("abdomen_lu", "Brucho ľavé horné", BodyZone.ABDOMEN, BodySide.FRONT, 0.42f, 0.40f),
    ABDOMEN_RU("abdomen_ru", "Brucho pravé horné", BodyZone.ABDOMEN, BodySide.FRONT, 0.58f, 0.40f),
    ABDOMEN_LL("abdomen_ll", "Brucho ľavé dolné", BodyZone.ABDOMEN, BodySide.FRONT, 0.42f, 0.50f),
    ABDOMEN_RL("abdomen_rl", "Brucho pravé dolné", BodyZone.ABDOMEN, BodySide.FRONT, 0.58f, 0.50f),
    // Deltoid / horná časť ramena (nie predlaktie)
    ARM_FRONT_L("arm_l", "Rameno predné ľavé", BodyZone.ARM, BodySide.FRONT, 0.24f, 0.24f),
    ARM_FRONT_R("arm_r", "Rameno predné pravé", BodyZone.ARM, BodySide.FRONT, 0.76f, 0.24f),
    THIGH_FRONT_L("thigh_l", "Stehno predné ľavé", BodyZone.THIGH, BodySide.FRONT, 0.40f, 0.70f),
    THIGH_FRONT_R("thigh_r", "Stehno predné pravé", BodyZone.THIGH, BodySide.FRONT, 0.60f, 0.70f),

    // —— Zad ——
    LOWER_BACK_L("lower_back_l", "Driek ľavý", BodyZone.LOWER_BACK, BodySide.BACK, 0.42f, 0.42f),
    LOWER_BACK_R("lower_back_r", "Driek pravý", BodyZone.LOWER_BACK, BodySide.BACK, 0.58f, 0.42f),
    BUTTOCK_L("buttock_l", "Zadok ľavý", BodyZone.BUTTOCK, BodySide.BACK, 0.41f, 0.55f),
    BUTTOCK_R("buttock_r", "Zadok pravý", BodyZone.BUTTOCK, BodySide.BACK, 0.59f, 0.55f),
    ARM_BACK_L("arm_back_l", "Rameno zadné ľavé", BodyZone.ARM, BodySide.BACK, 0.24f, 0.24f),
    ARM_BACK_R("arm_back_r", "Rameno zadné pravé", BodyZone.ARM, BodySide.BACK, 0.76f, 0.24f),
    THIGH_BACK_L("thigh_back_l", "Stehno zadné ľavé", BodyZone.THIGH, BodySide.BACK, 0.40f, 0.70f),
    THIGH_BACK_R("thigh_back_r", "Stehno zadné pravé", BodyZone.THIGH, BodySide.BACK, 0.60f, 0.70f);

    companion object {
        fun fromId(id: String?): BodyRegion? =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) }

        fun onSide(side: BodySide): List<BodyRegion> =
            entries.filter { it.side == side }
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
                val side = it.region?.side?.labelSk()?.let { s -> " · $s" }.orEmpty()
                lines += "  aktuálne: ${it.displayLabel()}$side (od ${it.placedAt})"
            }
            for (s in stats) {
                val days = s.daysSinceLast?.let { "${it}d" } ?: "—"
                val reuse = if (s.reuseOk) "OK znova" else "ešte počkať"
                lines += "  ${s.region.side.labelSk()} · ${s.region.labelSk}: pred $days · ${s.placementCount}× · $reuse (≥${s.reuseAfterDays}d)"
            }
        }
        return lines
    }
}
