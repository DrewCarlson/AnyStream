<h1 align="center">AnyStream</h1>
<h3 align="center">A self-hosted streaming service for your media collection.</h3>

---

<p align="center">
<img alt="Status" src="https://img.shields.io/static/v1?label=status&message=wip&color=red"/>
<a href="https://github.com/drewcarlson/AnyStream/releases/latest" style="text-decoration: none !important;"><img alt="Latest Release" src="https://img.shields.io/github/v/tag/drewcarlson/anystream?label=release&sort=semver"></a>
<img alt="Tests" src="https://github.com/DrewCarlson/AnyStream/workflows/Tests/badge.svg"/>
<a href="https://codecov.io/gh/DrewCarlson/AnyStream"><img alt="Codecov" src="https://img.shields.io/codecov/c/github/drewcarlson/anystream?token=X4G9RL8QZF"></a>
<a href="https://raw.githubusercontent.com/DrewCarlson/AnyStream/main/LICENSE" style="text-decoration: none !important;"><img alt="AGPL 3.0 License" src="https://img.shields.io/github/license/drewcarlson/anystream"/></a>
</p>

### Learn more at [docs.anystream.dev](https://docs.anystream.dev)

### Features

- **Your library**: movies, shows, [music](docs/2-library-management.md#music), audiobooks, books, and comics, with artwork,
  cast, collections, extras, and NFO files
- **Playback**: the original file whenever your device supports it, and [transcoding](docs/6-streaming.md) of only the parts it can't
  play, with HLS or DASH, hardware acceleration, HDR, and automatic quality
- **Subtitles and audio**: embedded, external, and online subtitles in your own style, with track choices remembered for each show
- **Watching**: continue on any device, skip intros and credits, and use ratings, watchlists, playlists, and new episode alerts
- **Apps** for Android, Android TV, and iOS, and a web client, with [titles saved for offline](docs/3-clients-and-mobile.md#saving-for-offline), watching together,
  and control of other devices
- **Your household**: profiles, age limits, library access and streaming limits for each user, invites, two-step login, and OIDC
- **Open**: [import from Plex and Jellyfin](docs/8-moving-from-plex-and-jellyfin.md)
  and [from Radarr, Sonarr and Prowlarr](docs/8-moving-from-radarr.md),
  [Trakt, Last.fm, and ListenBrainz](docs/3-clients-and-mobile.md#connected-accounts),
  [API keys and webhooks](docs/8-api-and-webhooks.md), [plugins](docs/9-plugins.md), and DLNA

### Project Structure

- [server](server) &mdash; Web server for managing and streaming media built with [Ktor](https://github.com/ktorio/ktor)
- [server/plugin-api](server/plugin-api) &mdash; API for server [plugins](docs/development/plugins.md), with an [example](server/example-plugin)
- [client/data-models](client/data-models) &mdash; Data models shared between the server and clients
- [client/core](client/core) &mdash; Multiplatform infrastructure for AnyStream client applications
- [client/presentation](client/presentation) &mdash; Multiplatform presentation logic for AnyStream client applications
- [client/web](client/web) &mdash; Web client implementation built with [Compose HTML](https://github.com/JetBrains/compose-multiplatform#libraries)
- [client/ui](client/ui) &mdash; Shared [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform/) UI for Mobile & Desktop
- [client/android](client/android) &mdash; Android client implementation built with [Jetpack Compose](https://developer.android.com/jetpack/compose)
- [client/ios](client/ios) &mdash; iOS client implementation built with [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform/) & [SwiftUI](https://developer.apple.com/xcode/swiftui/)
- [client/desktop](client/desktop) &mdash; Experimental Desktop client implementation with [Compose Multiplatform](https://github.com/JetBrains/compose-multiplatform/)

### Development Setup

- Install [Intellij IDEA](https://www.jetbrains.com/idea/) (preferred) or [Android Studio](https://developer.android.com/studio/)
- (macOS) Install [Xcode](https://developer.apple.com/xcode/) and command line tools `xcode-select --install`
- Clone this repo `git clone https://github.com/DrewCarlson/AnyStream.git`
- Open the `AnyStream` folder in your IDE

### License

This project is licensed under AGPL-3.0, found in [LICENSE](LICENSE).
