package com.openfy.music.data.remote

import com.openfy.music.util.PlatformTime
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonElement

/**
 * Port of ShadeTube's fetchNuance().
 *
 * Fetches the rotating nuance secret from a GitHub gist with a baked-in v61 fallback.
 * Selects the highest version from the gist array (each entry has `v` and `s` fields).
 * Caches in memory with a Mutex; supports force refresh for retry logic.
 */
object SpotifyNuanceManager {
    private val NUANCE_GIST_URL: String
        get() = "https://gist.githubusercontent.com/raw/22ed9c6ba463899e933427f7de1f0eef/nuances.json?t=${PlatformTime.currentTimeMillis()}"

    // Baked-in v61 fallback secret (ShadeTube)
    private const val FALLBACK_SECRET = "GM3TMMJTGYZTQNZVGM4DINJZHA4TGOBYGMZTCMRTGEYDSMJRHE4TEOBUG4YTCMRUGQ4DQOJUGQYTAMRRGA2TCMJSHE3TCMBY"
    private const val FALLBACK_VERSION = 61

    private val mutex = Mutex()
    private var cachedNuance: Nuance? = null

    data class Nuance(val version: Int, val secret: String)

    suspend fun getNuance(forceRefresh: Boolean = false): Nuance = mutex.withLock {
        if (!forceRefresh && cachedNuance != null) {
            return@withLock cachedNuance!!
        }

        val fetched = tryFetchNuance()
        val nuance = if (fetched != null) fetched else Nuance(FALLBACK_VERSION, FALLBACK_SECRET)
        cachedNuance = nuance
        return@withLock nuance
    }

    private suspend fun tryFetchNuance(): Nuance? = withContext(Dispatchers.Default) {
        try {
            val url = NUANCE_GIST_URL
            val resp = NetworkClient.client.get(url) {
                header("Accept", "application/json")
                header("User-Agent", "Openfy-Nuance/1.0")
            }
            if (resp.status.value in 200..299) {
                val body = resp.bodyAsText()
                val json = NetworkClient.json.parseToJsonElement(body)
                if (json is JsonObject) {
                    val nuances = json["nuances"]?.jsonArray ?: return@withContext null

                    var best: Nuance? = null
                    for (item in nuances) {
                        val obj = item.jsonObject
                        val v = obj["v"]?.jsonPrimitive?.intOrNull ?: continue
                        val s = obj["s"]?.jsonPrimitive?.contentOrNull ?: continue
                        if (best == null || v > best.version) {
                            best = Nuance(v, s)
                        }
                    }
                    return@withContext best
                }
            }
        } catch (e: Exception) {
            println("[SpotifyNuanceManager] fetch failed: ${e.message}")
        }
        null
    }
}
