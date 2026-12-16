# ดาวน์โหลดเด้อ (Android)

Search YouTube, watch in the app, and download as MP3 or MP4.

- **Search** inside the app (or paste a link / **Share** from the YouTube app)
- **Watch** in the built-in player (Media3/ExoPlayer, up to 720p, fullscreen in landscape)
- **Fast start**: search and stream lookup use [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor)
  in-process (~1–3 s); yt-dlp is the automatic fallback and still does the downloads
- **Queue & autoplay**: playing a search result continues with the next results; when the queue ends,
  related videos play next (toggle). Shuffle, repeat all / one, next/previous in the player,
  notification and lock screen. The next stream is resolved ahead so tracks change without a gap.
- **Playlists**: create, rename, delete; add from search (long press), the player or the download sheet;
  drag to reorder, swipe to remove; play all / shuffle; download a whole playlist as MP3/MP4
- **In-app updates**: each app checks the invite server and installs new versions (user confirms install)
- **Background playback**: keeps playing with the screen off or in other apps, with notification and
  lock-screen controls (MediaSessionService); Back on the player screen stops playback
- **Download** MP3 (320 / 192 / 128 kbps) or video MP4 (1080p / 720p / 480p / 360p)
- Downloads run in a foreground service with a progress notification and keep going after leaving the app;
  queue, cancel, retry, open and share on the Downloads screen
- MP3 saved to `Music/YTMP3`, video to `Movies/YTMP3`; title metadata embedded
- Uses [youtubedl-android](https://github.com/yausername/youtubedl-android) (yt-dlp + ffmpeg, GPL-3.0);
  yt-dlp updates itself once a day, or tap "อัปเดตตัวดาวน์โหลด" when downloads start failing
- Kotlin, Android framework views, minSdk 24, arm64-v8a / armeabi-v7a

UI preview: `preview/ui-all.png` and app icon `preview/icon.png` (from `preview/index.html`).

## Invite-only distribution

Two builds from one codebase (`app/build.gradle.kts` flavors):

- **admin** – the owner's app. Has an invite screen (PIN-protected) that creates one-time links.
  Downloaded only from the private repo's Actions run artifact `DownloadDer-ADMIN`.
- **guest** – installed through an invite link and locked until activated. Activation binds the
  link to one device (signed license, checked offline; revocation checked online).

The invite server (`server/`, Cloudflare Worker + D1 + KV) serves the install page `/i/<code>`,
streams the guest APK (max 3 downloads per link, never a public URL) and handles activation.
CI (`.github/workflows/build.yml`) needs repo secrets `CLOUDFLARE_API_TOKEN` and
`CLOUDFLARE_ACCOUNT_ID`; `server/bootstrap.sh` creates the database, storage and keys on the first
run and reuses them afterwards.

- **barber** – stand-alone branded app (no invite/activation): logo under the player and a logo
  that slides across the video every 45 s of playback. Actions artifact `DownloadDer-BARBER`.

## The two tracking-related apps (do not mix them up)

| | **Noad** (`gps/`) | **ตามหาเครื่อง** (`finder/`) |
|---|---|---|
| Purpose | The tracking app: pins, trips, geofences, find-my-device (position + ring from the web) | Retired: only shows a notice and a shortcut to uninstall |
| Package | `com.example.pikat` | `com.example.ddoefinder` |
| Server | Yes: `/api/gps/*`, web page `/gps`, key `DDOE_GPS_KEY` | None: no network, no key, no permissions |
| Update channel | `gps` (checked with the GPS key) | `finder` (admin only; the app has no updater) |
| Download link | `/g/<token>` (`Noad.apk`) | none (`Finder-Retired.apk`, owner only) |
| Look | Dark green, emerald icon | Frost Glass, dark round icon |

Both build from the same repo (`./gradlew :gps:assembleRelease`, `./gradlew :finder:assembleRelease`) and share only the
signing key and the invite server's deployment; data, keys and update channels are separate.

Local build: `./gradlew assembleAdminRelease` (debug-signed, no invite server keys).

Only download content you own or have permission to download; doing so may be against YouTube's Terms of Service.
