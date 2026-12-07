package com.openfy.music.data.remote

import com.openfy.music.util.PlatformTime
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

import kotlinx.serialization.json.JsonElement

/**
 * Port of ShadeTube's fetchServerTimeSeconds().
 *
 * Fetches https://open.spotify.com/api/server-time and parses the `serverTime` field
 * (Unix timestamp in seconds). Caches for 5 minutes, falls back to local clock on failure.
 */
object SpotifyServerTime {
    private const val SERVER_TIME_URL = "https://open.spotify.com/api/server-time"
    private const val CACHE_TTL_MS = 5L * 60_000L

    private var cachedServerTime: Long = 0L
    private var cachedAtMs: Long = 0L

    suspend fun getServerTimeSeconds(forceRefresh: Boolean = false): Long = withContext(Dispatchers.Default) {
        val now = PlatformTime.currentTimeMillis()
        if (!forceRefresh && cachedAtMs > 0L && (now - cachedAtMs) < CACHE_TTL_MS) {
            return@withContext cachedServerTime
        }

        val fetched = try {
            val resp = NetworkClient.client.get(SERVER_TIME_URL) {
                header("Accept", "application/json")
                header("User-Agent", "Openfy-ServerTime/1.0")
            }
            if (resp.status.value in 200..299) {
                val json = NetworkClient.json.parseToJsonElement(resp.bodyAsText()).jsonObject
                json["serverTime"]?.jsonPrimitive?.longOrNull
            } else {
                null
            }
        } catch (e: Exception) {
            println("[SpotifyServerTime] fetch failed: ${e.message}")
            null
        }

        if (fetched != null) {
            cachedServerTime = fetched
            cachedAtMs = now
            return@withContext fetched
        }

        // Fallback to local clock
        val local = PlatformTime.currentTimeSeconds()
        cachedServerTime = local
        cachedAtMs = now
        return@withContext local
    }
}
