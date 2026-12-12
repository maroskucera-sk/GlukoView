package sk.glukoview.insulinlog.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import sk.glukoview.insulinlog.data.local.AppDatabase
import sk.glukoview.insulinlog.data.local.SitePlacementEntity
import sk.glukoview.insulinlog.domain.BodyRegion
import sk.glukoview.insulinlog.domain.SiteKind
import sk.glukoview.insulinlog.domain.SitePlacement
import sk.glukoview.insulinlog.domain.SiteRotation
import java.time.Instant
import java.util.UUID

class SitePlacementRepository(
    private val db: AppDatabase,
    private val catalogRepository: CatalogRepository,
) {
    fun observePlacements(): Flow<List<SitePlacement>> =
        db.sitePlacements().observeAll().map { list -> list.map { it.toDomain() } }

    fun observeActiveIport(): Flow<SitePlacement?> =
        db.sitePlacements().observeActive(SiteKind.IPORT.toStorage()).map { it?.toDomain() }

    suspend fun getAll(): List<SitePlacement> =
        db.sitePlacements().getAll().map { it.toDomain() }

    /**
     * Označí nové miesto. Predchádzajúce aktívne rovnakého typu uzavrie.
     * Pri iPort nastaví aj family currentInjectionSite → prefill do dávky.
     */
    suspend fun place(
        kind: SiteKind,
        region: BodyRegion,
        placedAt: Instant = Instant.now(),
        note: String? = null,
        setAsCurrentDoseSite: Boolean = kind == SiteKind.IPORT,
    ): SitePlacement {
        val nowMs = Instant.now().toEpochMilli()
        db.sitePlacements().closeActive(kind.toStorage(), placedAt.toEpochMilli(), nowMs)
        val entity = SitePlacementEntity(
            uuid = UUID.randomUUID().toString(),
            kind = kind.toStorage(),
            regionId = region.id,
            placedAtEpochMs = placedAt.toEpochMilli(),
            removedAtEpochMs = null,
            note = note?.trim()?.ifBlank { null },
            updatedAtEpochMs = nowMs,
        )
        val id = db.sitePlacements().upsert(entity)
        val placed = entity.copy(localId = id).toDomain()
        if (setAsCurrentDoseSite) {
            catalogRepository.setCurrentInjectionSite(SiteRotation.doseSiteLabel(kind, region))
        }
        return placed
    }

    suspend fun removeActive(kind: SiteKind, at: Instant = Instant.now()) {
        val nowMs = Instant.now().toEpochMilli()
        db.sitePlacements().closeActive(kind.toStorage(), at.toEpochMilli(), nowMs)
        if (kind == SiteKind.IPORT) {
            catalogRepository.setCurrentInjectionSite(null)
        }
    }

    private fun SitePlacementEntity.toDomain() = SitePlacement(
        localId = localId,
        uuid = uuid,
        kind = SiteKind.fromStorage(kind),
        regionId = regionId,
        placedAt = Instant.ofEpochMilli(placedAtEpochMs),
        removedAt = removedAtEpochMs?.let { Instant.ofEpochMilli(it) },
        note = note,
        updatedAt = Instant.ofEpochMilli(updatedAtEpochMs),
    )
}
