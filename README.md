# CineLite

A lightweight movie, series and anime browser for **Android phones, tablets and Android TV**, as well as **iOS/iPadOS**, **Windows** and **macOS**. It is built with Kotlin Multiplatform and Compose Multiplatform.

- Catalog data comes from TMDB. You supply your own API key.
- Playback runs through **your own** embed player base URL. No streaming provider is built in.
- Your watchlist, history, resume positions and preferences sync across all devices. Sync is offline-first.

## Downloads

Every `v*` tag builds installable files and publishes them on the [Releases](../../releases) page:

| Platform | File |
|---|---|
| Android phone / tablet / TV (Android 7.0+, armeabi-v7a + arm64-v8a) | `CineLite-android-universal.apk` |
| Windows 10/11 x64 | `CineLite-windows-x64.msi` |
| macOS 13+ Intel | `CineLite-macos-x64.dmg` |
| macOS 13+ Apple Silicon | `CineLite-macos-arm64.dmg` |
| iOS / iPadOS 16+ (unsigned) | `CineLite-ios-unsigned.ipa` |

**Installing:**

- **Android:** allow installs from unknown sources. On a TV or projector you can also use `adb install CineLite-android-universal.apk`.
- **macOS:** the app is not notarized. On first launch, right-click the app → *Open*, or run `xattr -dr com.apple.quarantine /Applications/CineLite.app`.
- **iOS:** sideload the unsigned IPA with AltStore, SideStore or Sideloadly, which re-sign it with your Apple ID.
- **Desktop playback:** on first start, CineLite downloads an embedded Chromium runtime (about 100 MB) into the app data folder. Until that runtime is ready, the player can open the stream in your default browser.

## First start

1. Enter a TMDB API key (v3) or a Read Access Token (v4). You can create one at themoviedb.org → Settings → API.
2. Enter the base URL of your embed player (Settings → Player). The app builds these routes from it:
   - `/movie/{tmdbId}`
   - `/tv/{tmdbId}/{season}/{episode}`
   - `/anime/{anilistId}/{episode}`

   It adds these query parameters: `color`, `autoplay`, `progress`, `nextEpisode`, `episodeSelector` and `autoplayNextEpisode`.

## Sync

The schema is one versioned JSON document (`schema: 1`). It holds the watchlist, history, resume progress (`currentTime`, `duration`, `season`, `episode`) and the synced preferences (`embedBaseUrl`, `accentColor`).

Every entry carries `updatedAt` and an optional `deleted: true` tombstone. Merging is last-write-wins, deterministic and order-independent.

Choose a backend under **Settings → Synchronisierung**:

- **Private GitHub Gist**
  1. Create a fine-grained or classic personal access token with the `gist` scope.
  2. Paste it into the app.
  3. Either tap *Gist erstellen* to create the Gist, or paste an existing Gist ID.
- **Self-hosted server**
  1. Run `sync-server/` (see below).
  2. Enter its URL and your bearer token.

Sync runs when the app opens or resumes, 3 s after any change, and on *Jetzt synchronisieren* (Sync now).

Tokens are stored in platform secure storage:

| Platform | Storage |
|---|---|
| Android | Keystore (EncryptedSharedPreferences) |
| iOS | Keychain |
| macOS | Keychain |
| Windows | DPAPI |

### Self-hosted sync server

`sync-server/server.py` uses only the Python 3 standard library:

```sh
docker build -t cinelite-sync sync-server
docker run -d --name cinelite-sync -p 8787:8787 -e SYNC_TOKEN="$(openssl rand -hex 24)" -v cinelite-sync:/data cinelite-sync
```

Without Docker: `SYNC_TOKEN=<at least 16 chars> python3 sync-server/server.py`.

| Endpoint | Behaviour |
|---|---|
| `GET /sync` | Returns the stored document |
| `POST /sync` | Merges the posted document and returns the merged result |
| `GET /health` | Health check; no auth needed |

Put the server behind HTTPS if you use it outside your home network.

## Project layout

| Module | Contents |
|---|---|
| `shared/` | Data layer (Ktor TMDB/AniList clients, library store, sync), the shared Compose UI for phone, tablet, iOS and desktop, and the `PlatformEmbedPlayer` implementations |
| `app/` | Android APK: D-Pad TV UI (overscan-safe, native player HUD) plus the touch UI, chosen at runtime |
| `desktopApp/` | Compose Desktop app for Windows and macOS, packaged as MSI / DMG |
| `iosApp/` | XcodeGen project that hosts the shared UI |
| `sync-server/` | Self-hosted sync endpoint and Dockerfile |

Each platform's `PlatformEmbedPlayer` uses a different web view:

- Android: WebView with `@JavascriptInterface`
- iOS: WKWebView with `WKScriptMessageHandler`
- Desktop: embedded Chromium (JCEF via KCEF) with a message router

All of them use the same `PLAYER_EVENT` / `MEDIA_DATA` bridge to save resume progress and to advance to the next episode automatically.

## Building

| Target | Command |
|---|---|
| Android | `./gradlew :app:assembleRelease` |
| Desktop (run) | `./gradlew :desktopApp:run` |
| Desktop (package) | `./gradlew :desktopApp:packageMsi` or `packageDmg` |
| Tests | `./gradlew :shared:desktopTest` |
| iOS (on macOS) | `brew install xcodegen && cd iosApp && xcodegen generate && open CineLite.xcodeproj` |

### Release signing for Android (optional)

Set these repository secrets:

- `CINELITE_KEYSTORE_BASE64`
- `CINELITE_KEYSTORE_PASSWORD`
- `CINELITE_KEY_ALIAS`
- `CINELITE_KEY_PASSWORD`

Without them, CI signs the APK with a debug key.

### Signed iOS export (optional)

Set these repository secrets:

- `IOS_P12_BASE64`
- `IOS_P12_PASSWORD`
- `IOS_PROFILE_BASE64`
- `IOS_TEAM_ID`

## Notice

This product uses the TMDB API but is not endorsed or certified by TMDB.
