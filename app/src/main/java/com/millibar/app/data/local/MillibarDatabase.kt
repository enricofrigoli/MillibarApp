package com.millibar.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        SavedLocationEntity::class,
        CachedForecastEntity::class,
        CachedLiveTelemetryEntity::class,
        ForecastSnapshotEntity::class,
        ObservedGroundTruthEntity::class,
        ModelCalibrationEntity::class,
        StationHourEntity::class,
    ],
    version = 4,
    exportSchema = false,
)
abstract class MillibarDatabase : RoomDatabase() {
    abstract fun locationDao(): LocationDao
    abstract fun forecastCacheDao(): ForecastCacheDao
    abstract fun liveTelemetryCacheDao(): LiveTelemetryCacheDao
    abstract fun snapshotDao(): SnapshotDao
    abstract fun groundTruthDao(): GroundTruthDao
    abstract fun calibrationDao(): CalibrationDao
    abstract fun stationHourDao(): StationHourDao

    companion object {
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_forecasts ADD COLUMN minutely15Json TEXT")
                db.execSQL("ALTER TABLE cached_forecasts ADD COLUMN previousRunsJson TEXT")
                db.execSQL("ALTER TABLE cached_forecasts ADD COLUMN regionalContextJson TEXT")
            }
        }

        /** The on-device station archive for the station checks (domain/trust). Nothing existing changes. */
        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `station_hours` (`station` TEXT NOT NULL, `variable` TEXT NOT NULL, `day` INTEGER NOT NULL, " +
                        "`hours` BLOB NOT NULL, PRIMARY KEY(`station`, `variable`, `day`))",
                )
            }
        }

        fun build(context: Context): MillibarDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                MillibarDatabase::class.java,
                "millibar.db",
            )
                .addMigrations(MIGRATION_2_3, MIGRATION_3_4)
                .build()
    }
}
