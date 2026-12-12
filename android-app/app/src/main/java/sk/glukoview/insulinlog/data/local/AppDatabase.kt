package sk.glukoview.insulinlog.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        ProfileEntity::class,
        InsulinEntity::class,
        SceneEntity::class,
        InjectionSiteEntity::class,
        DoseEntity::class,
        SettingsEntity::class,
        SyncMetaEntity::class,
        FamilyNoteEntity::class,
        SitePlacementEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun insulins(): InsulinDao
    abstract fun scenes(): SceneDao
    abstract fun injectionSites(): InjectionSiteDao
    abstract fun doses(): DoseDao
    abstract fun settings(): SettingsDao
    abstract fun syncMeta(): SyncMetaDao
    abstract fun familyNotes(): FamilyNoteDao
    abstract fun sitePlacements(): SitePlacementDao

    companion object {
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS family_notes (
                        localId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        key TEXT NOT NULL,
                        title TEXT NOT NULL,
                        carbsSj REAL,
                        carbsGrams REAL,
                        bodyText TEXT,
                        sortOrder INTEGER NOT NULL,
                        updatedAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_family_notes_key ON family_notes(key)",
                )
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS site_placements (
                        localId INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        uuid TEXT NOT NULL,
                        kind TEXT NOT NULL,
                        regionId TEXT NOT NULL,
                        placedAtEpochMs INTEGER NOT NULL,
                        removedAtEpochMs INTEGER,
                        note TEXT,
                        updatedAtEpochMs INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS index_site_placements_uuid ON site_placements(uuid)",
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_site_placements_kind_placedAtEpochMs ON site_placements(kind, placedAtEpochMs)",
                )
            }
        }

        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                "glukoview_insulin.db",
            )
                .addMigrations(MIGRATION_2_3)
                .fallbackToDestructiveMigration()
                .build()
    }
}
