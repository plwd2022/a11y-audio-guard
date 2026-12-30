package com.plwd.audiochannelguard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuStrategyStateResolverTest {

    @Test
    fun `encodes and decodes bluetooth mac address containing colons`() {
        val spec = StrategyDeviceSpec.output(type = 8, address = "AA:BB:CC:DD:EE:FF")
        val decoded = StrategyDeviceSpec.decode(spec.encode())
        assertEquals(spec, decoded)
    }

    @Test
    fun `returns null for malformed encoded device spec`() {
        assertNull(StrategyDeviceSpec.decode(null))
        assertNull(StrategyDeviceSpec.decode(""))
        assertNull(StrategyDeviceSpec.decode("invalid"))
        assertNull(StrategyDeviceSpec.decode("bad:8:addr"))
    }

    @Test
    fun `shouldApply skips redundant write for same strategy and device`() {
        val device = StrategyDeviceSpec.output(type = 22, address = "usb-dac")
        val record = StrategyAppliedRecord(
            strategyId = 5,
            previousDevices = emptyList(),
            appliedDevice = device,
        )
        assertFalse(ShizukuStrategyStateResolver.shouldApply(record, 5, device))
        assertTrue(
            ShizukuStrategyStateResolver.shouldApply(
                record,
                5,
                StrategyDeviceSpec.output(type = 26, address = "ble-buds"),
            )
        )
        assertTrue(ShizukuStrategyStateResolver.shouldApply(record, 6, device))
        assertFalse(ShizukuStrategyStateResolver.shouldApply(null, -1, device))
    }

    @Test
    fun `resolveRestoreAction clears when previously empty and still owned`() {
        val applied = StrategyDeviceSpec.output(type = 22, address = "usb")
        val record = StrategyAppliedRecord(
            strategyId = 5,
            previousDevices = emptyList(),
            appliedDevice = applied,
        )
        assertEquals(
            StrategyRestoreAction.CLEAR_PREFERRED,
            ShizukuStrategyStateResolver.resolveRestoreAction(record, listOf(applied)),
        )
    }

    @Test
    fun `resolveRestoreAction restores previous devices when still owned`() {
        val previous = StrategyDeviceSpec.output(type = 8, address = "11:22:33:44:55:66")
        val applied = StrategyDeviceSpec.output(type = 22, address = "usb")
        val record = StrategyAppliedRecord(
            strategyId = 5,
            previousDevices = listOf(previous),
            appliedDevice = applied,
        )
        assertEquals(
            StrategyRestoreAction.RESTORE_PREVIOUS,
            ShizukuStrategyStateResolver.resolveRestoreAction(record, listOf(applied)),
        )
    }

    @Test
    fun `resolveRestoreAction skips when user or system modified strategy afterwards`() {
        val applied = StrategyDeviceSpec.output(type = 22, address = "usb")
        val userChoice = StrategyDeviceSpec.output(type = 2, address = "")
        val record = StrategyAppliedRecord(
            strategyId = 5,
            previousDevices = emptyList(),
            appliedDevice = applied,
        )
        assertEquals(
            StrategyRestoreAction.SKIP_MODIFIED_BY_OTHERS,
            ShizukuStrategyStateResolver.resolveRestoreAction(record, listOf(userChoice)),
        )
        assertEquals(
            StrategyRestoreAction.SKIP_NO_RECORD,
            ShizukuStrategyStateResolver.resolveRestoreAction(null, listOf(applied)),
        )
    }

    @Test
    fun `formatStateSummary includes detail when provided`() {
        assertEquals(
            "策略锁生效中",
            ShizukuStrategyStateResolver.formatStateSummary(ShizukuBackendState.ACTIVE),
        )
        assertEquals(
            "不可用，已回退普通保护（权限校验失败）",
            ShizukuStrategyStateResolver.formatStateSummary(
                ShizukuBackendState.ERROR,
                "权限校验失败",
            ),
        )
    }
}
