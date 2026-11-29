package com.ysiken.music.core.util

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DevicePerformanceManagerTest {

    @After
    fun tearDown() {
        DevicePerformanceManager.setLowSpecForTesting(null)
    }

    @Test
    fun testCpuCores_returnsValidCount() {
        val cores = DevicePerformanceManager.cpuCores
        assertTrue("CPU cores should be at least 1", cores >= 1)
    }

    @Test
    fun testTotalRamGb_doesNotCrash() {
        val ram = DevicePerformanceManager.totalRamGb
        assertNotNull(ram)
        assertTrue("RAM should be a non-negative number", ram >= 0f)
    }

    @Test
    fun testSetLowSpecForTesting_overridesCorrectly() {
        DevicePerformanceManager.setLowSpecForTesting(true)
        assertTrue("Should return true when explicitly set", DevicePerformanceManager.isLowSpecDevice)
        assertTrue(DevicePerformanceManager.tierState.value == PerformanceTier.LOW)

        DevicePerformanceManager.setLowSpecForTesting(false)
        assertFalse("Should return false when explicitly set", DevicePerformanceManager.isLowSpecDevice)
        assertTrue(DevicePerformanceManager.tierState.value == PerformanceTier.HIGH)
    }
}
