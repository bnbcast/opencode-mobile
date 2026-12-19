# OpenCode Mobile

The OpenCode apps for iOS and Android, the notification relay, and the packages they share.

> ## This fork: self-hosted, telemetry-free
>
> Unofficial fork by [bnbcast](https://github.com/bnbcast) of
> [anomalyco/opencode-mobile](https://github.com/anomalyco/opencode-mobile) (MIT).
> No push relay, no feedback ingest, no log upload and no Firebase/FCM are configured:
> the apps only talk to **your** OpenCode server and the AI provider **you** connect.
> Details and how to re-enable a feature with your own deployment: [SELFHOST.md](SELFHOST.md).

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
