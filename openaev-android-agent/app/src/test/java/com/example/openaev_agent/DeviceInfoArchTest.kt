package com.example.openaev_agent

import com.example.openaev_agent.agent.DeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Test

/** endpoint_arch must be one of the values the server enum accepts: x86_64, arm64, Unknown. */
class DeviceInfoArchTest {
    @Test
    fun `64-bit arm maps to arm64`() {
        assertEquals("arm64", DeviceInfo.archFor(arrayOf("arm64-v8a", "armeabi-v7a", "armeabi")))
    }

    @Test
    fun `x86_64 emulator maps to x86_64`() {
        assertEquals("x86_64", DeviceInfo.archFor(arrayOf("x86_64", "x86")))
    }

    @Test
    fun `32-bit arm only is Unknown, not a value the server rejects`() {
        assertEquals("Unknown", DeviceInfo.archFor(arrayOf("armeabi-v7a", "armeabi")))
    }

    @Test
    fun `32-bit x86 only is Unknown`() {
        assertEquals("Unknown", DeviceInfo.archFor(arrayOf("x86")))
    }

    @Test
    fun `no abi is Unknown`() {
        assertEquals("Unknown", DeviceInfo.archFor(emptyArray()))
    }
}
