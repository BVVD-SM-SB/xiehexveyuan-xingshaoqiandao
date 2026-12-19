package com.nightpatrol.domain.model

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class CoordinatePoint(
    val latitude: Double,
    val longitude: Double,
)

data class AllowedFence(
    val name: String,
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Double,
)

data class LocationSnapshot(
    val latitude: Double,
    val longitude: Double,
    val addressText: String,
    val accuracyMeters: Float,
    val capturedAtEpochMs: Long,
    val isFallback: Boolean = false,
)

/**
 * Geofence and freshness thresholds.
 * Note: Server addKqInfo trusts client-reported coordinates without server-side fence verification
 * (known server security defect); the app MUST still enforce real-device location and geofence locally.
 */
data class GeofenceConfig(
    val center: CoordinatePoint,
    val radiusMeters: Double,
    val maxAgeMs: Long = 60_000L,
    val maxAccuracyMeters: Float = 150f,
)

enum class LocationFailureReason(val label: String) {
    UNAVAILABLE("无法获取设备位置"),
    TOO_OLD("定位数据已过期"),
    LOW_ACCURACY("定位精度不足"),
    OUTSIDE_GEOFENCE("不在允许签到围栏内"),
}

sealed interface LocationValidationResult {
    data class Valid(
        val snapshot: LocationSnapshot,
        val convertedPoint: CoordinatePoint,
        val distanceMeters: Double,
        val matchedFenceName: String? = null,
    ) : LocationValidationResult

    data class Invalid(
        val reason: LocationFailureReason,
        val detail: String,
        val isFallback: Boolean = false,
    ) : LocationValidationResult
}

/**
 * Coordinate system adapter (e.g., WGS84 -> GCJ-02/BD-09 as required by server).
 */
fun interface CoordinateConverter {
    fun toServerCoordinate(point: CoordinatePoint): CoordinatePoint
}

object GeoMath {
    private const val EARTH_RADIUS_METERS = 6_371_000.0

    fun distanceMeters(a: CoordinatePoint, b: CoordinatePoint): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLon = Math.toRadians(b.longitude - a.longitude)
        val lat1 = Math.toRadians(a.latitude)
        val lat2 = Math.toRadians(b.latitude)
        val sinLat = sin(dLat / 2)
        val sinLon = sin(dLon / 2)
        val h = sinLat * sinLat + cos(lat1) * cos(lat2) * sinLon * sinLon
        val c = 2 * atan2(sqrt(h), sqrt(1 - h))
        return EARTH_RADIUS_METERS * c
    }
}
