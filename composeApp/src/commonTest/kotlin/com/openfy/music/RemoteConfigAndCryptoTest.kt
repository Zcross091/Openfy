package com.openfy.music

import com.openfy.music.data.MapSettings
import com.openfy.music.data.SettingsManager
import com.openfy.music.data.remote.RemoteConfigManager
import com.openfy.music.util.CookieCrypto
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RemoteConfigAndCryptoTest {
    private lateinit var testSettings: MapSettings

    @BeforeTest
    fun setUp() {
        testSettings = MapSettings()
        SettingsManager.initSettings(testSettings)
    }

    @AfterTest
    fun tearDown() {
        testSettings.clear()
    }

    @Test
    fun parsesRemoteConfigJsonAndAppliesOverrides() {
        val raw = """
            {
              "configVersion": 2,
              "spotifyTotpSecret": "NEW_SECRET_ABC",
              "spotifyTotpVersion": 65,
              "fallbackVisitorData": "CgtNEW_VISITOR",
              "fallbackSignatureTimestamp": 21000,
              "searchBackendUrl": "https://api.example.com",
              "youtubeClientVersions": {
                "WEB_REMIX": "1.20260101.01.00",
                "IOS_MUSIC": "8.10.0"
              }
            }
        """.trimIndent()

        val cfg = RemoteConfigManager.parseConfigJson(raw)
        assertNotNull(cfg)
        assertEquals(2, cfg.configVersion)
        assertEquals("NEW_SECRET_ABC", cfg.spotifyTotpSecret)
        assertEquals(65, cfg.spotifyTotpVersion)
        assertEquals(21000, cfg.fallbackSignatureTimestamp)
        assertEquals("https://api.example.com", cfg.searchBackendUrl)
        assertEquals("1.20260101.01.00", cfg.ytClientVersion("WEB_REMIX", "fallback"))
        assertEquals("8.10.0", cfg.ytClientVersion("IOS_MUSIC", "fallback"))
    }

    @Test
    fun encryptsAndDecryptsCookiesAndMigratesPlaintextLegacyValues() {
        val cookieValue = "sp_dc=AQD_test_secret_cookie_value_12345"

        val encrypted = CookieCrypto.encrypt(cookieValue)
        assertNotEquals(cookieValue, encrypted)
        assertTrue(encrypted.startsWith("ENC:"))
        assertEquals(cookieValue, CookieCrypto.decrypt(encrypted))

        // Verify SettingsManager stores encrypted bytes rather than plaintext
        SettingsManager.putSecureString("spotify_sp_dc", cookieValue)
        val rawStored = testSettings.getStringOrNull("spotify_sp_dc")
        assertNotNull(rawStored)
        assertTrue(rawStored.startsWith("ENC:"))
        assertEquals(cookieValue, SettingsManager.getSecureStringOrNull("spotify_sp_dc"))

        // Verify legacy plaintext cookie is migrated on first read
        testSettings.putString("youtube_cookie", "SAPISID=legacy_plain_val")
        val migratedRead = SettingsManager.getSecureStringOrNull("youtube_cookie")
        assertEquals("SAPISID=legacy_plain_val", migratedRead)
        val storedAfterRead = testSettings.getStringOrNull("youtube_cookie")
        assertNotNull(storedAfterRead)
        assertTrue(storedAfterRead.startsWith("ENC:"))
    }
}
