package com.inertia.ips.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AppLoggerTest {

    @Before
    fun setUp() {
        AppLogger.clear()
    }

    @Test
    fun `ring buffer retains at most 400 entries and preserves chronological order`() {
        repeat(425) { idx ->
            AppLogger.i("ARCore", "Frame event #$idx")
        }

        val entries = AppLogger.entries.value
        assertEquals(400, entries.size)
        assertEquals("Frame event #25", entries.first().message)
        assertEquals("Frame event #424", entries.last().message)
    }

    @Test
    fun `logThrottled suppresses rapid duplicate messages`() {
        val beforeCount = AppLogger.entries.value.size
        repeat(10) {
            AppLogger.logThrottled(
                key = "test_throttle_key",
                minIntervalMs = 60_000L,
                level = LogLevel.WARN,
                category = "OpenGL",
                message = "Throttled warning",
            )
        }
        val afterCount = AppLogger.entries.value.size
        assertEquals(beforeCount + 1, afterCount)
    }

    @Test
    fun `exportDiagnosticsText includes device summary and captured errors`() {
        AppLogger.e("ARCore", "Test shader error", IllegalStateException("glCompileShader failed"))

        val report = AppLogger.exportDiagnosticsText(
            activeBackendUrl = "https://ips.example.com",
            activeWsUrl = "wss://ips.example.com/ws/telemetry",
            gmapsKeyConfigured = false,
            arCoreSummary = "SUPPORTED_INSTALLED",
        )

        assertTrue(report.contains("https://ips.example.com"))
        assertTrue(report.contains("wss://ips.example.com/ws/telemetry"))
        assertTrue(report.contains("GMaps Key   : Not configured"))
        assertTrue(report.contains("ARCore Info : SUPPORTED_INSTALLED"))
        assertTrue(report.contains("Test shader error"))
        assertTrue(report.contains("IllegalStateException"))
    }
}
