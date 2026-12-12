package sk.glukoview.insulinlog.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import sk.glukoview.insulinlog.data.local.AppDatabase
import sk.glukoview.insulinlog.data.local.FamilyNoteEntity
import sk.glukoview.insulinlog.domain.FamilyNote
import sk.glukoview.insulinlog.domain.FamilyNoteSeeds
import java.time.Instant

class FamilyNotesRepository(private val db: AppDatabase) {
    fun observeNotes(): Flow<List<FamilyNote>> =
        db.familyNotes().observeAll().map { list -> list.map { it.toDomain() } }

    suspend fun ensureSeeded() {
        if (db.familyNotes().count() > 0) return
        val now = Instant.now().toEpochMilli()
        db.familyNotes().upsertAll(
            FamilyNoteSeeds.defaults.map {
                FamilyNoteEntity(
                    key = it.key,
                    title = it.title,
                    carbsSj = it.carbsSj,
                    carbsGrams = it.carbsGrams,
                    bodyText = it.bodyText,
                    sortOrder = it.sortOrder,
                    updatedAtEpochMs = now,
                )
            },
        )
    }

    suspend fun save(note: FamilyNote) {
        db.familyNotes().upsert(
            FamilyNoteEntity(
                localId = note.localId,
                key = note.key,
                title = note.title.trim().ifBlank { "Poznámka" },
                carbsSj = note.carbsSj,
                carbsGrams = note.carbsGrams,
                bodyText = note.bodyText?.trim()?.ifBlank { null },
                sortOrder = note.sortOrder,
                updatedAtEpochMs = Instant.now().toEpochMilli(),
            ),
        )
    }

    suspend fun delete(localId: Long) {
        if (localId > 0) db.familyNotes().deleteById(localId)
    }

    suspend fun getAll(): List<FamilyNote> =
        db.familyNotes().getAll().map { it.toDomain() }

    private fun FamilyNoteEntity.toDomain() = FamilyNote(
        localId = localId,
        key = key,
        title = title,
        carbsSj = carbsSj,
        carbsGrams = carbsGrams,
        bodyText = bodyText,
        sortOrder = sortOrder,
        updatedAt = Instant.ofEpochMilli(updatedAtEpochMs),
    )
}
