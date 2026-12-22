# VX Client - System Update (release gate)

The launcher and Steam Auth are locked to a **public release channel** hosted on
the build mirror `venomxtreme-cs/css-advanced`. Both apps share one rolling
GitHub release, tag `latest`, which carries both APKs and both manifests.

## How the client checks

| App | Manifest URL |
| --- | --- |
| VX Client (`com.venomxtreme.valvesource`) | `https://github.com/venomxtreme-cs/css-advanced/releases/download/latest/launcher.json` |
| Steam Auth (`com.venomxtreme.steamauth`) | `https://github.com/venomxtreme-cs/css-advanced/releases/download/latest/steam-auth.json` |

On every launch the app fetches the manifest (cached locally after each
successful check) and compares it with its own version:

| Situation | Result |
| --- | --- |
| `update_manifest_url` empty (test / no-update-prompt release) | Launch allowed, online or offline - no check, no prompt |
| No network and installed build is current vs cached manifest | Launch allowed (up-to-date install works offline) |
| No network and cached manifest is newer than the installed build | **UPDATE REQUIRED** - install is genuinely behind |
| Manifest newer than the installed build (`versionCode`, `buildStamp` for VX Client, or `minimumVersionCode`) | **UPDATE REQUIRED** - app locked until updated |
| Manifest reachable and equal | Launch allowed |
| Manifest unreachable (GitHub down) and nothing cached says the install is behind | Launch allowed (fail-open, never bricks an up-to-date install) |

When locked, `DEPLOY` / the game activity (`SDLActivity`) refuse to start, and
Steam Auth stops its ticket service. There is no bypass: the gate re-runs on
every cold start and on every resume.

## Updating

`UPDATE REQUIRED` shows the installed and published versions, release notes and
release info (package, size, publish time, short SHA-256). `DOWNLOAD & INSTALL`:

1. downloads the APK from the manifest `apkUrl` (HTTPS),
2. verifies `sizeBytes` and `sha256`,
3. hands it to the Android `PackageInstaller`, which shows the system
   confirmation sheet and replaces the app.

If the user has not allowed installs for the app yet, the button becomes
`ALLOW INSTALLS` and opens the system toggle; the download starts automatically
after returning.

The launcher's main screen also has a clickable **SYSTEM UPDATE** card
(`SYSTEM CHECK` section). Tapping it runs a live check; the status chip shows
`CHECKING`, `LATEST`, `OFFLINE`, a version or download progress.

## Publishing a new version (admin)

The GitHub workflows in `venomxtreme-cs/css-advanced` do everything:

1. Run **Build VX Client** (`vx-client.yml`) or **Build Steam Auth Companion**
   (`steam-auth-companion.yml`) on `main`.
2. The workflow builds + signs the APK, writes its manifest, and uploads the
   APK plus manifest to the single `latest` release (clobbering only its own
   two assets and keeping the release marked as latest).
3. Every installed client now sees the newer manifest on its next launch (or
   next online check) and is forced to update.

Release assets in `latest`:

| Asset | Purpose |
| --- | --- |
| `VXClient-universal.apk` | Signed CS:S Android launcher + engine (arm64-v8a + armeabi-v7a) |
| `SteamAuthCompanion.apk` | Signed Steam Auth companion |
| `launcher.json` | VX Client update manifest |
| `steam-auth.json` | Steam Auth update manifest |

### Bumping the version

- **VX Client:** `versionCode` is the date-based build number from
  `app/build.gradle` (always increases day to day); `buildStamp` is baked in at
  build time so even same-day rebuilds are detected. Bump `vxVersionName` in
  `app/build.gradle` for display (`1.10` -> `1.11`).
- **Steam Auth:** bump `<ApplicationVersion>` and `<ApplicationDisplayVersion>`
  in `companion/SteamAuthCompanion.csproj` (`19` / `1.17` -> `20` / `1.18`).
  Keep `MainActivity.DisplayVersion` and the `VXSteamAuth` user-agent version
  in `MainActivity.cs` and `UpdateGate.cs` in sync.

### Manifest format

```json
{
  "schema": 1,
  "app": "com.venomxtreme.valvesource",
  "channel": "stable",
  "versionCode": 1399,
  "versionName": "1.10",
  "buildStamp": 1797641276,
  "minimumVersionCode": 0,
  "mandatory": true,
  "published": "2026-12-19T00:48:39Z",
  "sizeBytes": 63285168,
  "sha256": "<apk sha256>",
  "apkUrl": "https://github.com/venomxtreme-cs/css-advanced/releases/download/latest/VXClient-universal.apk",
  "notes": ["VX Client 1.10 (build 1399)"]
}
```

- `minimumVersionCode` - force-update everyone below this build even if the
  manifest is not newer (kill-switch for a bad release).
- `mandatory: false` - show `LATER` instead of forcing the update.
