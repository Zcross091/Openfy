package com.openfy.music.data.remote

import com.openfy.music.util.PlatformTime
import com.openfy.music.util.SyncLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Port of ShadeTube's TokenRefresher.
 *
 * Manages the Spotify Web Player access-token lifecycle with:
 *   * Mutex-protected state and single-flight renewal
 *   * Generation tracking (account switches discard in-flight requests)
 *   * Exponential backoff (first 5s, cap 5min, jitter 0.3)
 *   * Refusal detection (HTTP 401 / anonymous token -> re-login required)
 *   * onFresh callback for UI / AccountManager notification
 *
 * All mutable state is guarded by [mutex]; network I/O is performed outside the lock so
 * concurrent callers are not blocked while a refresh is in flight.
 */
object SpotifyTokenRefresher {

    private val lock = SyncLock()

    // ---- mutable state (guard: mutex) ----
    private var spDc: String? = null
    private var token: TokenBundle? = null
    private val issuedTokens: MutableList<String> = mutableListOf()
    private var generation: Long = 0L
    private var refused: Boolean = false
    private var failures: Int = 0
    private var busy: Boolean = false
    private var backoffReadyAtMs: Long = 0L
    private var backoffDelayMs: Long = FIRST_DELAY_MS

    private var onFresh: ((TokenBundle) -> Unit)? = null

    // ---- constants ----
    private const val FIRST_DELAY_MS = 5_000L
    private const val MAX_DELAY_MS = 5L * 60_000L
    private const val JITTER_FACTOR = 0.3
    private const val MAX_ISSUED = 8
    private const val TOKEN_STALE_MS = 60_000L // refresh 1 minute before expiry

    // ---- public API ----

    /**
     * Called on login / account switch. Stores the cookie + optional token, bumps the
     * generation, and clears refusal / backoff state so the new account starts clean.
     */
    fun reset(spDc: String, token: TokenBundle? = null) {
        lock.withLock {
            this.spDc = spDc
            if (token != null) {
                this.token = token
                addIssuedLocked(token.accessToken)
            }
            generation++
            refused = false
            failures = 0
            busy = false
            backoffDelayMs = FIRST_DELAY_MS
            backoffReadyAtMs = 0L
        }
    }

    /** Clears all session state (logout). */
    fun clear() {
        lock.withLock {
            spDc = null
            token = null
            issuedTokens.clear()
            generation++
            refused = false
            failures = 0
            busy = false
            backoffDelayMs = FIRST_DELAY_MS
            backoffReadyAtMs = 0L
        }
    }

    /**
     * Main entry point. [staleToken] is the token the caller currently holds (or empty).
     *
     * Returns:
     *   [TokenResult.Fresh]      — a usable access token
     *   [TokenResult.Refused]    — session refused (401 / anonymous); re-login required
     *   [TokenResult.Waiting]    — a refresh is in progress or backoff is active
     *   [TokenResult.Failed]     — transient fetch error; will retry after backoff
     */
    suspend fun renew(staleToken: String): TokenResult = withContext(Dispatchers.Default) {
        // Phase 1: quick decision under the lock. Returns null when we should proceed to fetch.
        val earlyResult: TokenResult? = lock.withLock {
            if (refused) {
                return@withLock TokenResult.Refused("Session refused; re-login required")
            }
            if (busy) {
                return@withLock TokenResult.Waiting("Token refresh already in progress")
            }
            val now = PlatformTime.currentTimeMillis()
            val current = token
            if (current != null && now < (current.expiresAtMs - TOKEN_STALE_MS)) {
                return@withLock TokenResult.Fresh(current)
            }
            if (now < backoffReadyAtMs) {
                return@withLock TokenResult.Waiting("Backoff in progress: ${backoffReadyAtMs - now}ms remaining")
            }
            // Mark single-flight so concurrent callers wait; proceed to fetch.
            busy = true
            null
        }

        if (earlyResult != null) return@withContext earlyResult

        // Phase 2: capture cookie + generation, release the lock, fetch outside the lock.
        val flight = lock.withLock {
            val sp = spDc ?: return@withLock null
            Flight(sp, generation)
        }
        if (flight == null) {
            lock.withLock { busy = false }
            return@withContext TokenResult.Failed("No sp_dc cookie available")
        }

        val fetchResult = try {
            fetchAccessToken(flight.spDc)
        } catch (e: Exception) {
            TokenResult.Failed(e.message ?: "unknown error")
        }

        // Phase 3: re-acquire lock, verify generation unchanged, update state.
        lock.withLock {
            busy = false
            if (generation != flight.generation) {
                return@withLock TokenResult.Failed("Generation changed; in-flight request discarded")
            }
            when (fetchResult) {
                is TokenResult.Fresh -> {
                    token = fetchResult.token
                    addIssuedLocked(fetchResult.token.accessToken)
                    refused = false
                    failures = 0
                    backoffDelayMs = FIRST_DELAY_MS
                    backoffReadyAtMs = 0L
                    onFresh?.invoke(fetchResult.token)
                    TokenResult.Fresh(fetchResult.token)
                }
                is TokenResult.Refused -> {
                    refused = true
                    TokenResult.Refused(fetchResult.error ?: "Session refused")
                }
                is TokenResult.Failed -> {
                    failures++
                    val delay = nextBackoffDelay()
                    backoffReadyAtMs = PlatformTime.currentTimeMillis() + delay
                    TokenResult.Failed(fetchResult.error ?: "Token fetch failed")
                }
                is TokenResult.Waiting -> fetchResult
            }
        }
    }

    /** Resets backoff so the next [renew] attempts immediately (network recovery). */
    fun retryNow() {
        lock.withLock {
            backoffDelayMs = FIRST_DELAY_MS
            backoffReadyAtMs = 0L
        }
    }

    /** Snapshot of refresher state for UI diagnostics. */
    fun status(): TokenRefresherStatus = lock.withLock {
        TokenRefresherStatus(
            generation = generation,
            refused = refused,
            failures = failures,
            busy = busy,
            backoffRemainingMs = (backoffReadyAtMs - PlatformTime.currentTimeMillis()).coerceAtLeast(0),
            hasToken = token != null
        )
    }

    /** Register a callback invoked whenever a fresh token is issued. */
    fun setOnFresh(callback: (TokenBundle) -> Unit) {
        lock.withLock { onFresh = callback }
    }

    /** Current sp_dc cookie (for AccountManager / WebView capture). */
    fun currentSpDc(): String? = lock.withLock { spDc }

    /** Current token bundle, or null. */
    fun currentToken(): TokenBundle? = lock.withLock { token }

    // ---- internals ----

    private data class Flight(val spDc: String, val generation: Long)

    private suspend fun fetchAccessToken(spDc: String): TokenResult {
        val ok = SpotifyClient.exchangeCookieForAccessToken(spDc)
        return if (ok) {
            val accessToken = SpotifyClient.accessToken
            val expiryMs = SpotifyClient.tokenExpiryMs
            if (accessToken.isNullOrEmpty()) {
                TokenResult.Failed("Token missing after successful exchange")
            } else {
                TokenResult.Fresh(TokenBundle(accessToken, expiryMs, isAnonymous = false))
            }
        } else {
            val err = SpotifyClient.lastError ?: "unknown error"
            val lower = err.lowercase()
            val isRefused = lower.contains("anonymous") ||
                lower.contains("401") || lower.contains("403") || lower.contains("expired")
            if (isRefused) TokenResult.Refused(err) else TokenResult.Failed(err)
        }
    }

    private fun nextBackoffDelay(): Long {
        val jitter = (backoffDelayMs * JITTER_FACTOR).toLong()
        backoffDelayMs = (backoffDelayMs * 2 + jitter).coerceAtMost(MAX_DELAY_MS)
        return backoffDelayMs
    }

    private fun addIssuedLocked(accessToken: String) {
        issuedTokens.remove(accessToken)
        issuedTokens.add(0, accessToken)
        if (issuedTokens.size > MAX_ISSUED) {
            issuedTokens.removeAt(issuedTokens.size - 1)
        }
    }

    // ---- public types ----

    sealed class TokenResult {
        data class Fresh(val token: TokenBundle) : TokenResult()
        data class Waiting(val error: String) : TokenResult()
        data class Refused(val error: String) : TokenResult()
        data class Failed(val error: String) : TokenResult()
    }

    data class TokenBundle(
        val accessToken: String,
        val expiresAtMs: Long,
        val isAnonymous: Boolean = false
    )

    data class TokenRefresherStatus(
        val generation: Long,
        val refused: Boolean,
        val failures: Int,
        val busy: Boolean,
        val backoffRemainingMs: Long,
        val hasToken: Boolean
    )
}
