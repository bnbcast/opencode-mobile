# Self-hosted, telemetry-free fork

Unofficial fork of [anomalyco/opencode-mobile](https://github.com/anomalyco/opencode-mobile)
(MIT). The apps keep their full feature set but talk to no vendor service of their own:
no push relay, no feedback ingest, no log upload, no FCM.

The only network traffic left is what you configure:

| Traffic | Where it goes | Default |
| --- | --- | --- |
| Your OpenCode server | The address you enter (LAN, tailnet, VPS) | Only server you add |
| AI provider calls | The provider you connect in `/connect` | Only provider you pick |

Pairing needs no vendor page either: `opencode pair` on your server prints
`https://<your-server>/auth/connect/<code>` links and a QR carrying
`{"code","urls"}`, and the app reads both. The legacy `https://opencode.ai/pair`
link is still parsed if pasted, but the app is no longer registered for it
(no App Link, no associated domain), so it never opens from that page.

## What was removed

| Where | Before | Now |
| --- | --- | --- |
| `android/` push | Firebase Cloud Messaging (`firebase-messaging`, `OpenCodeMessagingService`, `FcmPushTokenProvider`) | Dependency and service removed; `NoPushTokenProvider` never produces a token |
| `android/` relay | `https://opencode-notify-relay.anomalyco.workers.dev` | `SessionNotifications.RELAY_URL` is empty; push is unavailable |
| `android/` log server | `https://opencode-voice-logs.anomalyco.workers.dev` | `DeveloperModeUploads.BASE` is empty; nothing uploads, no link is offered |
| iOS relay | `NOTIFY_RELAY_URL` build setting | Empty; `SessionNotifications.relayURL` is nil, so no APNs registration |
| iOS feedback | `BELLHOP_REPORT_KEY` for `api.blhp.app` | Empty; the Send Feedback form is not offered |
| iOS log server | `https://opencode-voice-logs.anomalyco.workers.dev` | `DeveloperMode.base` is nil; nothing uploads |
| iOS remote notifications | `registerForRemoteNotifications()` after permission | Only when a relay is configured |
| Pairing App Link / Universal Link | `https://opencode.ai/pair` opened the app | Not registered (no `applinks:opencode.ai`, no Android App Link); pairing works from the server's own links and QR |
| Link previews & site icons | x.com/YouTube oEmbed, GitHub API, each site's favicon | Off; links stay tappable (`LinkPreviewClient.fetchesPreviews` / `FETCHES_PREVIEWS`) |
| Location map images | OpenStreetMap tiles (Android), Apple Maps snapshots (iOS) | Off; the spot shows without a map (`SharedLocationSnapshots.FETCHES_TILES` / `fetchesMapTiles`) |
| Release automation | Play/App Store/relay deploys on schedules | Manual (`workflow_dispatch`) only |
| CI runners | `blacksmith-8vcpu-ubuntu-2404` | Standard `ubuntu-24.04` |

The local notification, Live Activity, widget, share, voice and diagnostics features are
untouched: they run on the device and store nothing off it. Diagnostics stay on the phone
until you export them yourself.

## What still ships as code

The push relay (`relay/`) and the voice log viewer (`packages/voice-logs/`) remain in the
tree because they are part of the project and can be self-hosted. They are stateless and
contain no analytics.

## Turning a feature back on

Everything above is a single constant:

- Android: `SessionNotifications.RELAY_URL` (`android/feature/system/.../SessionNotifications.kt`),
  `DeveloperModeUploads.BASE` (`android/server/.../DeveloperModeUploads.kt`).
- iOS: `NOTIFY_RELAY_URL` and `BELLHOP_REPORT_KEY` (`ios/Project.swift`),
  `DeveloperMode.base` (`ios/OpenCode/Diagnostics/Traces/DeveloperMode.swift`).
- Link previews: `LinkPreviewClient.FETCHES_PREVIEWS` (Android),
  `LinkPreviewClient.fetchesPreviews` (iOS).
- Map images: `SharedLocationSnapshots.FETCHES_TILES` (Android),
  `SharedLocationSnapshots.fetchesMapTiles` (iOS).

Point them at your own deployments and rebuild.

## Security notes

- App backups are off (`android:allowBackup="false"`); secrets live in
  Keystore-encrypted no-backup files on Android and the Keychain on iOS.
- The in-app browser has no JavaScript bridge, no file access, blocks mixed
  content and third-party cookies, and enables WebView debugging only in
  debug builds.
- The `selfhost-legacy` branch targets API 28, like Termux, because Android
  blocks executing a bundled Linux userland for apps targeting 29+. That also
  means Android applies fewer target-level protections, and Google Play will
  not accept the APK: install it only from this repository's releases. The app
  is still sandboxed like any other app.
- An on-phone server, once bundled, is meant to bind `127.0.0.1` only, keep a
  random per-install password in the Keystore, and verify the SHA-256 of every
  bundled asset before running it.

## Build

```sh
# Android (needs JDK 17 and the Android SDK)
cd android && ./gradlew :app:assembleDebug

# iOS (needs macOS and Xcode)
cd ios && keel ensure   # or scripts/ensure-project.sh
```

CI: `.github/workflows/ci.yml` builds and tests the Android app and the relay on every
push and pull request. Releases are manual on this fork.

## License

The upstream LICENSE (MIT) applies. This fork keeps the copyright notices and adds no
restrictions.
