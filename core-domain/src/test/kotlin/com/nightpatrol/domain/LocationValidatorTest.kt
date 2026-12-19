package com.nightpatrol.domain

import com.nightpatrol.domain.engine.LocationValidator
import com.nightpatrol.domain.model.CoordinatePoint
import com.nightpatrol.domain.model.GeofenceConfig
import com.nightpatrol.domain.model.LocationFailureReason
import com.nightpatrol.domain.model.LocationSnapshot
import com.nightpatrol.domain.model.LocationValidationResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LocationValidatorTest {
    private val config = GeofenceConfig(
        center = CoordinatePoint(30.5000, 114.3000),
        radiusMeters = 200.0,
        maxAgeMs = 60_000L,
        maxAccuracyMeters = 100f,
    )
    private val validator = LocationValidator(config)

    @Test
    fun `accepts fresh accurate location inside geofence including fallback flag`() {
        val now = 1_000_000L
        val snapshot = LocationSnapshot(
            latitude = 30.5002,
            longitude = 114.3002,
            addressText = "宿舍楼 1 栋",
            accuracyMeters = 25f,
            capturedAtEpochMs = now - 5_000L,
            isFallback = true,
        )
        val result = validator.validate(snapshot, now)
        assertTrue(result is LocationValidationResult.Valid)
        assertTrue((result as LocationValidationResult.Valid).snapshot.isFallback)
    }

    @Test
    fun `rejects stale low-accuracy or outside-geofence fallback locations`() {
        val now = 1_000_000L

        val stale = LocationSnapshot(30.5000, 114.3000, "宿舍", 20f, now - 90_000L, isFallback = true)
        val staleRes = validator.validate(stale, now) as LocationValidationResult.Invalid
        assertEquals(LocationFailureReason.TOO_OLD, staleRes.reason)
        assertTrue(staleRes.isFallback)

        val inaccurate = LocationSnapshot(30.5000, 114.3000, "宿舍", 250f, now - 5_000L, isFallback = true)
        val inaccRes = validator.validate(inaccurate, now) as LocationValidationResult.Invalid
        assertEquals(LocationFailureReason.LOW_ACCURACY, inaccRes.reason)

        val outside = LocationSnapshot(30.5100, 114.3100, "校外", 15f, now - 5_000L, isFallback = false)
        val outsideRes = validator.validate(outside, now) as LocationValidationResult.Invalid
        assertEquals(LocationFailureReason.OUTSIDE_GEOFENCE, outsideRes.reason)
    }
}
