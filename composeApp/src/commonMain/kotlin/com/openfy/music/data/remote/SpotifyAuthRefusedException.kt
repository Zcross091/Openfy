package com.openfy.music.data.remote

/**
 * Thrown when Spotify refuses an authenticated token request (HTTP 401 or anonymous token).
 * Mirrors ShadeTube's AuthError(refused=true) — signals the caller must re-login.
 */
class SpotifyAuthRefusedException(message: String, val statusCode: Int = 0) : Exception(message)
