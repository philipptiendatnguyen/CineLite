# CineLite

A lightweight movie, series and anime browser for **Android phones, tablets and Android TV**, as well as **iOS/iPadOS**, **Windows** and **macOS**. It is built with Kotlin Multiplatform and Compose Multiplatform.

- Catalog data comes from TMDB. You supply your own API key.
- Playback uses **your own** sources: a Jellyfin or Emby server, a direct address, or a web player. No streaming provider is built in.
- Watchlist, history, resume positions, profiles and preferences sync across all devices. Sync is offline-first.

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
- **Windows playback** uses the Edge WebView2 runtime, which Windows 10 and 11 already include.
- **macOS playback:** on first use, CineLite downloads an embedded Chromium runtime (about 100 MB) into the app data folder. Until it is ready, the player can open the stream in your default browser. This runtime may lack H.264.

### Updates

CineLite looks for a newer release on GitHub at most every twelve hours, loads the file for the device in the background, compares its SHA-256 with the one GitHub publishes and then asks once. Switch it off or check by hand under **Einstellungen → Dieses Gerät**. Versions up to 1.2.0 cannot do this yet; install the next one by hand.

| Platform | What happens |
|---|---|
| Android phone / tablet / TV | The system installer opens. The first time, Android asks you to allow CineLite to install apps. |
| Windows | CineLite closes, installs the MSI without questions and starts again. |
| macOS | CineLite closes, replaces the app and starts again. If it may not write there, it opens the DMG instead. |
| iOS / iPadOS | CineLite only shows a link to the release. |

## First start

You need a TMDB API key (v3) or a Read Access Token (v4) from themoviedb.org → Settings → API, and at least one source. On a TV you do not have to type any of it:

- **Phone as keyboard:** scan the QR code with a phone in the same Wi-Fi, enter the PIN shown on the TV and fill in the form. The page runs on the TV itself, works once and closes after five minutes. It uses plain HTTP inside your network.
- **Six-character code:** hand over the setup of a device that already runs CineLite. This needs your own sync server; the data is encrypted with the code.
- **Encrypted file or `cinelite://setup` link:** export it on a phone or computer and open it on the next device. On Windows the link only works as a start argument.

### Sources

Add as many as you like under **Einstellungen → Quellen**. CineLite checks them, starts the first one that answers and moves on to the next one if playback fails.

| Kind | Address |
|---|---|
| Jellyfin / Emby | Server URL and API key |
| Direct address | Video file or HLS list with placeholders: `{tmdb}`, `{type}`, `{season}`, `{episode}`, `{s2}`, `{e2}`, `{title}`, `{year}` |
| Web player | Base URL; the app opens `/movie/{tmdbId}`, `/tv/{tmdbId}/{season}/{episode}` or `/anime/{anilistId}/{episode}` with `color`, `autoplay`, `progress`, `nextEpisode`, `episodeSelector` and `autoplayNextEpisode` |

## Features

- **Profiles** with their own watchlist, history, theme, language and optional PIN, and a random pick from one or more watchlists.
- **Two themes** (Obsidian Gold, Midnight Teal) and three quality levels. Devices with little memory start in the lightest one; change it under **Einstellungen → Darstellung**.
- **Projector settings:** overscan wizard, dimming, warmth, night sound and clearer dialogue.
- **Playback:** skip intro (community times for anime, a fixed jump otherwise), next episode after a countdown, watched from 90 % on. Change the source while a film is running; CineLite remembers the one that worked.
- **Watch party:** a four-character room code keeps devices in step. Needs your own sync server.
- **Discover:** suggestions from your own history (worked out on the device), studio pages, film series, people, and filters by genre, decade, language and rating.
- **Quick view:** hold OK, long-press or right-click any poster to play it, save it or mark it as watched.
- **New episodes** for the series on your watchlist, with optional notifications, and "Weiterschauen" on the Android TV home screen.
- **Trakt, AniList, Letterboxd:** two-way sync with Trakt and AniList, CSV import from Letterboxd with a preview. Trakt and AniList need the ID of an app you register with them; enter it under **Einstellungen → Trakt, AniList, Letterboxd**.

## Sync

The schema is one versioned JSON document (`schema: 1`). It holds the watchlist, history, resume progress (`currentTime`, `duration`, `season`, `episode`), profiles and the synced preferences.

Every entry carries `updatedAt` and an optional `deleted: true` tombstone. Merging is last-write-wins, deterministic and order-independent.

Choose a backend under **Einstellungen → Synchronisierung**:

- **Private GitHub Gist**
  1. Create a fine-grained or classic personal access token with the `gist` scope.
  2. Paste it into the app.
  3. Either tap *Gist anlegen* to create the Gist, or paste an existing Gist ID.
- **Self-hosted server**
  1. Run `sync-server/` (see below).
  2. Enter its URL and your bearer token.

Sync runs when the app opens or resumes, 3 s after any change, and on *Jetzt abgleichen* (Sync now). With the self-hosted server, changes also arrive live. **Sicherungspunkte** keeps the last 15 states so you can go back.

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
| `GET /events` | Server-sent events whenever another device changed something |
| `GET /snapshots`, `GET /snapshots/{id}` | The last 15 states |
| `POST /link/{id}`, `GET /link/{id}` | Encrypted setup bundle for a new device; one read, ten minutes |
| `POST /party`, `/party/{room}/…` | Watch party rooms |
| `GET /health` | Health check; no auth needed |

To update, run the `docker build` line again, then `docker rm -f cinelite-sync` and the `docker run` line with your existing token. The data stays in the volume.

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
- Windows: Edge WebView2 (SWT)
- macOS: embedded Chromium (JCEF via KCEF) with a message router

Direct streams play in Media3 on Android. All web views use the same `PLAYER_EVENT` / `MEDIA_DATA` bridge to save resume progress and to advance to the next episode automatically.

## Building

| Target | Command |
|---|---|
| Android | `./gradlew :app:assembleRelease` |
| Desktop (run) | `./gradlew :desktopApp:run` |
| Desktop (package) | `./gradlew :desktopApp:packageMsi` or `packageDmg` |
| Tests | `./gradlew :shared:desktopTest` |
| iOS (on macOS) | `brew install xcodegen && cd iosApp && xcodegen generate && open CineLite.xcodeproj` |

### Release signing for Android

Releases need these repository secrets:

- `CINELITE_KEYSTORE_BASE64`
- `CINELITE_KEYSTORE_PASSWORD`
- `CINELITE_KEY_ALIAS`
- `CINELITE_KEY_PASSWORD`

Without them, builds of `main` are signed with a throwaway debug key and a `v*` tag fails: an APK with another key cannot update installed copies. Raise `cinelite.versionCode` in `gradle.properties` with every release.

### Signed iOS export (optional)

Set these repository secrets:

- `IOS_P12_BASE64`
- `IOS_P12_PASSWORD`
- `IOS_PROFILE_BASE64`
- `IOS_TEAM_ID`

## Notice

This product uses the TMDB API but is not endorsed or certified by TMDB.

The fonts DM Sans and Fraunces are bundled under the SIL Open Font License, see `shared/licenses/`.
