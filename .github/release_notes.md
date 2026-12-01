### 🎵 Openfy v1.3.7 - Android Lock Screen & Notification Media Controls + Dual-Account Sync

**Openfy v1.3.7** fixes Android notification & lock-screen playback visibility and transport controls, alongside **Dual-Account Sync** across Spotify and YouTube Music.

#### Fixed in v1.3.7
* **Notification & Lock Screen Controls**: Added runtime `POST_NOTIFICATIONS` permission request on Android 13+, bound `MediaController` to `MusicService`, configured `DefaultMediaNotificationProvider` + `sessionActivity` PendingIntent, and wrapped `ExoPlayer` in `ForwardingPlayer` so **Previous (`⏮`), Play/Pause (`▶/⏸`), Next (`⏭`), and Seekbar** appear and work on notifications and lock screen.

---

### 🚀 Key Highlights in v1.3.6

#### 1. 🔄 Dual-Account Sync (Spotify + YouTube Music)
* **Unified `+` Add-to-Playlist Sheet**: Select playlists across both **Spotify** and **YouTube Music** simultaneously with checkboxes, cross-service playlist creation, a single Save action, per-playlist result indicators, **Retry Failed**, and **Rollback**.
* **ISRC-Backed Cross-Service Matching (`TrackIdMapper`)**: Uses `external_ids.isrc` with normalized `title::artist` slug fallback and thread-safe `SyncLock`.
* **Dual Heart Likes**: Tapping Heart syncs likes/unlikes across all connected services concurrently with automatic rollback if all backends fail.
* **Real YouTube Music InnerTube Writes**: Implements `FEmusic_liked_playlists` browsing, `ACTION_ADD_VIDEO`, `ACTION_REMOVE_VIDEO` (with `setVideoId` tracking), and `/playlist/create`.

#### 2. 🔒 Security, Encrypted Cookies & Trust Fixes
* **Encrypted Session Storage (`CookieCrypto`)**: Cookies (`sp_dc`, `SAPISID`) and OAuth tokens are encrypted at rest via `AndroidKeyStore` / Desktop AES-256-GCM / iOS authenticated cipher with transparent migration of legacy plaintext entries.
* **Keystore Security**: Removed committed release keystore and hardcoded credentials from VCS; releases are strictly tag-gated (`v*`).
* **No Invented Data**: Eliminated fake curated playlists and mock liked-track fallbacks on disconnected/failed fetches; explicit error banners with Retry are shown instead.

#### 3. 🌐 Over-The-Air Remote Config
* **`RemoteConfigManager`**: Loads Spotify TOTP parameters, YouTube InnerTube client versions, and fallback STS from `.github/remote-config.json` (6-hour cache with safe defaults).

---

### 🔒 Verification & Checksums
* **Windows Setup Installer**: `Openfy-Setup.exe` (see `SHA256SUMS-windows.txt`)
* **Windows MSI Installer**: `Openfy.msi`
* **Windows Portable ZIP**: `Openfy-windows-x64.zip`
* **macOS DMG Installer**: `Openfy.dmg` (see `SHA256SUMS-macos.txt`)
* **macOS PKG Installer**: `Openfy.pkg`
* **macOS Portable ZIP**: `Openfy-macos.zip`
* **Android APK**: `Openfy.apk` (see `SHA256SUMS.txt`)
* **iOS IPA**: `Openfy.ipa` (see `SHA256SUMS-ios.txt`)
