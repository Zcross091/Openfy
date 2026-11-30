package com.openfy.music.util

/**
 * Multiplatform credential encryption helper so stored session cookies (sp_dc, YouTube SAPISID,
 * OAuth tokens) are never persisted in plaintext inside SharedPreferences, Windows Registry, or plists.
 */
expect object CookieCrypto {
    fun encrypt(plaintext: String): String
    fun decrypt(ciphertext: String): String?
}
