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
    ],
    version = 3,
    exportSchema = false,
)
abstract class MillibarDatabase : RoomDatabase() {
    abstract fun locationDao(): LocationDao
    abstract fun forecastCacheDao(): ForecastCacheDao
    abstract fun liveTelemetryCacheDao(): LiveTelemetryCacheDao
    abstract fun snapshotDao(): SnapshotDao
    abstract fun groundTruthDao(): GroundTruthDao
    abstract fun calibrationDao(): CalibrationDao

    companion object {
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE cached_forecasts ADD COLUMN minutely15Json TEXT")
                db.execSQL("ALTER TABLE cached_forecasts ADD COLUMN previousRunsJson TEXT")
                db.execSQL("ALTER TABLE cached_forecasts ADD COLUMN regionalContextJson TEXT")
            }
        }

        fun build(context: Context): MillibarDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                MillibarDatabase::class.java,
                "millibar.db",
            )
                .addMigrations(MIGRATION_2_3)
                .build()
    }
}
