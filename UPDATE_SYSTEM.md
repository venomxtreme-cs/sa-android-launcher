# VX Client — System Update (release gate)

The launcher and Steam Auth are locked to a **public release channel** hosted on
the build mirror `venomxtreme-cs/vx-client-build`.

## How the client checks

| App | Manifest URL |
| --- | --- |
| VX Client (`com.venomxtreme.valvesource`) | `https://github.com/venomxtreme-cs/vx-client-build/releases/download/launcher-channel/launcher.json` |
| Steam Auth (`com.venomxtreme.steamauth`) | `https://github.com/venomxtreme-cs/vx-client-build/releases/download/steam-auth-channel/steam-auth.json` |

On every launch the app fetches the manifest (cached locally after each
successful check) and compares it with its own version:

| Situation | Result |
| --- | --- |
| No Wi-Fi and no mobile data | **CONNECTION REQUIRED** — app locked, `RETRY` only |
| Manifest newer than the installed build (`versionCode`, or `minimumVersionCode`) | **UPDATE REQUIRED** — app locked until updated |
| Manifest reachable and equal | Launch allowed |
| Manifest unreachable (GitHub down) and nothing cached says the install is behind | Launch allowed (fail-open, never bricks an up-to-date install) |

When locked, `DEPLOY` / the game activity (`SDLActivity`) refuse to start, and
Steam Auth stops its ticket service. There is no bypass: the gate re-runs on
every cold start and on every resume.

## Updating

`UPDATE REQUIRED` shows the published `versionName` / `versionCode` and the
release notes. `DOWNLOAD & INSTALL`:

1. downloads the APK from the manifest `apkUrl` (HTTPS),
2. verifies `sizeBytes` and `sha256`,
3. hands it to the Android `PackageInstaller`, which shows the system
   confirmation sheet and replaces the app.

If the user has not allowed installs for the app yet, the button becomes
`ALLOW INSTALLS` and opens the system toggle; the download starts automatically
after returning.

## Publishing a new version (admin)

The GitHub workflows in `venomxtreme-cs/vx-client-build` do everything:

1. Run **Build VX Client** (`vx-client.yml`) or **Build Steam Auth Companion**
   (`steam-auth-companion.yml`) on `main`.
2. The workflow builds + signs the APK, publishes the versioned release
   (`vx-<n>` / `steam-auth-<n>`) to the mirror, and then overwrites the rolling
   channel manifest (`launcher-channel` / `steam-auth-channel` release asset)
   with the new `versionCode`, `versionName`, `sha256`, `sizeBytes` and
   `apkUrl`.
3. Every installed client now sees the newer manifest on its next launch (or
   next online check) and is forced to update.

### Bumping the version

- **VX Client:** `versionCode` is the date-based build number from
  `app/build.gradle` (always increases day to day); `buildStamp` is baked in at
  build time so even same-day rebuilds are detected. Bump `versionName` in
  `app/build.gradle` for display (`1.09` → `1.10`).
- **Steam Auth:** bump `<ApplicationVersion>` and `<ApplicationDisplayVersion>`
  in `companion/SteamAuthCompanion.csproj` (`16` / `1.14` → `17` / `1.15`).
  Keep `MainActivity.DisplayVersion` in sync.

### Manifest format

```json
{
  "schema": 1,
  "app": "com.venomxtreme.valvesource",
  "channel": "stable",
  "versionCode": 1398,
  "versionName": "1.09",
  "buildStamp": 1797637739,
  "minimumVersionCode": 0,
  "mandatory": true,
  "published": "2026-12-18T23:55:00Z",
  "sizeBytes": 63231080,
  "sha256": "<apk sha256>",
  "apkUrl": "https://github.com/venomxtreme-cs/vx-client-build/releases/download/vx-103/VXClient-universal.apk",
  "notes": ["VX Client 1.09 (build 1398)"]
}
```

- `minimumVersionCode` — force-update everyone below this build even if the
  manifest is not newer (kill-switch for a bad release).
- `mandatory: false` — show `LATER` instead of forcing the update.
