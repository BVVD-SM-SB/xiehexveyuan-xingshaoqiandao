package com.nightpatrol.domain.engine

import com.nightpatrol.domain.model.AllowedFence
import com.nightpatrol.domain.model.CoordinateConverter
import com.nightpatrol.domain.model.CoordinatePoint
import com.nightpatrol.domain.model.GeoMath
import com.nightpatrol.domain.model.GeofenceConfig
import com.nightpatrol.domain.model.LocationFailureReason
import com.nightpatrol.domain.model.LocationSnapshot
import com.nightpatrol.domain.model.LocationValidationResult

/**
 * Validates real device locations (including LOCATION_FALLBACK snapshots) against age, accuracy, and geofence.
 */
class LocationValidator(
    private val geofence: GeofenceConfig,
    private val converter: CoordinateConverter = CoordinateConverter { it },
) {
    fun validate(
        snapshot: LocationSnapshot,
        nowEpochMs: Long,
        dynamicFences: List<AllowedFence> = emptyList(),
    ): LocationValidationResult {
        val ageMs = nowEpochMs - snapshot.capturedAtEpochMs
        if (ageMs < 0 || ageMs > geofence.maxAgeMs) {
            return LocationValidationResult.Invalid(
                reason = LocationFailureReason.TOO_OLD,
                detail = "定位年龄 ${ageMs}ms 超过阈值 ${geofence.maxAgeMs}ms",
                isFallback = snapshot.isFallback,
            )
        }

        if (snapshot.accuracyMeters <= 0f || snapshot.accuracyMeters > geofence.maxAccuracyMeters) {
            return LocationValidationResult.Invalid(
                reason = LocationFailureReason.LOW_ACCURACY,
                detail = "定位精度 ${snapshot.accuracyMeters}m 不满足 <= ${geofence.maxAccuracyMeters}m",
                isFallback = snapshot.isFallback,
            )
        }

        val rawPoint = CoordinatePoint(snapshot.latitude, snapshot.longitude)
        val serverPoint = converter.toServerCoordinate(rawPoint)

        if (dynamicFences.isNotEmpty()) {
            var nearestDistance = Double.MAX_VALUE
            var nearestFence: AllowedFence? = null
            for (fence in dynamicFences) {
                val dist = GeoMath.distanceMeters(serverPoint, CoordinatePoint(fence.latitude, fence.longitude))
                if (dist < nearestDistance) {
                    nearestDistance = dist
                    nearestFence = fence
                }
                if (dist <= fence.radiusMeters) {
                    return LocationValidationResult.Valid(
                        snapshot = snapshot,
                        convertedPoint = serverPoint,
                        distanceMeters = dist,
                        matchedFenceName = fence.name,
                    )
                }
            }
            val limit = nearestFence?.radiusMeters?.toInt() ?: 0
            return LocationValidationResult.Invalid(
                reason = LocationFailureReason.OUTSIDE_GEOFENCE,
                detail = "距离最近围栏「${nearestFence?.name.orEmpty()}」${nearestDistance.toInt()}m，超出允许半径 ${limit}m",
                isFallback = snapshot.isFallback,
            )
        }

        val distance = GeoMath.distanceMeters(serverPoint, geofence.center)
        if (distance > geofence.radiusMeters) {
            return LocationValidationResult.Invalid(
                reason = LocationFailureReason.OUTSIDE_GEOFENCE,
                detail = "距离围栏中心 ${distance.toInt()}m，超出允许半径 ${geofence.radiusMeters.toInt()}m",
                isFallback = snapshot.isFallback,
            )
        }

        return LocationValidationResult.Valid(
            snapshot = snapshot,
            convertedPoint = serverPoint,
            distanceMeters = distance,
        )
    }
}
