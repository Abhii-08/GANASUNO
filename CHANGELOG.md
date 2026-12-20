# Changelog

## 1.3 (release candidate)

- Added Similar Songs in Now Playing and song menus, with Play and Add to Queue actions.
- Android versionName 1.3, versionCode 114. Package ID remains `com.abhi.ganasuno`.
- See [v1.3 release notes](docs/releases/v1.3.md) for upgrade and verification details.

## 1.2 (release candidate)

- Android versionName 1.2, versionCode 113. Package ID remains `com.abhi.ganasuno`.
- Account profiles, favourite artists, personalized recommendations and account-scoped cloud sync.
- Playlist song previews, direct Add to Playlist in Now Playing and a shared multi-playlist sheet with inline creation.
- Clear deferred widget playback on account changes. Stop scheduling cloud-sync wakeups after a blocking sync error until recovery.
- See [v1.2 release notes](docs/releases/v1.2.md) for verification and distribution status.

## 1.1 (release candidate)
- Public version name 1.1, versionCode 112; based on internal v45.0.
- Detailed README, circular developer photo and official GitHub stable update source.
- Tag-triggered signing and release workflow (requires signing secrets and release approval).
- Fixed in-app Next at the queue boundary when Endless artist mix is enabled. Player transport stays visible while track details scroll.
- Build, signature migration and update installation require verification before distribution.
