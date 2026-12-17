package com.inertia.ips.network

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.inertia.ips.BuildConfig
import com.inertia.ips.data.BuildingBundle
import com.inertia.ips.data.BundleDatabase
import com.inertia.ips.data.PoseEstimate
import com.inertia.ips.diagnostics.AppLogger
import com.inertia.ips.diagnostics.LogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.TimeUnit

data class AuthUser(
    val id: String,
    val email: String,
    val fullName: String,
    val role: String,
)

class ApiClient(context: Context, private val bundleDb: BundleDatabase) {

    private val appContext = context.applicationContext
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val prefs = createEncryptedPrefsSafely()

    private fun createEncryptedPrefsSafely(): android.content.SharedPreferences {
        return try {
            EncryptedSharedPreferences.create(
                appContext,
                "inertia_secure_auth",
                MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (_: Exception) {
            appContext.deleteSharedPreferences("inertia_secure_auth")
            EncryptedSharedPreferences.create(
                appContext,
                "inertia_secure_auth",
                MasterKey.Builder(appContext).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }
    }

    private var webSocket: WebSocket? = null

    fun getAccessToken(): String = prefs.getString("access_token", "") ?: ""
    fun getRefreshToken(): String = prefs.getString("refresh_token", "") ?: ""
    fun getActiveBuildingId(): String = prefs.getString("active_building_id", null)?.ifBlank { null } ?: "bldg-hq-block-b"

    fun getOrCreateDeviceCode(): String {
        val existing = prefs.getString("device_code", null)
        if (!existing.isNullOrBlank()) return existing
        val generated = "MOB-${UUID.randomUUID().toString().replace("-", "").take(6).uppercase()}"
        prefs.edit().putString("device_code", generated).apply()
        return generated
    }

    fun getSavedUser(): AuthUser? {
        val email = prefs.getString("user_email", null) ?: return null
        val fallbackName = email.substringBefore("@").ifBlank { "Operator" }
        return AuthUser(
            id = prefs.getString("user_id", "") ?: "",
            email = email,
            fullName = prefs.getString("user_name", null)?.takeIf { it.isNotBlank() } ?: fallbackName,
            role = prefs.getString("user_role", null)?.takeIf { it.isNotBlank() } ?: "field_user",
        )
    }

    fun getCustomBaseUrl(): String? = prefs.getString(PREF_CUSTOM_BASE_URL, null)?.trim()?.ifBlank { null }

    fun getEffectiveBaseUrl(): String {
        val custom = getCustomBaseUrl()
        if (!custom.isNullOrBlank()) return custom.trimEnd('/')
        return BuildConfig.API_BASE_URL.trimEnd('/')
    }

    fun getEffectiveWsUrl(): String {
        val customWs = prefs.getString(PREF_CUSTOM_WS_URL, null)?.trim()?.ifBlank { null }
        if (!customWs.isNullOrBlank()) return customWs
        val customBase = getCustomBaseUrl()
        if (!customBase.isNullOrBlank()) {
            val syntax = BackendUrlValidator.validateAndNormalizeSyntax(customBase)
            if (syntax is UrlSyntaxResult.Valid) return syntax.wsUrl
        }
        return BuildConfig.WS_TELEMETRY_URL
    }

    /**
     * Verifies syntax + live Inertia IPS backend contract (/api/v1/health & /api/v1/auth/bootstrap-status)
     * without silently accepting redirects or non-Inertia servers.
     */
    suspend fun verifyBackendUrl(rawInput: String): BackendVerificationReport = withContext(Dispatchers.IO) {
        val syntax = BackendUrlValidator.validateAndNormalizeSyntax(rawInput)
        if (syntax is UrlSyntaxResult.Invalid) {
            return@withContext BackendVerificationReport(ok = false, errorMessage = syntax.reason)
        }
        val valid = syntax as UrlSyntaxResult.Valid
        val base = valid.normalizedBaseUrl

        val startedNs = System.nanoTime()
        val healthReq = Request.Builder()
            .url("$base/api/v1/health")
            .header("Accept", "application/json")
            .get()
            .build()

        val healthCheck = try {
            probeClient.newCall(healthReq).execute().use { res ->
                if (res.isRedirect) {
                    val loc = res.header("Location").orEmpty()
                    return@withContext BackendVerificationReport(
                        ok = false,
                        normalizedBaseUrl = base,
                        wsUrl = valid.wsUrl,
                        errorMessage = "Server merespons redirect HTTP ${res.code}${if (loc.isNotBlank()) " ke $loc" else ""}. Masukkan URL final secara langsung.",
                    )
                }
                val body = res.body?.string().orEmpty()
                BackendUrlValidator.validateHealthPayload(res.code, res.header("Content-Type"), body)
            }
        } catch (err: Exception) {
            return@withContext BackendVerificationReport(
                ok = false,
                normalizedBaseUrl = base,
                wsUrl = valid.wsUrl,
                errorMessage = "Gagal terhubung ke $base/api/v1/health: ${err.message ?: err.javaClass.simpleName}",
            )
        }

        if (!healthCheck.ok) {
            return@withContext BackendVerificationReport(
                ok = false,
                normalizedBaseUrl = base,
                wsUrl = valid.wsUrl,
                errorMessage = healthCheck.errorMessage,
            )
        }

        val bootstrapReq = Request.Builder()
            .url("$base/api/v1/auth/bootstrap-status")
            .header("Accept", "application/json")
            .get()
            .build()

        val bootstrapErr = try {
            probeClient.newCall(bootstrapReq).execute().use { res ->
                if (res.isRedirect) {
                    "Endpoint auth mengembalikan redirect HTTP ${res.code} yang tidak diizinkan."
                } else {
                    BackendUrlValidator.validateBootstrapPayload(
                        res.code,
                        res.header("Content-Type"),
                        res.body?.string().orEmpty(),
                    )
                }
            }
        } catch (err: Exception) {
            "Gagal memverifikasi endpoint auth /api/v1/auth/bootstrap-status: ${err.message ?: err.javaClass.simpleName}"
        }

        if (bootstrapErr != null) {
            return@withContext BackendVerificationReport(
                ok = false,
                normalizedBaseUrl = base,
                wsUrl = valid.wsUrl,
                errorMessage = bootstrapErr,
            )
        }

        val latencyMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(1L)
        AppLogger.i(
            "Network",
            "Verified Inertia backend URL: $base (service=${healthCheck.serviceName}, db=${healthCheck.dbDialect}, ${latencyMs}ms)",
        )
        BackendVerificationReport(
            ok = true,
            normalizedBaseUrl = base,
            wsUrl = valid.wsUrl,
            serviceName = healthCheck.serviceName,
            dbDialect = healthCheck.dbDialect,
            gmapsConfigured = healthCheck.gmapsConfigured,
            latencyMs = latencyMs,
        )
    }

    /**
     * Persists a verified backend Base URL. Returns true if the effective URL changed
     * (caller should reset any active session bound to the previous server).
     */
    fun applyVerifiedBackendUrl(normalizedBaseUrl: String, wsUrl: String): Boolean {
        val previous = getEffectiveBaseUrl()
        val changed = !previous.equals(normalizedBaseUrl.trimEnd('/'), ignoreCase = true)
        prefs.edit()
            .putString(PREF_CUSTOM_BASE_URL, normalizedBaseUrl.trimEnd('/'))
            .putString(PREF_CUSTOM_WS_URL, wsUrl)
            .apply()
        AppLogger.i("Network", "Saved custom backend URL: ${normalizedBaseUrl.trimEnd('/')} (changed=$changed)")
        if (changed) {
            clearSession()
        }
        return changed
    }

    fun resetBackendUrlToDefault(): Boolean {
        val previous = getEffectiveBaseUrl()
        prefs.edit()
            .remove(PREF_CUSTOM_BASE_URL)
            .remove(PREF_CUSTOM_WS_URL)
            .apply()
        val next = getEffectiveBaseUrl()
        val changed = !previous.equals(next, ignoreCase = true)
        AppLogger.i("Network", "Reset backend URL to default: $next (changed=$changed)")
        if (changed) {
            clearSession()
        }
        return changed
    }

    fun clearSession() {
        webSocket?.close(1000, "logout")
        webSocket = null
        val savedCode = prefs.getString("device_code", null)
        val customBase = prefs.getString(PREF_CUSTOM_BASE_URL, null)
        val customWs = prefs.getString(PREF_CUSTOM_WS_URL, null)
        prefs.edit().clear().apply {
            if (!savedCode.isNullOrBlank()) putString("device_code", savedCode)
            if (!customBase.isNullOrBlank()) putString(PREF_CUSTOM_BASE_URL, customBase)
            if (!customWs.isNullOrBlank()) putString(PREF_CUSTOM_WS_URL, customWs)
        }.apply()
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        val refresh = getRefreshToken()
        if (refresh.isNotBlank()) {
            val payload = JSONObject().apply { put("refreshToken", refresh) }.toString()
            val req = Request.Builder()
                .url("${getEffectiveBaseUrl()}/api/v1/auth/logout")
                .post(payload.toRequestBody(JSON_MEDIA))
                .build()
            runCatching { client.newCall(req).execute().close() }
        }
        clearSession()
    }

    suspend fun login(email: String, password: String): AuthUser = withContext(Dispatchers.IO) {
        val bodyJson = JSONObject().apply {
            put("email", email)
            put("password", password)
        }.toString()

        val req = Request.Builder()
            .url("${getEffectiveBaseUrl()}/api/v1/auth/login")
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()

        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val err = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                val msg = err?.ifBlank { null } ?: "Authentication failed (${res.code})"
                AppLogger.w("Auth", "Login failed (${res.code}): $msg")
                throw IllegalStateException(msg)
            }
            AppLogger.i("Auth", "User signed in successfully against ${getEffectiveBaseUrl()}")
            persistTokenPayload(JSONObject(raw))
        }
    }

    suspend fun register(fullName: String, email: String, password: String): AuthUser = withContext(Dispatchers.IO) {
        val bodyJson = JSONObject().apply {
            put("fullName", fullName)
            put("email", email)
            put("password", password)
        }.toString()

        val req = Request.Builder()
            .url("${getEffectiveBaseUrl()}/api/v1/auth/register")
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .build()

        client.newCall(req).execute().use { res ->
            val raw = res.body?.string().orEmpty()
            if (!res.isSuccessful) {
                val err = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                throw IllegalStateException(err?.ifBlank { null } ?: "Registration failed (${res.code})")
            }
            persistTokenPayload(JSONObject(raw))
        }
    }

    @Synchronized
    private fun refreshAccessTokenSync(): Boolean {
        val refresh = getRefreshToken()
        if (refresh.isBlank()) return false

        val payload = JSONObject().apply { put("refreshToken", refresh) }.toString()
        val req = Request.Builder()
            .url("${getEffectiveBaseUrl()}/api/v1/auth/refresh")
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()

        return runCatching {
            client.newCall(req).execute().use { res ->
                if (!res.isSuccessful) return@use false
                val raw = res.body?.string().orEmpty()
                persistTokenPayload(JSONObject(raw))
                true
            }
        }.getOrDefault(false)
    }

    private fun persistTokenPayload(json: JSONObject): AuthUser {
        val userObj = json.getJSONObject("user")
        val user = AuthUser(
            id = userObj.getString("id"),
            email = userObj.getString("email"),
            fullName = userObj.getString("fullName"),
            role = userObj.getString("role"),
        )
        prefs.edit()
            .putString("access_token", json.getString("accessToken"))
            .putString("refresh_token", json.getString("refreshToken"))
            .putString("user_id", user.id)
            .putString("user_email", user.email)
            .putString("user_name", user.fullName)
            .putString("user_role", user.role)
            .apply()
        return user
    }

    suspend fun resolveActiveBuildingId(): String = withContext(Dispatchers.IO) {
        val fallback = getActiveBuildingId()
        var token = getAccessToken()
        if (token.isBlank()) return@withContext fallback

        val buildReq = { bearer: String ->
            Request.Builder()
                .url("${getEffectiveBaseUrl()}/api/v1/buildings")
                .header("Authorization", "Bearer $bearer")
                .build()
        }

        val resolved = runCatching {
            var response = client.newCall(buildReq(token)).execute()
            if (response.code == 401 && refreshAccessTokenSync()) {
                response.close()
                token = getAccessToken()
                response = client.newCall(buildReq(token)).execute()
            }
            response.use { res ->
                if (!res.isSuccessful) return@use null
                val arr = JSONArray(res.body?.string().orEmpty())
                if (arr.length() == 0) return@use null
                var foundFallback = false
                for (i in 0 until arr.length()) {
                    if (arr.getJSONObject(i).optString("id") == fallback) {
                        foundFallback = true
                        break
                    }
                }
                if (foundFallback) fallback else arr.getJSONObject(0).optString("id").ifBlank { null }
            }
        }.getOrNull() ?: fallback

        prefs.edit().putString("active_building_id", resolved).apply()
        resolved
    }

    suspend fun syncBuildingBundle(buildingId: String = getActiveBuildingId()): BuildingBundle? =
        withContext(Dispatchers.IO) {
            var token = getAccessToken()
            if (token.isBlank()) return@withContext bundleDb.loadBundle(buildingId)

            val buildReq = { bearer: String ->
                Request.Builder()
                    .url("${getEffectiveBaseUrl()}/api/v1/buildings/$buildingId/bundle")
                    .header("Authorization", "Bearer $bearer")
                    .build()
            }

            runCatching {
                var response = client.newCall(buildReq(token)).execute()
                if (response.code == 401 && refreshAccessTokenSync()) {
                    response.close()
                    token = getAccessToken()
                    response = client.newCall(buildReq(token)).execute()
                }
                response.use { res ->
                    if (!res.isSuccessful) return@use null
                    val raw = res.body?.string().orEmpty()
                    val parsed = BundleDatabase.parseBundle(raw)
                    bundleDb.saveBundleJson(buildingId, parsed.bundleVersion, raw)
                    prefs.edit().putString("active_building_id", buildingId).apply()
                    parsed
                }
            }.getOrNull() ?: bundleDb.loadBundle(buildingId)
        }

    fun connectTelemetryStream(onConnectionChanged: (Boolean) -> Unit) {
        val token = getAccessToken()
        if (token.isBlank()) return
        webSocket?.close(1000, "reconnect")
        val encoded = URLEncoder.encode(token, "UTF-8")
        val req = Request.Builder()
            .url("${getEffectiveWsUrl()}?token=$encoded")
            .build()

        webSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                AppLogger.i("Network", "WebSocket telemetry stream opened")
                onConnectionChanged(true)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                AppLogger.w("Network", "WebSocket telemetry closed (code=$code, reason=$reason)")
                onConnectionChanged(false)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                AppLogger.logThrottled(
                    "ws_failure",
                    4000L,
                    LogLevel.WARN,
                    "Network",
                    "WebSocket telemetry error (http=${response?.code}): ${t.message}",
                    t,
                )
                onConnectionChanged(false)
            }
        })
    }

    fun disconnectTelemetryStream() {
        webSocket?.close(1000, "destroy")
        webSocket = null
    }

    private fun readBatteryPercent(): Int {
        val bm = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return 100
        val cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (cap in 0..100) cap else 100
    }

    fun sendTelemetryTick(pose: PoseEstimate, qrRelockCode: String? = null) {
        val rssiObj = JSONObject().apply {
            pose.wifiRssi.forEach { (bssid, dbm) -> put(bssid, dbm) }
        }
        val particlesArr = JSONArray().apply {
            pose.particles.forEach { pt ->
                put(JSONObject().apply {
                    put("x", pt.x)
                    put("y", pt.y)
                })
            }
        }

        val hardwareModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val payload = JSONObject().apply {
            put("type", "telemetry_uplink")
            put("deviceCode", getOrCreateDeviceCode())
            put("buildingId", getActiveBuildingId())
            put("hardwareModel", hardwareModel)
            put("floorCode", pose.floorCode)
            put("mode", pose.mode)
            put("xM", pose.xM)
            put("yM", pose.yM)
            put("headingDeg", pose.headingDeg)
            put("accuracyM", pose.accuracyM)
            put("particleConfidence", pose.particleConfidence)
            put("weinbergK", pose.weinbergK)
            put("stepLengthM", pose.stepLengthM)
            put("baroHpa", pose.baroHpa)
            put("imuAccelRms", pose.imuAccelRms)
            put("wifiApCount", pose.wifiApCount)
            put("wifiRssi", rssiObj)
            put("particles", particlesArr)
            put("gnssState", pose.gnssState)
            put("batteryPct", readBatteryPercent())
            if (!qrRelockCode.isNullOrBlank()) {
                put("qrRelockCode", qrRelockCode)
            }
        }.toString()

        if (webSocket?.send(payload) == true) return

        val token = getAccessToken()
        if (token.isBlank()) return
        val req = Request.Builder()
            .url("${getEffectiveBaseUrl()}/api/v1/fleet/telemetry")
            .header("Authorization", "Bearer $token")
            .post(payload.toRequestBody(JSON_MEDIA))
            .build()
        client.newCall(req).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) = Unit
            override fun onResponse(call: okhttp3.Call, response: Response) {
                if (response.code == 401 && refreshAccessTokenSync()) {
                    response.close()
                    val refreshed = getAccessToken()
                    if (refreshed.isNotBlank()) {
                        val retryReq = req.newBuilder().header("Authorization", "Bearer $refreshed").build()
                        runCatching { client.newCall(retryReq).execute().close() }
                    }
                } else {
                    response.close()
                }
            }
        })
    }

    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val PREF_CUSTOM_BASE_URL = "custom_backend_base_url"
        private const val PREF_CUSTOM_WS_URL = "custom_backend_ws_url"
    }
}
