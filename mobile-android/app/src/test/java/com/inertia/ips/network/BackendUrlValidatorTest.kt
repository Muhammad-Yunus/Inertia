package com.inertia.ips.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendUrlValidatorTest {

    @Test
    fun `accepts https domain and derives wss telemetry url`() {
        val result = BackendUrlValidator.validateAndNormalizeSyntax("https://ips.example.com/")
        assertTrue(result is UrlSyntaxResult.Valid)
        val valid = result as UrlSyntaxResult.Valid
        assertEquals("https://ips.example.com", valid.normalizedBaseUrl)
        assertEquals("wss://ips.example.com/ws/telemetry", valid.wsUrl)
    }

    @Test
    fun `strips accidental api health suffix and derives ws url for lan ip`() {
        val result = BackendUrlValidator.validateAndNormalizeSyntax("http://192.168.1.45:18080/api/v1/health")
        assertTrue(result is UrlSyntaxResult.Valid)
        val valid = result as UrlSyntaxResult.Valid
        assertEquals("http://192.168.1.45:18080", valid.normalizedBaseUrl)
        assertEquals("ws://192.168.1.45:18080/ws/telemetry", valid.wsUrl)
    }

    @Test
    fun `rejects missing scheme embedded credentials query fragment and metadata ip`() {
        assertTrue(BackendUrlValidator.validateAndNormalizeSyntax("ips.example.com") is UrlSyntaxResult.Invalid)
        assertTrue(BackendUrlValidator.validateAndNormalizeSyntax("https://user:pass@ips.example.com") is UrlSyntaxResult.Invalid)
        assertTrue(BackendUrlValidator.validateAndNormalizeSyntax("https://ips.example.com?debug=1") is UrlSyntaxResult.Invalid)
        assertTrue(BackendUrlValidator.validateAndNormalizeSyntax("https://ips.example.com#frag") is UrlSyntaxResult.Invalid)
        assertTrue(BackendUrlValidator.validateAndNormalizeSyntax("http://169.254.169.254") is UrlSyntaxResult.Invalid)
        assertTrue(BackendUrlValidator.validateAndNormalizeSyntax("http://0.0.0.0:18080") is UrlSyntaxResult.Invalid)
    }

    @Test
    fun `accepts authentic inertia ips go health json`() {
        val body = """
            {
              "status": "ok",
              "service": "inertia-ips-go",
              "dbDialect": "sqlite",
              "gmapsConfigured": false,
              "timestamp": "2026-12-17T03:00:00Z"
            }
        """.trimIndent()
        val check = BackendUrlValidator.validateHealthPayload(200, "application/json; charset=utf-8", body)
        assertTrue(check.ok)
        assertEquals("inertia-ips-go", check.serviceName)
        assertEquals("sqlite", check.dbDialect)
    }

    @Test
    fun `rejects unrelated backend service or non json response`() {
        val otherService = """{"status":"ok","service":"other-backend","dbDialect":"postgres","timestamp":"2026-12-17T03:00:00Z"}"""
        val check1 = BackendUrlValidator.validateHealthPayload(200, "application/json", otherService)
        assertFalse(check1.ok)

        val check2 = BackendUrlValidator.validateHealthPayload(200, "text/html", "<html><body>OK</body></html>")
        assertFalse(check2.ok)
    }

    @Test
    fun `validates bootstrap status boolean field strictly`() {
        assertNull(
            BackendUrlValidator.validateBootstrapPayload(
                200,
                "application/json",
                """{"requiresBootstrap":false}""",
            )
        )
        assertNotNull(
            BackendUrlValidator.validateBootstrapPayload(
                200,
                "application/json",
                """{"unrelated":true}""",
            )
        )
        assertNotNull(
            BackendUrlValidator.validateBootstrapPayload(
                404,
                "application/json",
                """{"error":"not found"}""",
            )
        )
    }
}
