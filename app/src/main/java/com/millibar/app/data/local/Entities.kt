package com.millibar.app.data.local

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.millibar.app.domain.model.ArpaStationInfo
import com.millibar.app.domain.model.GroundTruthSourceType
import com.millibar.app.domain.model.RegionTag
import com.millibar.app.domain.model.SavedLocation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Entity(tableName = "saved_locations")
data class SavedLocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val adminRegion: String,
    val countryCode: String,
    val lat: Double,
    val lon: Double,
    val elevationM: Double,
    val regionTag: String,
    val groundTruthType: String,
    val arpaStationJson: String? = null,
    val isPrimary: Boolean = false,
) {
    fun toDomain(json: Json): SavedLocation = SavedLocation(
        id = id,
        name = name,
        adminRegion = adminRegion,
        countryCode = countryCode,
        lat = lat,
        lon = lon,
        elevationM = elevationM,
        regionTag = runCatching { RegionTag.valueOf(regionTag) }.getOrDefault(RegionTag.EU_OTHER),
        groundTruthType = runCatching { GroundTruthSourceType.valueOf(groundTruthType) }
            .getOrDefault(GroundTruthSourceType.AUTO_DEFAULT),
        arpaStation = arpaStationJson?.let { runCatching { json.decodeFromString<ArpaStationInfo>(it) }.getOrNull() },
        isPrimary = isPrimary,
    )

    companion object {
        fun fromDomain(loc: SavedLocation, json: Json): SavedLocationEntity = SavedLocationEntity(
            id = loc.id,
            name = loc.name,
            adminRegion = loc.adminRegion,
            countryCode = loc.countryCode,
            lat = loc.lat,
            lon = loc.lon,
            elevationM = loc.elevationM,
            regionTag = loc.regionTag.name,
            groundTruthType = loc.groundTruthType.name,
            arpaStationJson = loc.arpaStation?.let { json.encodeToString(it) },
            isPrimary = loc.isPrimary,
        )
    }
}

@Entity(tableName = "cached_forecasts")
data class CachedForecastEntity(
    @PrimaryKey val locationId: Long,
    val fetchedAtEpochSec: Long,
    val rawModelsJson: String,
    val ensembleJson: String,
    val currentObsJson: String?,
    val alertsJson: String,
    val radarJson: String,
    val airQualityJson: String?,
    val minutely15Json: String? = null,
    val previousRunsJson: String? = null,
    val regionalContextJson: String? = null,
)

@Entity(tableName = "cached_live_telemetry")
data class CachedLiveTelemetryEntity(
    @PrimaryKey val locationId: Long,
    val fetchedAtEpochSec: Long,
    val telemetryJson: String,
)

@Entity(
    tableName = "forecast_snapshots",
    primaryKeys = ["locationId", "modelId", "targetEpochHour", "leadBucketHours"],
    indices = [Index(value = ["locationId", "verified", "targetEpochHour"])],
)
data class ForecastSnapshotEntity(
    val locationId: Long,
    val modelId: String,
    val issuedAtEpochSec: Long,
    val targetEpochHour: Long,
    val leadBucketHours: Int, // 24 or 48
    val temp2m: Double?,
    val dewPoint2m: Double?,
    val windSpeed10m: Double?,
    val windGust10m: Double?,
    val precipMm: Double?,
    val solarRadWm2: Double?,
    val verified: Boolean = false,
)

@Entity(
    tableName = "observed_ground_truth",
    primaryKeys = ["locationId", "epochHour"],
)
data class ObservedGroundTruthEntity(
    val locationId: Long,
    val epochHour: Long,
    val sourceType: String,
    val stationElevationM: Double?,
    val temp2m: Double?,
    val dewPoint2m: Double?,
    val windSpeed10m: Double?,
    val windGust10m: Double?,
    val precipMm: Double?,
    val solarRadWm2: Double?,
    val recordedAtEpochSec: Long,
)

@Entity(
    tableName = "model_calibration_stats",
    primaryKeys = ["locationId", "modelId", "variable"],
)
data class ModelCalibrationEntity(
    val locationId: Long,
    val modelId: String,
    val variable: String,
    val sampleCount: Int,
    val ewmaBias: Double,
    val ewmaMae: Double,
    val ewmaRmseSq: Double,
    val lastVerifiedEpochSec: Long,
)

/** One UTC day of one station's hourly values for the on-device station checks (domain/trust): 24 floats, NaN where unknown. */
@Entity(tableName = "station_hours", primaryKeys = ["station", "variable", "day"])
class StationHourEntity(
    val station: String,
    val variable: String,
    val day: Long,
    val hours: ByteArray,
)
