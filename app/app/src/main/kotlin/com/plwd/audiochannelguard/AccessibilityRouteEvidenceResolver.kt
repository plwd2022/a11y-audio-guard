package com.plwd.audiochannelguard

internal enum class PredictedAccessibilityRoute {
    HEADSET,
    BUILTIN,
    UNKNOWN,
    UNAVAILABLE,
}

internal data class PredictedDeviceSnapshot(
    val id: Int,
    val type: Int,
)

internal data class PlaybackActivitySummary(
    val hasActiveAccessibilityPlayback: Boolean = false,
    val hasActiveCommunicationPlayback: Boolean = false,
)

internal object AccessibilityRouteEvidenceResolver {
    fun resolvePredictedRoute(
        apiSupported: Boolean,
        targetHeadsetIds: Set<Int>,
        builtInTypes: Set<Int>,
        predictedDevices: List<PredictedDeviceSnapshot>?,
    ): PredictedAccessibilityRoute {
        if (!apiSupported) return PredictedAccessibilityRoute.UNAVAILABLE
        if (predictedDevices == null || predictedDevices.isEmpty()) {
            return PredictedAccessibilityRoute.UNKNOWN
        }
        if (predictedDevices.any { it.type in builtInTypes }) {
            return PredictedAccessibilityRoute.BUILTIN
        }
        if (targetHeadsetIds.isNotEmpty() && predictedDevices.any { it.id in targetHeadsetIds }) {
            return PredictedAccessibilityRoute.HEADSET
        }
        return PredictedAccessibilityRoute.UNKNOWN
    }

    /**
     * Triggers a lightweight re-evaluation only on meaningful transitions from
     * anonymized AudioPlaybackConfiguration usage values.
     */
    fun shouldReevaluateOnPlaybackChange(
        previous: PlaybackActivitySummary,
        current: PlaybackActivitySummary,
    ): Boolean {
        val accessibilityStarted =
            !previous.hasActiveAccessibilityPlayback && current.hasActiveAccessibilityPlayback
        val communicationTransitioned =
            previous.hasActiveCommunicationPlayback != current.hasActiveCommunicationPlayback
        return accessibilityStarted || communicationTransitioned
    }
}
