package com.plwd.audiochannelguard

internal data class RecoveryWindowDecisionInput(
    val timedOut: Boolean,
    val hasHeadset: Boolean,
    val communicationDeviceKind: CommunicationDeviceKind,
    val communicationDeviceMatchesHeadset: Boolean,
    val stableHitCount: Int,
    val requiredStableHits: Int,
    val isClassicBluetoothPassiveCandidate: Boolean,
    val shouldKeepHeldRouteAfterRecovery: Boolean,
    val hasGuardCommunicationHold: Boolean,
)

internal enum class RecoveryWindowOutcome {
    STOP_TIMEOUT,
    STOP_NO_HEADSET,
    START_CLASSIC_BLUETOOTH_CONFIRM,
    RESTORE_BUILTIN_ROUTE,
    ENTER_HELD_ROUTE,
    START_RELEASE_PROBE,
    FINISH_NORMAL,
    CONTINUE_POLLING,
}

internal data class RecoveryWindowDecision(
    val outcome: RecoveryWindowOutcome,
    val nextStableHitCount: Int,
)

internal data class RecoveryTimeoutRetryInput(
    val hasHeadset: Boolean,
    val hasCommunicationHeadset: Boolean,
    val communicationDeviceMatchesHeadset: Boolean,
)

internal enum class RecoveryTimeoutRetryOutcome {
    SKIP,
    CLEAR_THEN_RESTORE,
}

internal object RecoveryWindowResolver {
    const val DEFAULT_WINDOW_MS = 6_000L
    const val CLASSIC_BLUETOOTH_WINDOW_MS = 10_000L
    const val BLE_AUDIO_WINDOW_MS = 15_000L

    private const val TYPE_BLUETOOTH_SCO = 7
    private const val TYPE_BLUETOOTH_A2DP = 8
    private const val TYPE_HEARING_AID = 23
    private const val TYPE_BLE_HEADSET = 26

    fun resolveWindowDurationMs(deviceType: Int?): Long {
        return when (deviceType) {
            TYPE_BLE_HEADSET,
            TYPE_HEARING_AID,
            -> BLE_AUDIO_WINDOW_MS

            TYPE_BLUETOOTH_SCO,
            TYPE_BLUETOOTH_A2DP,
            -> CLASSIC_BLUETOOTH_WINDOW_MS

            else -> DEFAULT_WINDOW_MS
        }
    }

    fun resolveTimeoutRetry(input: RecoveryTimeoutRetryInput): RecoveryTimeoutRetryOutcome {
        if (!input.hasHeadset || !input.hasCommunicationHeadset) {
            return RecoveryTimeoutRetryOutcome.SKIP
        }
        if (input.communicationDeviceMatchesHeadset) {
            return RecoveryTimeoutRetryOutcome.SKIP
        }
        return RecoveryTimeoutRetryOutcome.CLEAR_THEN_RESTORE
    }

    fun resolve(input: RecoveryWindowDecisionInput): RecoveryWindowDecision {
        if (input.timedOut) {
            return RecoveryWindowDecision(
                outcome = RecoveryWindowOutcome.STOP_TIMEOUT,
                nextStableHitCount = 0,
            )
        }

        if (!input.hasHeadset) {
            return RecoveryWindowDecision(
                outcome = RecoveryWindowOutcome.STOP_NO_HEADSET,
                nextStableHitCount = 0,
            )
        }

        if (input.communicationDeviceKind == CommunicationDeviceKind.BUILTIN) {
            return RecoveryWindowDecision(
                outcome =
                    if (input.isClassicBluetoothPassiveCandidate) {
                        RecoveryWindowOutcome.START_CLASSIC_BLUETOOTH_CONFIRM
                    } else {
                        RecoveryWindowOutcome.RESTORE_BUILTIN_ROUTE
                    },
                nextStableHitCount = 0,
            )
        }

        if (!input.communicationDeviceMatchesHeadset) {
            return RecoveryWindowDecision(
                outcome = RecoveryWindowOutcome.CONTINUE_POLLING,
                nextStableHitCount = 0,
            )
        }

        val nextStableHitCount = input.stableHitCount + 1
        if (nextStableHitCount < input.requiredStableHits) {
            return RecoveryWindowDecision(
                outcome = RecoveryWindowOutcome.CONTINUE_POLLING,
                nextStableHitCount = nextStableHitCount,
            )
        }

        val outcome = when {
            input.shouldKeepHeldRouteAfterRecovery -> RecoveryWindowOutcome.ENTER_HELD_ROUTE
            input.hasGuardCommunicationHold -> RecoveryWindowOutcome.START_RELEASE_PROBE
            else -> RecoveryWindowOutcome.FINISH_NORMAL
        }
        return RecoveryWindowDecision(
            outcome = outcome,
            nextStableHitCount = nextStableHitCount,
        )
    }
}
