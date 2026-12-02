package com.millibar.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationDao {
    @Query("SELECT * FROM saved_locations ORDER BY isPrimary DESC, id ASC")
    fun observeAll(): Flow<List<SavedLocationEntity>>

    @Query("SELECT * FROM saved_locations ORDER BY isPrimary DESC, id ASC")
    suspend fun getAll(): List<SavedLocationEntity>

    @Query("SELECT * FROM saved_locations WHERE id = :id")
    suspend fun getById(id: Long): SavedLocationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: SavedLocationEntity): Long

    @Update
    suspend fun update(entity: SavedLocationEntity)

    @Query("DELETE FROM saved_locations WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE saved_locations SET isPrimary = (id = :primaryId)")
    suspend fun setPrimary(primaryId: Long)

    @Query("DELETE FROM saved_locations")
    suspend fun deleteAll()
}

@Dao
interface ForecastCacheDao {
    @Query("SELECT * FROM cached_forecasts WHERE locationId = :locationId")
    suspend fun get(locationId: Long): CachedForecastEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedForecastEntity)

    @Query("DELETE FROM cached_forecasts WHERE locationId = :locationId")
    suspend fun delete(locationId: Long)

    @Query("DELETE FROM cached_forecasts")
    suspend fun deleteAll()
}

@Dao
interface LiveTelemetryCacheDao {
    @Query("SELECT * FROM cached_live_telemetry WHERE locationId = :locationId")
    suspend fun get(locationId: Long): CachedLiveTelemetryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CachedLiveTelemetryEntity)

    @Query("DELETE FROM cached_live_telemetry WHERE locationId = :locationId")
    suspend fun delete(locationId: Long)

    @Query("DELETE FROM cached_live_telemetry")
    suspend fun deleteAll()
}

@Dao
interface SnapshotDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(snapshots: List<ForecastSnapshotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(snapshots: List<ForecastSnapshotEntity>)

    @Query("SELECT * FROM forecast_snapshots WHERE locationId = :locationId")
    suspend fun getAllForLocation(locationId: Long): List<ForecastSnapshotEntity>

    @Query(
        """
        SELECT * FROM forecast_snapshots
        WHERE locationId = :locationId
          AND verified = 0
          AND targetEpochHour <= :maxTargetEpochHour
          AND targetEpochHour >= :minTargetEpochHour
        ORDER BY targetEpochHour ASC
        """,
    )
    suspend fun getMaturedUnverified(
        locationId: Long,
        minTargetEpochHour: Long,
        maxTargetEpochHour: Long,
    ): List<ForecastSnapshotEntity>

    @Query(
        """
        SELECT COUNT(*) FROM forecast_snapshots
        WHERE locationId = :locationId
          AND verified = 0
          AND targetEpochHour <= :maxTargetEpochHour
        """,
    )
    suspend fun countMaturedUnverified(
        locationId: Long,
        maxTargetEpochHour: Long,
    ): Int

    @Query(
        """
        UPDATE forecast_snapshots
        SET verified = 1
        WHERE locationId = :locationId
          AND modelId = :modelId
          AND targetEpochHour = :targetEpochHour
          AND leadBucketHours = :leadBucketHours
        """,
    )
    suspend fun markVerified(
        locationId: Long,
        modelId: String,
        targetEpochHour: Long,
        leadBucketHours: Int,
    )

    @Query("SELECT COUNT(*) FROM forecast_snapshots WHERE locationId = :locationId AND verified = 0")
    suspend fun countPending(locationId: Long): Int

    @Query("DELETE FROM forecast_snapshots WHERE targetEpochHour < :cutoffEpochHour")
    suspend fun pruneOlderThan(cutoffEpochHour: Long)

    @Query(
        """
        SELECT * FROM forecast_snapshots
        WHERE locationId = :locationId
          AND targetEpochHour >= :minTargetEpochHour
        ORDER BY targetEpochHour ASC, issuedAtEpochSec ASC
        """,
    )
    suspend fun getFutureSnapshots(
        locationId: Long,
        minTargetEpochHour: Long,
    ): List<ForecastSnapshotEntity>

    @Query("DELETE FROM forecast_snapshots WHERE locationId = :locationId")
    suspend fun deleteForLocation(locationId: Long)

    @Query("DELETE FROM forecast_snapshots")
    suspend fun deleteAll()
}

@Dao
interface GroundTruthDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<ObservedGroundTruthEntity>)

    @Query("SELECT * FROM observed_ground_truth WHERE locationId = :locationId")
    suspend fun getAllForLocation(locationId: Long): List<ObservedGroundTruthEntity>

    @Query(
        """
        SELECT * FROM observed_ground_truth
        WHERE locationId = :locationId
          AND epochHour BETWEEN :startEpochHour AND :endEpochHour
        """,
    )
    suspend fun getRange(
        locationId: Long,
        startEpochHour: Long,
        endEpochHour: Long,
    ): List<ObservedGroundTruthEntity>

    @Query("DELETE FROM observed_ground_truth WHERE epochHour < :cutoffEpochHour")
    suspend fun pruneOlderThan(cutoffEpochHour: Long)

    @Query("DELETE FROM observed_ground_truth WHERE locationId = :locationId")
    suspend fun deleteForLocation(locationId: Long)

    @Query("DELETE FROM observed_ground_truth")
    suspend fun deleteAll()
}

@Dao
interface CalibrationDao {
    @Query("SELECT * FROM model_calibration_stats WHERE locationId = :locationId")
    suspend fun getForLocation(locationId: Long): List<ModelCalibrationEntity>

    @Query("SELECT * FROM model_calibration_stats WHERE locationId = :locationId")
    fun observeForLocation(locationId: Long): Flow<List<ModelCalibrationEntity>>

    @Query("SELECT MAX(lastVerifiedEpochSec) FROM model_calibration_stats WHERE locationId = :locationId")
    suspend fun getLastVerifiedEpochSec(locationId: Long): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<ModelCalibrationEntity>)

    @Query("DELETE FROM model_calibration_stats WHERE locationId = :locationId")
    suspend fun deleteForLocation(locationId: Long)

    @Query("DELETE FROM model_calibration_stats")
    suspend fun deleteAll()
}

@Dao
interface StationHourDao {
    @Query("SELECT * FROM station_hours WHERE station = :station AND variable = :variable AND day BETWEEN :from AND :to")
    fun read(station: String, variable: String, from: Long, to: Long): List<StationHourEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun upsert(rows: List<StationHourEntity>)

    @Query("DELETE FROM station_hours WHERE day < :day")
    fun deleteBefore(day: Long)

    @Query("DELETE FROM station_hours")
    fun deleteAll()
}
