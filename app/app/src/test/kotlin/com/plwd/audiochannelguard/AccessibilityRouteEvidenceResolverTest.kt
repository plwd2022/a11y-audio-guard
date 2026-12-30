package com.plwd.audiochannelguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessibilityRouteEvidenceResolverTest {

    private val builtInTypes = setOf(2, 1) // SPEAKER, EARPIECE

    @Test
    fun `returns UNAVAILABLE when API is below 33`() {
        val result = AccessibilityRouteEvidenceResolver.resolvePredictedRoute(
            apiSupported = false,
            targetHeadsetIds = setOf(10),
            builtInTypes = builtInTypes,
            predictedDevices = listOf(PredictedDeviceSnapshot(id = 10, type = 22)),
        )
        assertEquals(PredictedAccessibilityRoute.UNAVAILABLE, result)
    }

    @Test
    fun `returns UNKNOWN when predicted list is null or empty`() {
        assertEquals(
            PredictedAccessibilityRoute.UNKNOWN,
            AccessibilityRouteEvidenceResolver.resolvePredictedRoute(
                apiSupported = true,
                targetHeadsetIds = setOf(10),
                builtInTypes = builtInTypes,
                predictedDevices = null,
            ),
        )
        assertEquals(
            PredictedAccessibilityRoute.UNKNOWN,
            AccessibilityRouteEvidenceResolver.resolvePredictedRoute(
                apiSupported = true,
                targetHeadsetIds = setOf(10),
                builtInTypes = builtInTypes,
                predictedDevices = emptyList(),
            ),
        )
    }

    @Test
    fun `returns BUILTIN when any predicted device is builtin`() {
        val result = AccessibilityRouteEvidenceResolver.resolvePredictedRoute(
            apiSupported = true,
            targetHeadsetIds = setOf(10),
            builtInTypes = builtInTypes,
            predictedDevices = listOf(
                PredictedDeviceSnapshot(id = 10, type = 22),
                PredictedDeviceSnapshot(id = 2, type = 2),
            ),
        )
        assertEquals(PredictedAccessibilityRoute.BUILTIN, result)
    }

    @Test
    fun `returns HEADSET when predicted device matches target headset`() {
        val result = AccessibilityRouteEvidenceResolver.resolvePredictedRoute(
            apiSupported = true,
            targetHeadsetIds = setOf(10),
            builtInTypes = builtInTypes,
            predictedDevices = listOf(PredictedDeviceSnapshot(id = 10, type = 22)),
        )
        assertEquals(PredictedAccessibilityRoute.HEADSET, result)
    }

    @Test
    fun `returns UNKNOWN when predicted device matches neither builtin nor target headset`() {
        val result = AccessibilityRouteEvidenceResolver.resolvePredictedRoute(
            apiSupported = true,
            targetHeadsetIds = setOf(10),
            builtInTypes = builtInTypes,
            predictedDevices = listOf(PredictedDeviceSnapshot(id = 99, type = 8)),
        )
        assertEquals(PredictedAccessibilityRoute.UNKNOWN, result)
    }

    @Test
    fun `reevaluates when accessibility playback starts`() {
        assertTrue(
            AccessibilityRouteEvidenceResolver.shouldReevaluateOnPlaybackChange(
                previous = PlaybackActivitySummary(
                    hasActiveAccessibilityPlayback = false,
                    hasActiveCommunicationPlayback = false,
                ),
                current = PlaybackActivitySummary(
                    hasActiveAccessibilityPlayback = true,
                    hasActiveCommunicationPlayback = false,
                ),
            ),
        )
    }

    @Test
    fun `does not reevaluate when accessibility playback simply continues or stops`() {
        assertFalse(
            AccessibilityRouteEvidenceResolver.shouldReevaluateOnPlaybackChange(
                previous = PlaybackActivitySummary(
                    hasActiveAccessibilityPlayback = true,
                    hasActiveCommunicationPlayback = false,
                ),
                current = PlaybackActivitySummary(
                    hasActiveAccessibilityPlayback = true,
                    hasActiveCommunicationPlayback = false,
                ),
            ),
        )
        assertFalse(
            AccessibilityRouteEvidenceResolver.shouldReevaluateOnPlaybackChange(
                previous = PlaybackActivitySummary(
                    hasActiveAccessibilityPlayback = true,
                    hasActiveCommunicationPlayback = false,
                ),
                current = PlaybackActivitySummary(
                    hasActiveAccessibilityPlayback = false,
                    hasActiveCommunicationPlayback = false,
                ),
            ),
        )
    }

    @Test
    fun `reevaluates when communication playback starts or stops`() {
        assertTrue(
            AccessibilityRouteEvidenceResolver.shouldReevaluateOnPlaybackChange(
                previous = PlaybackActivitySummary(hasActiveCommunicationPlayback = false),
                current = PlaybackActivitySummary(hasActiveCommunicationPlayback = true),
            ),
        )
        assertTrue(
            AccessibilityRouteEvidenceResolver.shouldReevaluateOnPlaybackChange(
                previous = PlaybackActivitySummary(hasActiveCommunicationPlayback = true),
                current = PlaybackActivitySummary(hasActiveCommunicationPlayback = false),
            ),
        )
    }
}
