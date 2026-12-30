# see-nama

<p align="center"><img src="docs/banner.svg" alt="see-nama: two eggs watching a TV" width="640"></p>

see-nama is an unofficial Android TV app for watching 30nama's films and series, plus Iranian
(Farsi) films, series and live TV channels from Farsihub, all in one Netflix-style interface made
for the remote. You need a 30nama account for 30nama titles; the Farsi section is free. It is not
affiliated with or endorsed by 30nama or Farsihub.

---

## For AI agents

Read this section before changing anything. It is the working guide for this repo.

### What this is

- A native Android TV client: Kotlin, Jetpack Compose for TV (`androidx.tv:tv-material`),
  Media3/ExoPlayer (HLS), Coil 3, OkHttp and kotlinx.serialization. No React Native, WebView or
  JW Player.
- Package `com.seenama.tv`, single module `:app`, minSdk 23, targetSdk 35, JDK 17.
- Two content sources share one UI:
  - **30nama:** a private JSON API, reverse-engineered from the official 30TV Android TV app
    (v3.2.3). Specs are in `docs/spec-auth.md`, `docs/spec-browse.md` and `docs/spec-player.md`.
  - **Farsihub:** a public WordPress site. The catalog comes from its REST API; seasons, episodes,
    video links and live channels are scraped from HTML (`data/Farsi.kt`).
- The main target device is a weak Chromecast with Google TV (HD). Performance and D-pad focus
  behaviour matter more than anything else in the UI.

### Build and run

```sh
./gradlew :app:assembleDebug            # debug build (has the test hooks below)
./gradlew :app:assembleRelease          # R8-minified release → app/build/outputs/apk/release/app-release.apk
./gradlew :app:installDebug
```

Local, git-ignored configuration (never commit these or print their values):

| File | Holds |
|---|---|
| `local.properties` | `sdk.dir` and `namaApiKey`, the 30nama platform key sent as the `c-api-key` header. Or set the `NAMA_API_KEY` env var. Without it the build succeeds but 30nama requests are rejected. |
| `keystore.properties` + `keystore/*.jks` | Release signing (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Without it, release builds fall back to the debug key. |

The key reaches code as `BuildConfig.PLATFORM_KEY` (see `app/build.gradle.kts`).

### Code map (`app/src/main/java/com/seenama/tv/`)

| Path | What |
|---|---|
| `App.kt` | Application object and the manual DI container: lazy singletons for `http`, `prefs`, `connection`, `apiCache`, `api`, `discovery`, `farsi`, `repo`, and so on. Reach them with `context.app`. |
| `MainActivity.kt` | Entry point. In debug builds it also reads the test-hook intent extras. |
| `data/Api.kt` | 30nama transport: `POST {endpoint}/action/{name}`, form-encoded, `{success, result}` envelope, retries, and mirror discovery (stored host → `endpoint` action, R2 list and ArvanCloud list raced → `test` raced across hosts). |
| `data/Repository.kt` | Every 30nama action plus in-memory caches. Routes Farsi ids to `FarsiCatalog`. |
| `data/Farsi.kt` | `FarsiCatalog`: domain discovery (the site moves often), WordPress REST catalog, HTML scraping, live channels. Farsi titles use offset ids (`FarsiIds`, ≥ 8 000 000 000) so the rest of the app treats them like 30nama titles. |
| `data/Models.kt`, `data/JsonExt.kt` | Defensive JSON mapping. The backend mixes types (PHP sparse arrays come back as objects), so use the lenient accessors, not strict serializers. |
| `data/Downloads.kt` | Turns 30nama's download files (`download` action) into episodes for titles and episodes that have no stream yet. |
| `data/ApiCache.kt` | Disk cache with TTLs, keyed per account. Gives instant cold starts from the last home screen. |
| `data/Discovery.kt` | Extra metadata from TVmaze, Wikipedia/Wikidata, and Variety/Deadline/IndieWire RSS. Keyless, cached, and failures are silent. |
| `data/ConnectionMonitor.kt`, `data/ServiceHosts.kt` | Online/offline state, server health and latency; the 30nama domains (API, mirrors, CDNs) that get the browser user agent. |
| `data/Prefs.kt` | SharedPreferences (`seenama`): session, endpoint, settings. |
| `data/Updater.kt` | In-app updates: daily check of the latest GitHub release, which downloads a new version in the background before offering it (Settings → Check for updates offers it right away); checksum, then Android's `PackageInstaller`. The dialog is `ui/main/UpdateDialog.kt`; it never appears over the player. |
| `player/` | ExoPlayer setup, playback recovery, quality fallback, skip intro/recap, next-episode countdown, subtitles (`.srt`/VTT), German subtitles found online (`GermanSubtitles.kt`, timing fixed by `SubtitleSync.kt`), progress reporting (`observer`), VAST pre-roll. |
| `ui/AppNav.kt` | Routes: `splash`, `login`, `main`, `details/{id}`, `archive/{slug}/{name}`, `player/{id}/{free}?file=`, `live/{channelId}`. |
| `ui/main/MainScreen.kt` | Side rail with the tabs Search, Home, TV Shows, Movies, Farsi, Live TV, Categories, My List, News, Notifications, Settings. |
| `ui/home`, `ui/details`, `ui/search`, `ui/browse`, `ui/mylist`, `ui/live`, `ui/news`, `ui/notifications`, `ui/settings`, `ui/login` | One package per screen. |
| `ui/components/` | Shared cards, focus helpers (`Focus.kt`), paged grids, QR codes, and `External.kt` for opening YouTube links. |
| `app/src/debug/.../DevHooks.kt` | Fake backend for demo mode. `app/src/release/.../DevHooks.kt` is a no-op stub; keep the two signatures in sync. |

### Backend facts that are easy to get wrong

- 30nama headers: `c-api-key`, `c-token` (session), `c-version-number: 1.0.0`, `c-language`.
- Login is a QR flow: `qrlogin_code` → show the QR of `url` → poll `qrlogin_login(auth_code)` every 5 s until it returns `token`.
- Episodes, qualities, subtitles and skip markers all come from `stream`, not `single`.
- Some titles (`options.stream: false`) and new episodes exist only as files from `download`: direct .mkv/.avi links, a flat
  list for movies and grouped per season (`s1`, `s2`, …) for series. `Repository.stream` merges them in; streams win. They have
  no `observer` history, skip markers or subtitle files, so progress is local and subtitles come from inside the file.
- `search` and `archive` are called with `streamonly=false` so download-only titles can be found; unreleased ones
  (`options.coming_soon`) are filtered out. The home feed and "More Like This" only have streamable titles.
- `observer` (progress) returns **HTTP 204 with an empty body** on success. Don't treat that as an error.
- Full `home` (not `home_stream`) also has `top_10` and `new_releases`; filter them on `options.stream`.
- 30nama only has Persian and English subtitles. German ones come from OpenSubtitles by IMDb id, only when German is turned on, and are re-timed against 30nama's own track.
- Subtitles are served from the API host, which is behind Cloudflare, so send the browser user agent.
- Notification text is Persian only; the app translates it for display.

### Testing

There are no unit tests. Verify changes on an emulator (AVD `TV_1080p`) with the debug hooks:

```sh
adb shell am start -n com.seenama.tv/.MainActivity --ez demo true                           # fake data, no account or network
adb shell am start -f 0x20000000 -n com.seenama.tv/.MainActivity --ez offline true|false    # simulate losing / regaining the network
adb shell am start -f 0x20000000 -n com.seenama.tv/.MainActivity --ez toast true            # "new episode" toast
adb shell am start -f 0x20000000 -n com.seenama.tv/.MainActivity --el open 54546            # open a title's details screen (app must be running)
adb shell am start -S -n com.seenama.tv/.MainActivity --es probe notification --es params page=1   # call one API action; raw reply logged under tag ApiRaw
```

- Updater: in demo mode, a higher-versioned APK copied to the app's `files/update.apk` is offered as release 99.0 (see `DevHooks.kt`).
- `scripts/focus.sh [KEY ...]` presses D-pad keys and prints the focused element.
- `scripts/bench-home.sh` and `scripts/bench-grid.sh` measure scroll jank with `gfxinfo`.
- Judge performance by frame stats on a CPU-throttled emulator and on release builds, not by eye.
  Debug builds are much slower than release.

### Releasing

Releases are cut by release-please (`.github/workflows/release-please.yml`), not by hand:

1. Use conventional-commit PR titles (`feat(player): ...`, `fix(home): ...`; `feat!:` or a `BREAKING CHANGE:`
   footer for a major bump). Squash-merge so the title becomes the commit message.
2. release-please keeps a "chore: release X.Y.Z" PR open on `main` with the version bump in
   `app/build.gradle.kts` and the `CHANGELOG.md` entry. `versionCode` is derived from the version
   (`major*10000 + minor*100 + patch`), so don't edit either by hand.
3. Merging that PR creates the tag and GitHub Release, then `.github/workflows/release.yml` builds
   `assembleRelease` with the release key and the platform key, refuses to publish an APK signed with
   the debug key, and attaches `see-nama-<version>.apk` to the Release.

Installed apps (1.0.3 and later) offer the new version within a day, so every published release reaches
users. They only accept a higher `versionCode` signed with the same key.

It needs these secrets in the `release` environment (Settings → Environments → release):

| Secret | Value |
|---|---|
| `RELEASE_KEYSTORE_BASE64` | The release `.jks`, base64-encoded on one line (`base64 -i keystore/<file>.jks`) |
| `RELEASE_KEYSTORE_PASSWORD` | `storePassword` from `keystore.properties` |
| `RELEASE_KEY_ALIAS` | `keyAlias` |
| `RELEASE_KEY_PASSWORD` | `keyPassword` |
| `NAMA_API_KEY` | `namaApiKey` from `local.properties` |

Never print these values in workflow logs, and never change the keystore: a different key means
existing installs can't update.

### Rules

- Never commit secrets: the platform key, keystore files, `local.properties`, or APKs (`dist/` is ignored).
- Commits in this repo are authored by `my-aggs <my-aggs@my-aggs.invalid>` (set in the local git
  config). Never put a personal name, email or username in commits, code, comments or test data.
- Keep `applicationId` as `com.seenama.tv` and keep using the same release key, or existing
  installs can't update.
- Don't edit the version in `app/build.gradle.kts` by hand; release-please bumps it.
- Don't install on a real TV without the owner's permission; use the emulator.
- External metadata sources must stay optional: cache them, fail silently, and never block the UI.
- Every new screen must work with D-pad focus alone: there's no touch or mouse.
- The Vazirmatn font in `res/font/` is under the SIL OFL 1.1 (`third_party/vazirmatn-OFL.txt`);
  keep that file with it.
