package com.openfy.music.data.remote

import com.openfy.music.data.SettingsManager
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.util.date.getTimeMillis
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class RemoteConfig(
    val configVersion: Int = 1,
    val spotifyTotpSecret: String = ",7/*F(\"rLJ2oxaKL^f+E1xvP@N",
    val spotifyTotpVersion: Int = 61,
    val fallbackVisitorData: String = "CgtsODE2NnBuLXc1QSiI1OfXBjIKCgJJThIEGgAgJ2KrAg==",
    val fallbackSignatureTimestamp: Int = 20768,
    val searchBackendUrl: String = "",
    val saavnDesKey: String = "38346591",
    val youtubeClientVersions: Map<String, String> = mapOf(
        "ANDROID_VR" to "1.65.10",
        "ANDROID_MUSIC" to "7.27.52",
        "IOS" to "20.10.1",
        "WEB_REMIX" to "1.20241110.01.00",
        "TVHTML5" to "7.20230405.08.01",
        "VISIONOS" to "0.1",
        "TVHTML5_SIMPLY" to "1.0",
        "IOS_MUSIC" to "7.01.05"
    )
) {
    fun ytClientVersion(key: String, default: String): String {
        return youtubeClientVersions[key]?.takeIf { it.isNotBlank() } ?: default
    }
}

/**
 * Loads over-the-air runtime parameters (Spotify TOTP seed/version, InnerTube client versions,
 * fallback STS) from GitHub raw config with local cache and safe compile-time defaults.
 */
object RemoteConfigManager {
    private const val REMOTE_CONFIG_URL =
        "https://raw.githubusercontent.com/Zcross091/Openfy/main/.github/remote-config.json"
    private const val KEY_CACHED_JSON = "remote_config_json"
    private const val KEY_FETCHED_MS = "remote_config_fetched_ms"
    private const val CACHE_TTL_MS = 6 * 3600_000L

    private val settings get() = SettingsManager.settings

    private val _current = MutableStateFlow(loadInitialConfig())
    val current = _current.asStateFlow()

    internal fun parseConfigJson(rawJson: String): RemoteConfig? {
        return try {
            NetworkClient.json.decodeFromString(RemoteConfig.serializer(), rawJson)
        } catch (e: Exception) {
            println("[RemoteConfigManager] parse failed: ${e.message}")
            null
        }
    }

    private fun loadInitialConfig(): RemoteConfig {
        return try {
            val cached = settings.getStringOrNull(KEY_CACHED_JSON)
            if (!cached.isNullOrBlank()) parseConfigJson(cached) ?: RemoteConfig()
            else RemoteConfig()
        } catch (_: Exception) {
            RemoteConfig()
        }
    }

    suspend fun refresh(force: Boolean = false): RemoteConfig = withContext(Dispatchers.Default) {
        val now = getTimeMillis()
        val lastFetched = try {
            settings.getLong(KEY_FETCHED_MS, 0L)
        } catch (_: Exception) {
            0L
        }
        if (!force && lastFetched > 0L && (now - lastFetched) < CACHE_TTL_MS) {
            return@withContext _current.value
        }

        try {
            val resp = NetworkClient.client.get(REMOTE_CONFIG_URL) {
                header("Accept", "application/json")
                header("User-Agent", "Openfy-RemoteConfig/1.0")
            }
            if (resp.status.value in 200..299) {
                val body = resp.bodyAsText()
                val parsed = parseConfigJson(body)
                if (parsed != null) {
                    _current.value = parsed
                    try {
                        settings.putString(KEY_CACHED_JSON, body)
                        settings.putLong(KEY_FETCHED_MS, now)
                    } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            println("[RemoteConfigManager] remote fetch skipped/failed: ${e.message}")
        }
        _current.value
    }
}
