# OpenCode Mobile

The OpenCode apps for iOS and Android, the notification relay, and the packages they share.

> ## This fork: self-hosted, telemetry-free
>
> Unofficial fork by [bnbcast](https://github.com/bnbcast) of
> [anomalyco/opencode-mobile](https://github.com/anomalyco/opencode-mobile) (MIT).
> No push relay, no feedback ingest, no log upload and no Firebase/FCM are configured:
> the apps only talk to **your** OpenCode server and the AI provider **you** connect.
> Details and how to re-enable a feature with your own deployment: [SELFHOST.md](SELFHOST.md).

## Install (Android)

Download an APK from the [releases](https://github.com/bnbcast/opencode-mobile/releases):

| Build | Download | Use it when |
| --- | --- | --- |
| `dev` | [opencode-android.apk](https://github.com/bnbcast/opencode-mobile/releases/download/android/dev-latest/opencode-android.apk) | Normal use on Android 13+ |
| `selfhost-legacy` | [opencode-android.apk](https://github.com/bnbcast/opencode-mobile/releases/download/android/selfhost-legacy/opencode-android.apk) | You want the API-28 target that an on-phone server needs (the server itself is still being added) |

Install it either way:

- **On the phone:** open the downloaded file and allow installs from your browser or file manager when asked.
- **From a PC with USB debugging:** `adb install opencode-android.apk`

Both are debug-signed with the package `ai.opencode.mobilecode.debug`, so they install next to a
Play Store copy and can replace each other. Android shows a Play Protect prompt for apps from
outside the store: choose **More details → Install anyway**.

Then open the app and connect it to your OpenCode server:

- **Pair:** scan the QR code that `opencode pair` prints on the computer.
- **Manual:** enter the server address (e.g. `http://192.168.1.20:4096`) and its password.

The iOS app has no downloads here: it needs macOS and Xcode to build from `ios/`.

| Folder | What | Stack |
| --- | --- | --- |
| [ios/](ios/) | OpenCode for iOS | SwiftUI, TCA, Tuist-style `Project.swift` |
| [android/](android/) | OpenCode for Android | Kotlin, Jetpack Compose, Gradle |
| [relay/](relay/) | Notify relay: completion callbacks to APNs and FCM | Cloudflare Worker, Bun |
| [packages/voice-logs/](packages/voice-logs/) | Developer voice log sink | TypeScript, Worker |

## Branches and releases

Every change merges to `dev`. Each project ships on its own, from the workflows in
`.github/workflows`: the apps release from `dev` and are tagged `ios/v*` and `android/v*`. The relay
deploys its dev stage from `dev`, and the live relay when `production` is fast-forwarded from `dev`.
