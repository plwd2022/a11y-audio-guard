package com.plwd.audiochannelguard

internal enum class ShizukuBackendState {
    DISABLED,
    UNSUPPORTED_API,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    BINDING,
    READY,
    ACTIVE,
    ERROR,
}

internal data class StrategyDeviceSpec(
    val role: Int,
    val type: Int,
    val address: String,
) {
    fun encode(): String = "$role:$type:$address"

    companion object {
        const val ROLE_OUTPUT = 2

        fun decode(raw: String?): StrategyDeviceSpec? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split(":", limit = 3)
            if (parts.size != 3) return null
            val role = parts[0].toIntOrNull() ?: return null
            val type = parts[1].toIntOrNull() ?: return null
            return StrategyDeviceSpec(role = role, type = type, address = parts[2])
        }

        fun output(type: Int, address: String?): StrategyDeviceSpec {
            return StrategyDeviceSpec(
                role = ROLE_OUTPUT,
                type = type,
                address = address.orEmpty(),
            )
        }
    }
}

internal data class StrategyAppliedRecord(
    val strategyId: Int,
    val previousDevices: List<StrategyDeviceSpec>,
    val appliedDevice: StrategyDeviceSpec,
)

internal enum class StrategyRestoreAction {
    SKIP_NO_RECORD,
    SKIP_MODIFIED_BY_OTHERS,
    CLEAR_PREFERRED,
    RESTORE_PREVIOUS,
}

internal object ShizukuStrategyStateResolver {
    fun shouldApply(
        record: StrategyAppliedRecord?,
        targetStrategyId: Int,
        targetDevice: StrategyDeviceSpec,
    ): Boolean {
        if (targetStrategyId < 0) return false
        if (record == null) return true
        return record.strategyId != targetStrategyId || record.appliedDevice != targetDevice
    }

    /**
     * Only restores or clears the accessibility strategy preference if it still
     * matches the exact device written by this session, so later manual/system
     * changes are never clobbered.
     */
    fun resolveRestoreAction(
        record: StrategyAppliedRecord?,
        currentDevices: List<StrategyDeviceSpec>,
    ): StrategyRestoreAction {
        if (record == null) return StrategyRestoreAction.SKIP_NO_RECORD
        if (currentDevices != listOf(record.appliedDevice)) {
            return StrategyRestoreAction.SKIP_MODIFIED_BY_OTHERS
        }
        return if (record.previousDevices.isEmpty()) {
            StrategyRestoreAction.CLEAR_PREFERRED
        } else {
            StrategyRestoreAction.RESTORE_PREVIOUS
        }
    }

    fun formatStateSummary(
        state: ShizukuBackendState,
        detail: String? = null,
    ): String {
        val base = when (state) {
            ShizukuBackendState.DISABLED -> "未启用"
            ShizukuBackendState.UNSUPPORTED_API -> "需 Android 13 及以上"
            ShizukuBackendState.NOT_RUNNING -> "Shizuku 未运行，已回退普通保护"
            ShizukuBackendState.PERMISSION_REQUIRED -> "等待 Shizuku 授权"
            ShizukuBackendState.BINDING -> "正在连接 Shizuku 服务"
            ShizukuBackendState.READY -> "已就绪（等待耳机）"
            ShizukuBackendState.ACTIVE -> "策略锁生效中"
            ShizukuBackendState.ERROR -> "不可用，已回退普通保护"
        }
        return if (detail.isNullOrBlank()) base else "$base（$detail）"
    }
}
