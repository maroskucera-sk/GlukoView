package sk.glukoview.insulinlog.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ProfileDao {
    @Query("SELECT * FROM profiles WHERE isActive = 1 ORDER BY sortOrder, id")
    fun observeActive(): Flow<List<ProfileEntity>>

    @Query("SELECT * FROM profiles ORDER BY sortOrder, id")
    suspend fun getAll(): List<ProfileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ProfileEntity>)
}

@Dao
interface InsulinDao {
    @Query("SELECT * FROM insulins WHERE isArchived = 0 ORDER BY sortOrder, id")
    fun observeActive(): Flow<List<InsulinEntity>>

    @Query("SELECT * FROM insulins ORDER BY sortOrder, id")
    fun observeAll(): Flow<List<InsulinEntity>>

    @Query("SELECT * FROM insulins ORDER BY sortOrder, id")
    suspend fun getAll(): List<InsulinEntity>

    @Query("SELECT * FROM insulins WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): InsulinEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<InsulinEntity>)
}

@Dao
interface SceneDao {
    @Query("SELECT * FROM scenes WHERE isArchived = 0 ORDER BY sortOrder, id")
    fun observeActive(): Flow<List<SceneEntity>>

    @Query("SELECT * FROM scenes ORDER BY sortOrder, id")
    fun observeAll(): Flow<List<SceneEntity>>

    @Query("SELECT * FROM scenes ORDER BY sortOrder, id")
    suspend fun getAll(): List<SceneEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<SceneEntity>)
}

@Dao
interface InjectionSiteDao {
    @Query("SELECT * FROM injection_sites WHERE isArchived = 0 ORDER BY sortOrder, id")
    fun observeActive(): Flow<List<InjectionSiteEntity>>

    @Query("SELECT * FROM injection_sites ORDER BY sortOrder, id")
    fun observeAll(): Flow<List<InjectionSiteEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<InjectionSiteEntity>)
}

@Dao
interface DoseDao {
    @Query(
        """
        SELECT * FROM doses
        WHERE deletedAtEpochMs IS NULL
          AND administeredAtEpochMs >= :fromMs
          AND administeredAtEpochMs < :toMs
        ORDER BY administeredAtEpochMs DESC
        """,
    )
    fun observeBetween(fromMs: Long, toMs: Long): Flow<List<DoseEntity>>

    @Query(
        """
        SELECT * FROM doses
        WHERE deletedAtEpochMs IS NULL
        ORDER BY administeredAtEpochMs DESC
        LIMIT :limit
        """,
    )
    fun observeRecent(limit: Int = 200): Flow<List<DoseEntity>>

    @Query("SELECT * FROM doses WHERE uuid = :uuid LIMIT 1")
    suspend fun getByUuid(uuid: String): DoseEntity?

    @Query(
        """
        SELECT * FROM doses
        WHERE deletedAtEpochMs IS NULL
          AND administeredAtEpochMs >= :fromMs
          AND administeredAtEpochMs < :toMs
        ORDER BY administeredAtEpochMs ASC
        """,
    )
    suspend fun listBetween(fromMs: Long, toMs: Long): List<DoseEntity>

    @Query("SELECT * FROM doses WHERE syncPending = 1")
    suspend fun getPending(): List<DoseEntity>

    @Query(
        """
        SELECT * FROM doses
        WHERE deletedAtEpochMs IS NULL
        ORDER BY administeredAtEpochMs DESC
        LIMIT 1
        """,
    )
    fun observeLatest(): Flow<DoseEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: DoseEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<DoseEntity>)

    @Query("UPDATE doses SET syncPending = 0, serverId = :serverId, updatedAtEpochMs = :updatedAt WHERE uuid = :uuid")
    suspend fun markSynced(uuid: String, serverId: Long?, updatedAt: Long)
}

@Dao
interface SettingsDao {
    @Query("SELECT * FROM family_settings WHERE id = 1 LIMIT 1")
    fun observe(): Flow<SettingsEntity?>

    @Query("SELECT * FROM family_settings WHERE id = 1 LIMIT 1")
    suspend fun get(): SettingsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SettingsEntity)
}

@Dao
interface SyncMetaDao {
    @Query("SELECT * FROM sync_meta WHERE id = 1 LIMIT 1")
    suspend fun get(): SyncMetaEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SyncMetaEntity)
}

@Dao
interface FamilyNoteDao {
    @Query("SELECT * FROM family_notes ORDER BY sortOrder, localId")
    fun observeAll(): Flow<List<FamilyNoteEntity>>

    @Query("SELECT * FROM family_notes ORDER BY sortOrder, localId")
    suspend fun getAll(): List<FamilyNoteEntity>

    @Query("SELECT COUNT(*) FROM family_notes")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: FamilyNoteEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<FamilyNoteEntity>)

    @Query("DELETE FROM family_notes WHERE localId = :id")
    suspend fun deleteById(id: Long)
}

@Dao
interface SitePlacementDao {
    @Query("SELECT * FROM site_placements ORDER BY placedAtEpochMs DESC")
    fun observeAll(): Flow<List<SitePlacementEntity>>

    @Query("SELECT * FROM site_placements ORDER BY placedAtEpochMs DESC")
    suspend fun getAll(): List<SitePlacementEntity>

    @Query(
        """
        SELECT * FROM site_placements
        WHERE kind = :kind AND removedAtEpochMs IS NULL
        ORDER BY placedAtEpochMs DESC
        LIMIT 1
        """,
    )
    fun observeActive(kind: String): Flow<SitePlacementEntity?>

    @Query("SELECT * FROM site_placements WHERE uuid = :uuid LIMIT 1")
    suspend fun getByUuid(uuid: String): SitePlacementEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: SitePlacementEntity): Long

    @Query(
        """
        UPDATE site_placements
        SET removedAtEpochMs = :removedAt, updatedAtEpochMs = :updatedAt
        WHERE kind = :kind AND removedAtEpochMs IS NULL
        """,
    )
    suspend fun closeActive(kind: String, removedAt: Long, updatedAt: Long)
}
