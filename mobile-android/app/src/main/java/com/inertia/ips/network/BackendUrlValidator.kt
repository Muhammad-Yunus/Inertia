package com.inertia.ips.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress

sealed class UrlSyntaxResult {
    data class Valid(val normalizedBaseUrl: String, val wsUrl: String) : UrlSyntaxResult()
    data class Invalid(val reason: String) : UrlSyntaxResult()
}

data class HealthPayloadCheck(
    val ok: Boolean,
    val serviceName: String = "",
    val dbDialect: String = "",
    val gmapsConfigured: Boolean = false,
    val errorMessage: String = "",
)

data class BackendVerificationReport(
    val ok: Boolean,
    val normalizedBaseUrl: String = "",
    val wsUrl: String = "",
    val serviceName: String = "",
    val dbDialect: String = "",
    val gmapsConfigured: Boolean = false,
    val latencyMs: Long = 0L,
    val errorMessage: String = "",
)

object BackendUrlValidator {

    const val EXPECTED_SERVICE_ID = "inertia-ips-go"

    fun validateAndNormalizeSyntax(rawInput: String): UrlSyntaxResult {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return UrlSyntaxResult.Invalid("Base URL backend tidak boleh kosong.")
        }
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) {
            return UrlSyntaxResult.Invalid("URL tidak boleh mengandung spasi atau karakter kontrol.")
        }
        if (trimmed.contains("\\")) {
            return UrlSyntaxResult.Invalid("Format URL tidak valid (mengandung backslash).")
        }

        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return UrlSyntaxResult.Invalid("URL wajib diawali skema http:// atau https://.")
        }

        val parsed = trimmed.toHttpUrlOrNull()
            ?: return UrlSyntaxResult.Invalid("Format URL tidak valid. Contoh: https://ips.domainanda.com atau http://192.168.1.50:18080")

        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
            return UrlSyntaxResult.Invalid("URL tidak boleh menyertakan username/password tertanam.")
        }
        if (parsed.query != null || parsed.fragment != null) {
            return UrlSyntaxResult.Invalid("Base URL tidak boleh mengandung query parameter (?) atau fragment (#).")
        }

        val host = parsed.host
        if (host.isBlank()) {
            return UrlSyntaxResult.Invalid("Hostname atau IP backend harus diisi.")
        }

        val hostError = checkHostSafety(host)
        if (hostError != null) {
            return UrlSyntaxResult.Invalid(hostError)
        }

        var path = parsed.encodedPath.trimEnd('/')
        if (path.endsWith("/api/v1/health")) {
            path = path.removeSuffix("/api/v1/health")
        } else if (path.endsWith("/api/v1")) {
            path = path.removeSuffix("/api/v1")
        }
        path = path.trimEnd('/')

        val defaultPort = if (parsed.scheme == "https") 443 else 80
        val portPart = if (parsed.port != defaultPort) ":${parsed.port}" else ""
        val hostFormatted = if (host.contains(":") && !host.startsWith("[")) "[$host]" else host
        val normalizedBase = "${parsed.scheme}://$hostFormatted$portPart$path"
        val wsScheme = if (parsed.scheme == "https") "wss" else "ws"
        val wsUrl = "$wsScheme://$hostFormatted$portPart$path/ws/telemetry"

        return UrlSyntaxResult.Valid(normalizedBaseUrl = normalizedBase, wsUrl = wsUrl)
    }

    private fun checkHostSafety(host: String): String? {
        val cleanHost = host.removePrefix("[").removeSuffix("]")
        if (cleanHost == "0.0.0.0" || cleanHost == "::") {
            return "Alamat host $cleanHost tidak dapat digunakan sebagai target backend."
        }
        if (cleanHost.startsWith("169.254.")) {
            return "Alamat link-local metadata 169.254.x.x ditolak."
        }
        // Check literal IP if numeric
        if (cleanHost.all { it.isDigit() || it == '.' }) {
            val octets = cleanHost.split('.')
            if (octets.size != 4 || octets.any { it.toIntOrNull() !in 0..255 }) {
                return "Alamat IPv4 tidak valid: $cleanHost"
            }
            val addr = runCatching { InetAddress.getByName(cleanHost) }.getOrNull()
            if (addr is Inet4Address && addr.isMulticastAddress) {
                return "Alamat multicast IPv4 tidak valid sebagai backend."
            }
            if (addr is Inet4Address && addr.isLinkLocalAddress) {
                return "Alamat link-local IPv4 ditolak."
            }
            return null
        }
        // Validate DNS hostname format (allow localhost or multi-label domain)
        if (cleanHost.equals("localhost", ignoreCase = true)) {
            return null
        }
        val labels = cleanHost.split('.')
        val validLabelRegex = Regex("^[a-zA-Z0-9]([a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?$")
        if (labels.any { it.isEmpty() || !validLabelRegex.matches(it) }) {
            return "Hostname tidak valid: $cleanHost"
        }
        return null
    }

    fun validateHealthPayload(
        httpStatus: Int,
        contentType: String?,
        body: String,
    ): HealthPayloadCheck {
        if (httpStatus != 200) {
            return HealthPayloadCheck(
                ok = false,
                errorMessage = "Endpoint /api/v1/health merespons HTTP $httpStatus (harus HTTP 200).",
            )
        }
        if (contentType != null && !contentType.lowercase().contains("application/json")) {
            return HealthPayloadCheck(
                ok = false,
                errorMessage = "Respons /api/v1/health bukan JSON ($contentType). Pastikan URL mengarah langsung ke backend Inertia IPS.",
            )
        }
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return HealthPayloadCheck(
                ok = false,
                errorMessage = "Respons /api/v1/health bukan JSON valid.",
            )

        val status = json.optString("status", "")
        val service = json.optString("service", "")
        val dbDialect = json.optString("dbDialect", "")
        val timestamp = json.optString("timestamp", "")
        val gmapsConfigured = json.optBoolean("gmapsConfigured", false)

        if (service != EXPECTED_SERVICE_ID) {
            val found = service.ifBlank { "tidak diketahui" }
            return HealthPayloadCheck(
                ok = false,
                errorMessage = "Server bukan backend Inertia IPS (service='$found', wajib '$EXPECTED_SERVICE_ID').",
            )
        }
        if (status != "ok") {
            return HealthPayloadCheck(
                ok = false,
                errorMessage = "Status health backend tidak 'ok' (status='$status').",
            )
        }
        if (dbDialect.isBlank() || timestamp.isBlank()) {
            return HealthPayloadCheck(
                ok = false,
                errorMessage = "Payload /api/v1/health tidak lengkap (dbDialect/timestamp kosong).",
            )
        }

        return HealthPayloadCheck(
            ok = true,
            serviceName = service,
            dbDialect = dbDialect,
            gmapsConfigured = gmapsConfigured,
        )
    }

    fun validateBootstrapPayload(
        httpStatus: Int,
        contentType: String?,
        body: String,
    ): String? {
        if (httpStatus != 200) {
            return "Endpoint /api/v1/auth/bootstrap-status merespons HTTP $httpStatus (harus HTTP 200)."
        }
        if (contentType != null && !contentType.lowercase().contains("application/json")) {
            return "Respons /api/v1/auth/bootstrap-status bukan JSON."
        }
        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return "Respons /api/v1/auth/bootstrap-status bukan JSON valid."
        if (!json.has("requiresBootstrap")) {
            return "Endpoint /api/v1/auth/bootstrap-status tidak memiliki field 'requiresBootstrap' milik Inertia IPS."
        }
        val isBool = runCatching {
            val v = json.get("requiresBootstrap")
            v is Boolean
        }.getOrDefault(false)
        if (!isBool) {
            return "Field 'requiresBootstrap' harus bertipe boolean."
        }
        return null
    }
}
