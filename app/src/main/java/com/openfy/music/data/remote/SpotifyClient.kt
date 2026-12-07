package com.openfy.music.data.remote

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.openfy.music.OpenfyApplication
import com.openfy.music.data.model.Album
import com.openfy.music.data.model.Artist
import com.openfy.music.data.model.Playlist
import com.openfy.music.data.model.Track
import com.openfy.music.data.model.UserProfile
import com.openfy.music.util.ArtworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class NuanceSecret(val version: Int, val secret: String)

object SpotifyTotp {
    const val FALLBACK_VERSION = 61
    const val FALLBACK_SECRET =
        "GM3TMMJTGYZTQNZVGM4DINJZHA4TGOBYGMZTCMRTGEYDSMJRHE4TEOBUG4YTCMRUGQ4DQOJUGQYTAMRRGA2TCMJSHE3TCMBY"

    private const val NUANCE_GIST_URL =
        "https://gist.githubusercontent.com/raw/22ed9c6ba463899e933427f7de1f0eef/nuances.json"
    private const val SERVER_TIME_URL = "https://open.spotify.com/api/server-time"
    private const val WEB_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    @Volatile
    private var cachedNuance: NuanceSecret? = null

    fun base32Decode(s: String): ByteArray {
        val out = ArrayList<Byte>((s.length * 5) / 8 + 1)
        var buffer = 0
        var bits = 0
        for (c in s) {
            val v = when (c) {
                in 'A'..'Z' -> c.code - 'A'.code
                in 'a'..'z' -> c.code - 'a'.code
                in '2'..'7' -> c.code - '2'.code + 26
                else -> -1
            }
            if (v < 0) continue
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                bits -= 8
                out.add(((buffer ushr bits) and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }

    fun fetchNuance(client: OkHttpClient, gson: Gson, forceRefresh: Boolean = false): NuanceSecret {
        if (!forceRefresh) {
            cachedNuance?.let { return it }
        }
        var best = NuanceSecret(FALLBACK_VERSION, FALLBACK_SECRET)
        try {
            val url = if (forceRefresh) "$NUANCE_GIST_URL?t=${System.currentTimeMillis()}" else NUANCE_GIST_URL
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", WEB_USER_AGENT)
                .header("Accept", "application/json")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val arr = gson.fromJson(resp.body?.string(), com.google.gson.JsonArray::class.java)
                    var bestV = -1
                    arr?.forEach { elem ->
                        val obj = elem.asJsonObject
                        val v = obj.get("v")?.asInt ?: -1
                        val s = obj.get("s")?.asString.orEmpty()
                        if (v > bestV && s.isNotEmpty()) {
                            bestV = v
                            best = NuanceSecret(v, s)
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Fall back to baked-in v61 nuance secret
        }
        cachedNuance = best
        return best
    }

    fun fetchServerTimeSeconds(client: OkHttpClient, gson: Gson): Long {
        try {
            val req = Request.Builder()
                .url(SERVER_TIME_URL)
                .header("User-Agent", WEB_USER_AGENT)
                .header("Accept", "application/json")
                .header("Referer", "https://open.spotify.com/")
                .header("App-Platform", "WebPlayer")
                .build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val obj = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                    val serverTime = obj?.get("serverTime")?.asLong
                    if (serverTime != null && serverTime > 0) return serverTime
                }
            }
        } catch (_: Exception) {
            // Fall back to local epoch
        }
        return System.currentTimeMillis() / 1000L
    }

    fun generateTotp(
        base32Secret: String = FALLBACK_SECRET,
        unixSeconds: Long = System.currentTimeMillis() / 1000L
    ): String {
        val keyBytes = base32Decode(base32Secret)
        val counter = unixSeconds / 30L
        val buffer = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(counter).array()
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA1"))
        val hash = mac.doFinal(buffer)
        val offset = hash.last().toInt() and 0x0F
        val code = ((hash[offset].toInt() and 0x7F) shl 24) or
            ((hash[offset + 1].toInt() and 0xFF) shl 16) or
            ((hash[offset + 2].toInt() and 0xFF) shl 8) or
            (hash[offset + 3].toInt() and 0xFF)
        val otp = code % 1_000_000
        return String.format(Locale.US, "%06d", otp)
    }
}

object SpotifyClient {
    private val client = OkHttpClient()
    private val gson = Gson()
    private val prefs by lazy {
        OpenfyApplication.instance.getSharedPreferences("spotify_auth", Context.MODE_PRIVATE)
    }

    var accessToken: String?
        get() = prefs.getString("access_token", null)
        set(value) = prefs.edit().putString("access_token", value).apply()

    var spDcCookie: String?
        get() = prefs.getString("sp_dc", null)
        set(value) = prefs.edit().putString("sp_dc", value).apply()

    var tokenExpiryMs: Long
        get() = prefs.getLong("token_expiry", 0L)
        set(value) = prefs.edit().putLong("token_expiry", value).apply()

    var userProfile: UserProfile? = null

    val isConnected: Boolean
        get() = !accessToken.isNullOrEmpty() || !spDcCookie.isNullOrEmpty()

    private data class TokenBundle(
        val accessToken: String,
        val expiresAtMs: Long,
        val isAnonymous: Boolean
    )

    private fun requestToken(spDc: String, forceRefresh: Boolean): TokenBundle? {
        val nuance = SpotifyTotp.fetchNuance(client, gson, forceRefresh)
        val serverTimeSec = SpotifyTotp.fetchServerTimeSeconds(client, gson)
        val totp = SpotifyTotp.generateTotp(nuance.secret, serverTimeSec)

        val hasCookie = spDc.isNotBlank()
        val reason = if (hasCookie) "transport" else "init"
        val url = "https://open.spotify.com/api/token?reason=$reason&productType=web-player&totp=$totp&totpServer=$totp&totpVer=${nuance.version}"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .header("Referer", "https://open.spotify.com/")
            .header("Accept", "application/json")
            .header("App-Platform", "WebPlayer")
        if (hasCookie) {
            reqBuilder.header("Cookie", "sp_dc=$spDc")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val json = gson.fromJson(resp.body?.string(), JsonObject::class.java) ?: return null
            val token = json.get("accessToken")?.asString ?: return null
            if (token.isEmpty()) return null
            val expiry = json.get("accessTokenExpirationTimestampMs")?.asLong
                ?: (System.currentTimeMillis() + 3600_000L)
            val isAnonymous = json.get("isAnonymous")?.asBoolean == true
            return TokenBundle(token, expiry, isAnonymous)
        }
    }

    /**
     * Exchanges a persistent Spotify web session cookie (sp_dc) for an official Web Player Bearer Access Token
     * using server-synced TOTP and rotating nuance secrets.
     */
    suspend fun exchangeCookieForAccessToken(spDc: String): Boolean = withContext(Dispatchers.IO) {
        val cleanCookie = spDc.trim().removePrefix("sp_dc=").trim('"', '\'', ';')
        if (cleanCookie.isEmpty()) return@withContext false

        try {
            val bundle = requestToken(cleanCookie, forceRefresh = false)?.takeIf { !it.isAnonymous }
                ?: requestToken(cleanCookie, forceRefresh = true)?.takeIf { !it.isAnonymous }

            if (bundle != null) {
                spDcCookie = cleanCookie
                accessToken = bundle.accessToken
                tokenExpiryMs = bundle.expiresAtMs
                fetchProfile()
                return@withContext true
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        false
    }

    /**
     * Fetches an anonymous Spotify Web Player Bearer Access Token using server-synced TOTP.
     */
    suspend fun fetchAnonymousAccessToken(): String? = withContext(Dispatchers.IO) {
        try {
            val bundle = requestToken("", forceRefresh = false)
                ?: requestToken("", forceRefresh = true)
            if (bundle != null) {
                accessToken = bundle.accessToken
                tokenExpiryMs = bundle.expiresAtMs
                return@withContext bundle.accessToken
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        null
    }

    /**
     * Ensures the current bearer token is fresh. If expired, automatically refreshes via stored sp_dc cookie
     * or generates a fresh anonymous token.
     */
    suspend fun ensureFreshToken(): String? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!accessToken.isNullOrEmpty() && now < (tokenExpiryMs - 60_000L)) {
            return@withContext accessToken
        }

        val cookie = spDcCookie
        if (!cookie.isNullOrEmpty()) {
            if (exchangeCookieForAccessToken(cookie)) {
                return@withContext accessToken
            }
        }

        // Fallback to anonymous access token so browsing/searching never fails
        fetchAnonymousAccessToken() ?: accessToken
    }

    private fun extractHighestResSpotifyImage(images: com.google.gson.JsonArray?): String? {
        if (images == null || images.size() == 0) return null
        var bestUrl: String? = null
        var maxPixels = -1
        for (i in 0 until images.size()) {
            val obj = images.get(i).asJsonObject
            val width = obj.get("width")?.asInt ?: 0
            val height = obj.get("height")?.asInt ?: 0
            val pixels = width * height
            if (pixels > maxPixels || bestUrl == null) {
                maxPixels = pixels
                bestUrl = obj.get("url")?.asString
            }
        }
        return ArtworkUtils.getHighResArtworkUrl(bestUrl)
    }

    suspend fun fetchProfile(): UserProfile? = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext null
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val id = json.get("id")?.asString ?: "spotify_user"
                val name = json.get("display_name")?.asString ?: "Spotify User"
                val images = json.getAsJsonArray("images")
                val avatar = extractHighestResSpotifyImage(images)

                val profile = UserProfile(id, name, avatarUrl = avatar)
                userProfile = profile
                return@withContext profile
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        null
    }

    suspend fun getLikedTracks(limit: Int = 50, offset: Int = 0): List<Track> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext emptyList()
        val tracks = mutableListOf<Track>()
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/tracks?limit=$limit&offset=$offset")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonArray("items") ?: return@withContext emptyList()
                for (item in items) {
                    val t = item.asJsonObject.getAsJsonObject("track") ?: continue
                    val id = t.get("id")?.asString ?: continue
                    val title = t.get("name")?.asString ?: "Unknown"

                    val artistsList = mutableListOf<Artist>()
                    t.getAsJsonArray("artists")?.forEach {
                        val a = it.asJsonObject
                        artistsList.add(Artist(a.get("id")?.asString, a.get("name")?.asString ?: ""))
                    }

                    val albumObj = t.getAsJsonObject("album")
                    val albumName = albumObj?.get("name")?.asString ?: ""
                    val albumImages = albumObj?.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(albumImages)
                    val album = Album(name = albumName, coverUrl = cover)

                    val duration = (t.get("duration_ms")?.asInt ?: 0) / 1000

                    tracks.add(
                        Track(
                            id = id,
                            title = title,
                            artists = artistsList,
                            album = album,
                            durationSeconds = duration,
                            coverUrl = cover,
                            source = "spotify",
                            spotifyId = id,
                            isLiked = true
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        tracks
    }

    /**
     * Progressively loads all Liked Songs from Spotify: delivers the first 50 items immediately
     * so UI opens without delay, then continues streaming remaining pages in background.
     */
    suspend fun getAllLikedTracksProgressive(
        onBatchLoaded: (List<Track>) -> Unit
    ) = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext
        val allTracks = mutableListOf<Track>()
        var offset = 0
        val pageSize = 50
        var total = Int.MAX_VALUE

        while (offset < total) {
            try {
                val req = Request.Builder()
                    .url("https://api.spotify.com/v1/me/tracks?limit=$pageSize&offset=$offset")
                    .header("Authorization", "Bearer $token")
                    .build()
                val resp = client.newCall(req).execute()
                if (!resp.isSuccessful) break
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                total = json.get("total")?.asInt ?: 0
                val items = json.getAsJsonArray("items") ?: break
                if (items.size() == 0) break

                val batch = mutableListOf<Track>()
                for (item in items) {
                    val t = item.asJsonObject.getAsJsonObject("track") ?: continue
                    val id = t.get("id")?.asString ?: continue
                    val title = t.get("name")?.asString ?: "Unknown"

                    val artistsList = mutableListOf<Artist>()
                    t.getAsJsonArray("artists")?.forEach {
                        val a = it.asJsonObject
                        artistsList.add(Artist(a.get("id")?.asString, a.get("name")?.asString ?: ""))
                    }

                    val albumObj = t.getAsJsonObject("album")
                    val albumName = albumObj?.get("name")?.asString ?: ""
                    val albumImages = albumObj?.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(albumImages)
                    val album = Album(name = albumName, coverUrl = cover)
                    val duration = (t.get("duration_ms")?.asInt ?: 0) / 1000

                    batch.add(
                        Track(
                            id = id,
                            title = title,
                            artists = artistsList,
                            album = album,
                            durationSeconds = duration,
                            coverUrl = cover,
                            source = "spotify",
                            spotifyId = id,
                            isLiked = true
                        )
                    )
                }

                allTracks.addAll(batch)
                onBatchLoaded(allTracks.toList())
                offset += pageSize
            } catch (e: Exception) {
                e.printStackTrace()
                break
            }
        }
    }

    suspend fun getUserPlaylists(limit: Int = 50, offset: Int = 0): List<Playlist> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext emptyList()
        val playlists = mutableListOf<Playlist>()
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/playlists?limit=$limit&offset=$offset")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonArray("items") ?: return@withContext emptyList()
                for (item in items) {
                    val obj = item.asJsonObject
                    val id = obj.get("id")?.asString ?: continue
                    val title = obj.get("name")?.asString ?: "Untitled Playlist"
                    val desc = obj.get("description")?.asString
                    val images = obj.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(images)
                    val count = obj.getAsJsonObject("tracks")?.get("total")?.asInt ?: 0

                    playlists.add(
                        Playlist(
                            id = id,
                            title = title,
                            description = desc,
                            coverUrl = cover,
                            trackCount = count,
                            source = "spotify"
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        playlists
    }

    suspend fun getAllUserPlaylistsProgressive(
        onBatchLoaded: (List<Playlist>) -> Unit
    ) = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext
        val allPlaylists = mutableListOf<Playlist>()
        var offset = 0
        val pageSize = 50
        var total = Int.MAX_VALUE

        while (offset < total) {
            try {
                val req = Request.Builder()
                    .url("https://api.spotify.com/v1/me/playlists?limit=$pageSize&offset=$offset")
                    .header("Authorization", "Bearer $token")
                    .build()
                val resp = client.newCall(req).execute()
                if (!resp.isSuccessful) break
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                total = json.get("total")?.asInt ?: 0
                val items = json.getAsJsonArray("items") ?: break
                if (items.size() == 0) break

                val batch = mutableListOf<Playlist>()
                for (item in items) {
                    val obj = item.asJsonObject
                    val id = obj.get("id")?.asString ?: continue
                    val title = obj.get("name")?.asString ?: "Untitled Playlist"
                    val desc = obj.get("description")?.asString
                    val images = obj.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(images)
                    val count = obj.getAsJsonObject("tracks")?.get("total")?.asInt ?: 0

                    batch.add(
                        Playlist(
                            id = id,
                            title = title,
                            description = desc,
                            coverUrl = cover,
                            trackCount = count,
                            source = "spotify"
                        )
                    )
                }
                allPlaylists.addAll(batch)
                onBatchLoaded(allPlaylists.toList())
                offset += pageSize
            } catch (e: Exception) {
                e.printStackTrace()
                break
            }
        }
    }

    suspend fun getFollowedArtists(limit: Int = 50): List<Artist> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext emptyList()
        val artists = mutableListOf<Artist>()
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/following?type=artist&limit=$limit")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonObject("artists")?.getAsJsonArray("items") ?: return@withContext emptyList()
                for (item in items) {
                    val obj = item.asJsonObject
                    val id = obj.get("id")?.asString ?: continue
                    val name = obj.get("name")?.asString ?: "Unknown Artist"
                    val images = obj.getAsJsonArray("images")
                    val avatar = extractHighestResSpotifyImage(images)
                    val followers = obj.getAsJsonObject("followers")?.get("total")?.asInt ?: 0
                    artists.add(Artist(id = id, name = name, avatarUrl = avatar, followers = followers))
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        artists
    }

    suspend fun getSavedAlbums(limit: Int = 50, offset: Int = 0): List<Album> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext emptyList()
        val albums = mutableListOf<Album>()
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/albums?limit=$limit&offset=$offset")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonArray("items") ?: return@withContext emptyList()
                for (item in items) {
                    val albumObj = item.asJsonObject.getAsJsonObject("album") ?: continue
                    val id = albumObj.get("id")?.asString ?: continue
                    val name = albumObj.get("name")?.asString ?: "Unknown Album"
                    val images = albumObj.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(images)
                    val artistName = albumObj.getAsJsonArray("artists")?.firstOrNull()?.asJsonObject?.get("name")?.asString
                    val releaseDate = albumObj.get("release_date")?.asString
                    val releaseYear = releaseDate?.take(4)
                    albums.add(Album(id = id, name = name, coverUrl = cover, artistName = artistName, releaseYear = releaseYear))
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        albums
    }

    suspend fun getRecentlyPlayed(limit: Int = 20): List<Track> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext emptyList()
        val tracks = mutableListOf<Track>()
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/player/recently-played?limit=$limit")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonArray("items") ?: return@withContext emptyList()
                for (item in items) {
                    val t = item.asJsonObject.getAsJsonObject("track") ?: continue
                    val id = t.get("id")?.asString ?: continue
                    val title = t.get("name")?.asString ?: "Unknown"

                    val artistsList = mutableListOf<Artist>()
                    t.getAsJsonArray("artists")?.forEach {
                        val a = it.asJsonObject
                        artistsList.add(Artist(a.get("id")?.asString, a.get("name")?.asString ?: ""))
                    }

                    val albumObj = t.getAsJsonObject("album")
                    val albumName = albumObj?.get("name")?.asString ?: ""
                    val albumImages = albumObj?.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(albumImages)
                    val album = Album(name = albumName, coverUrl = cover)
                    val duration = (t.get("duration_ms")?.asInt ?: 0) / 1000

                    tracks.add(
                        Track(
                            id = id,
                            title = title,
                            artists = artistsList,
                            album = album,
                            durationSeconds = duration,
                            coverUrl = cover,
                            source = "spotify",
                            spotifyId = id
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        tracks
    }

    suspend fun searchSpotifyTracks(query: String, limit: Int = 20): List<Track> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext emptyList()
        val tracks = mutableListOf<Track>()
        try {
            val encoded = java.net.URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/search?q=$encoded&type=track&limit=$limit")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonObject("tracks")?.getAsJsonArray("items") ?: return@withContext emptyList()
                for (item in items) {
                    val t = item.asJsonObject
                    val id = t.get("id")?.asString ?: continue
                    val title = t.get("name")?.asString ?: "Unknown"

                    val artistsList = mutableListOf<Artist>()
                    t.getAsJsonArray("artists")?.forEach {
                        val a = it.asJsonObject
                        artistsList.add(Artist(a.get("id")?.asString, a.get("name")?.asString ?: ""))
                    }

                    val albumObj = t.getAsJsonObject("album")
                    val albumName = albumObj?.get("name")?.asString ?: ""
                    val albumImages = albumObj?.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(albumImages)
                    val album = Album(name = albumName, coverUrl = cover)
                    val duration = (t.get("duration_ms")?.asInt ?: 0) / 1000

                    tracks.add(
                        Track(
                            id = id,
                            title = title,
                            artists = artistsList,
                            album = album,
                            durationSeconds = duration,
                            coverUrl = cover,
                            source = "spotify",
                            spotifyId = id
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        tracks
    }

    suspend fun getPlaylistTracks(playlistId: String, limit: Int = 50): List<Track> = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext emptyList()
        val tracks = mutableListOf<Track>()
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/playlists/$playlistId/tracks?limit=$limit")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonArray("items") ?: return@withContext emptyList()
                for (item in items) {
                    val t = item.asJsonObject.getAsJsonObject("track") ?: continue
                    val id = t.get("id")?.asString ?: continue
                    val title = t.get("name")?.asString ?: "Unknown"

                    val artistsList = mutableListOf<Artist>()
                    t.getAsJsonArray("artists")?.forEach {
                        val a = it.asJsonObject
                        artistsList.add(Artist(a.get("id")?.asString, a.get("name")?.asString ?: ""))
                    }

                    val albumObj = t.getAsJsonObject("album")
                    val albumName = albumObj?.get("name")?.asString ?: ""
                    val albumImages = albumObj?.getAsJsonArray("images")
                    val cover = extractHighestResSpotifyImage(albumImages)
                    val album = Album(name = albumName, coverUrl = cover)
                    val duration = (t.get("duration_ms")?.asInt ?: 0) / 1000

                    tracks.add(
                        Track(
                            id = id,
                            title = title,
                            artists = artistsList,
                            album = album,
                            durationSeconds = duration,
                            coverUrl = cover,
                            source = "spotify",
                            spotifyId = id
                        )
                    )
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        tracks
    }

    suspend fun saveTrack(track: Track): Boolean = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext false
        var spotifyId = track.spotifyId
        if (spotifyId == null) {
            spotifyId = searchTrackId(track.title, track.artistNames)
        }
        if (spotifyId == null) return@withContext false

        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/tracks?ids=$spotifyId")
                .header("Authorization", "Bearer $token")
                .put("".toRequestBody("application/json".toMediaType()))
                .build()
            val resp = client.newCall(req).execute()
            return@withContext resp.isSuccessful
        } catch (e: Exception) {
            e.printStackTrace()
        }
        false
    }

    suspend fun removeTrack(track: Track): Boolean = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext false
        val spotifyId = track.spotifyId ?: track.id
        try {
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/tracks?ids=$spotifyId")
                .header("Authorization", "Bearer $token")
                .delete()
                .build()
            val resp = client.newCall(req).execute()
            return@withContext resp.isSuccessful
        } catch (e: Exception) {
            e.printStackTrace()
        }
        false
    }

    suspend fun createPlaylist(name: String, description: String = ""): Playlist? = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext null
        try {
            val payload = JsonObject().apply {
                addProperty("name", name)
                addProperty("description", description)
                addProperty("public", false)
            }
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/me/playlists")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val id = json.get("id")?.asString ?: return@withContext null
                val title = json.get("name")?.asString ?: name
                val desc = json.get("description")?.asString
                return@withContext Playlist(
                    id = id,
                    title = title,
                    description = desc,
                    coverUrl = null,
                    trackCount = 0,
                    source = "spotify"
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        null
    }

    suspend fun addTrackToPlaylist(playlistId: String, track: Track): Boolean = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext false
        var spotifyId = track.spotifyId
        if (spotifyId == null) {
            spotifyId = searchTrackId(track.title, track.artistNames)
        }
        if (spotifyId == null) return@withContext false

        try {
            val payload = JsonObject().apply {
                val uris = com.google.gson.JsonArray().apply {
                    add("spotify:track:$spotifyId")
                }
                add("uris", uris)
            }
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/playlists/$playlistId/tracks")
                .header("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            val resp = client.newCall(req).execute()
            return@withContext resp.isSuccessful
        } catch (e: Exception) {
            e.printStackTrace()
        }
        false
    }

    private suspend fun searchTrackId(title: String, artist: String): String? = withContext(Dispatchers.IO) {
        val token = ensureFreshToken() ?: return@withContext null
        try {
            val query = "track:$title artist:$artist"
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/search?q=${java.net.URLEncoder.encode(query, "UTF-8")}&type=track&limit=1")
                .header("Authorization", "Bearer $token")
                .build()
            val resp = client.newCall(req).execute()
            if (resp.isSuccessful) {
                val json = gson.fromJson(resp.body?.string(), JsonObject::class.java)
                val items = json.getAsJsonObject("tracks")?.getAsJsonArray("items")
                return@withContext items?.firstOrNull()?.asJsonObject?.get("id")?.asString
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        null
    }

    fun disconnect() {
        accessToken = null
        spDcCookie = null
        tokenExpiryMs = 0L
        userProfile = null
    }
}
