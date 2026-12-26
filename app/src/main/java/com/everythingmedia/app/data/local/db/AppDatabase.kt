package com.everythingmedia.app.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        AddonEntity::class,
        RepoEntity::class,
        PluginEntity::class,
        LibraryEntity::class,
        WatchProgressEntity::class,
        DownloadEntity::class,
        WatchlistEntity::class,
        CatalogCacheEntity::class,
    ],
    version = 7,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun addonDao(): AddonDao
    abstract fun repoDao(): RepoDao
    abstract fun pluginDao(): PluginDao
    abstract fun libraryDao(): LibraryDao
    abstract fun watchProgressDao(): WatchProgressDao
    abstract fun downloadDao(): DownloadDao
    abstract fun watchlistDao(): WatchlistDao
    abstract fun catalogCacheDao(): CatalogCacheDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE addons ADD COLUMN baseUrl TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS catalog_cache (" +
                        "addonId TEXT NOT NULL, " +
                        "catalogId TEXT NOT NULL, " +
                        "type TEXT NOT NULL, " +
                        "title TEXT NOT NULL, " +
                        "providerName TEXT NOT NULL, " +
                        "payload TEXT NOT NULL, " +
                        "updatedAt INTEGER NOT NULL, " +
                        "PRIMARY KEY(addonId, catalogId, type))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_cache_addonId ON catalog_cache (addonId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_cache_type ON catalog_cache (type)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_catalog_cache_updatedAt ON catalog_cache (updatedAt)")
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN name TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN poster TEXT")
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN mediaType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN providerId TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN mediaType TEXT")
                db.execSQL("ALTER TABLE downloads ADD COLUMN genres TEXT NOT NULL DEFAULT ''")
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE addons ADD COLUMN manifestJson TEXT NOT NULL DEFAULT ''")
            }
        }

        /** Adds exact raw addon type + adult flag to every saved/browsing surface. */
        val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE library ADD COLUMN rawType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE library ADD COLUMN isAdult INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE watchlist ADD COLUMN rawType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE watchlist ADD COLUMN isAdult INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN rawType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE watch_progress ADD COLUMN isAdult INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE downloads ADD COLUMN rawType TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE downloads ADD COLUMN isAdult INTEGER NOT NULL DEFAULT 0")
            }
        }

        val MIGRATIONS = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
        )
    }
}
