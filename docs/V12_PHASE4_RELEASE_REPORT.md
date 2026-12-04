# GANASUNO v1.2 Phase 4 audit

**RELEASE BLOCKED**

The candidate is built from the working tree on `development-v1.2`. It uses Android package `com.abhi.ganasuno`, version name `1.2`, version code `113` and the `fossRelease` production variant. GitHub lists tag `V1.1` as its latest published release. Both of its uploaded APKs match the local v1.1 fixture by SHA-256. No release or repository mutation was made.

## Feature evidence

| Area | Source and test evidence | Remaining device coverage |
| --- | --- | --- |
| Authentication and profiles | Reviewed Firebase Auth/Credential Manager sign-in, verified-claim refresh, email reset, cached login, username updates, profile transactions, guest selection, logout and reauthenticated deletion. | Production Google and email account lifecycle, expired sessions and account deletion with disposable accounts. |
| Artist onboarding and recommendations | Reviewed 3–8 selection gate, per-account preferences and ranked discovery. Home greeting animation and exact subtitle remain in place. | Production preference restore and full signed-device onboarding. |
| Playlists, search and playback | Previous Moto G32 run exercised the playlist experience on the 1.1-metadata debug build, including online search and transport, multi-add, creation, counts, disabled duplicates and uninterrupted active playback. | This earlier run is not evidence for the final production signer or release-only behavior. Repeat the full UI matrix on the permanently signed APK. |
| Library, backups and history | Reviewed guest/account isolation, local backup/import routes, downloads and optional history. Local journal and Firestore fixture tests cover pending writes, duplicates, tombstones and fresh-client restoration. | Production same-account restore, simultaneous devices and offline/online transition with authenticated Android clients. |
| Audio stability | Reviewed queue-refill deduplication and generation checks, notifications, sleep timer, pause, repeat/shuffle, download paths, recovery, Equalizer and 8D controls. Existing Gradle queue tests cover refill policy. | Bluetooth, OS audio interruptions, network faults, sleep timer and low-memory devices need dedicated runs. |
| UI | Reviewed navigation, profile, keyboard, list and sheet layout, Now Playing, Settings and Storage & Backups against the approved screens. | Pixel-level clipping, font scaling, OS keyboard and responsive layout acceptance across the supported device range. |

## Security and quota

- Cleared deferred widget playback at account switch. Sync uses the active UID, epoch and account-scoped local journal, one foreground signal listener and an owner-bound background job. Logout removes the listener and invalidates the runner.
- Stopped new wakeups after a blocked sync reaches its retry cap. Existing wakeups are cancelled. This removes one eligible scheduling path for each later edit while blocked. No CPU, battery or startup gain is claimed from that change.
- Reviewed the exported Media3 service and its controller checks, launcher deep links and explicitly protected Android jobs. Android backup and device-transfer rules exclude app data. Library storage and explicit exports can contain plaintext personal data and are sensitive.
- The authenticated cloud transaction checks the deletion marker before writing. Deletion drains the app's known current nested collections and removes music preferences and the profile before deleting Auth. The marker remains to prevent stale clients from writing. Firestore does not recursively delete arbitrary child collections. Confirm legacy buckets and deletion-marker retention with the owner. [Firestore deletion behavior](https://firebase.google.com/docs/firestore/manage-data/delete-data)
- Emulator fixtures cover guest denial, cross-UID denial, validated revisions, concurrent writes, bounded queries, tombstones, nested deletion and offline restore. They do not establish production policy. The local CLI could not acquire a Firebase session for read-only retrieval of the deployed rules. Compare the exported production rules with `docs/phase-2-cloud-sync-paths.md` and check overlapping allow statements before release. No rules were deployed. [Firestore rule structure](https://firebase.google.com/docs/firestore/security/rules-structure)
- Sync batches changed records, pulls via server cursors and stores metadata rather than audio. The app reports quota errors separately from local save success. Current project billing state and real quota use need console confirmation. [Firestore quotas](https://firebase.google.com/docs/firestore/quotas)
- OSV flagged Guava `33.6.0-android` and Wire `5.5.0`. The candidate selects Guava `33.7.2-android` and Wire `6.3.0`. A second OSV query returned zero matches for the 150 resolved coordinates. This check covers published advisories for those coordinates at scan time. [Guava advisory](https://github.com/advisories/GHSA-xxph-c9ww-hj94) · [Wire advisory](https://github.com/advisories/GHSA-7xpr-hc2w-34m9)
- Reviewed the final worktree for credential signatures and sensitive file types. The source packager excluded local Firebase configuration and private materials. URL credential matches in tests were deliberate rejection fixtures. The Firebase Android client configuration remains available to local and authorized CI builds.

## Build and test results

| Check | Result |
| --- | --- |
| `fossDebug`, `fullDebug` | Built successfully. Both signatures and package metadata verified. |
| `fossRelease` | Built successfully. Verified package, versions, APK alignment and expected unsigned status. D8 reported Kotlin metadata warnings in Firebase SDK classes. |
| Release lint | 0 errors and 330 warnings. Fixed typed playlist row comparison and the 8D controls' Media3 opt-in. |
| Gradle unit tests | 6 per variant, 18 total passed. Standalone tests passed 47 cloud library and 18 artist and recommendation assertions. |
| Python suites | Server 38 passed. Project 127 run, 39 failures and 2 errors. Failures remain visible in the local logs and release CI remains gated. |
| Firebase integration | Both rule fixture suites passed in unique emulator projects. No production rule export or authenticated two-device restore was available. |
| Artifact integrity | Verified 150 binary SHA-256 pins against the previous verified set, published checksums, or upstream module metadata. The strict Gradle dependency gate and regenerated inventory comparison passed. |
| Isolated Android API 37 emulator | Installed the actual v1.1 and v1.2 FOSS release builds using copies re-signed with the same test certificate. Updated code 112 to 113 in place and retained a synthetic guest playlist. The upgraded app searched and played an online track, added it during active playback, disabled duplicate add, paused and displayed the saved track. The primary phone and published APK were left intact. |

## Candidate and backups

- Unsigned FOSS APK at `build/v1.2-audit/GANASUNO-v1.2-unsigned.apk`, 15,559,474 bytes. SHA-256 `8619e590e37ea72508ee8b4dde55bafd946619cce4abf7243ccaf95c9a82f2de`. The published v1.1 APK is 11,078,229 bytes. The larger candidate includes Firebase and its resolved dependencies. No representative CPU, RAM, battery or startup benchmark was completed.
- Application source review at `build/v1.2-audit/App-Source-Review-v1.2.zip`. The dependency provenance review recorded 72 previously staged candidates, 53 additional retrieved candidates and 25 unavailable candidates. Availability does not establish exact source correspondence or permission to redistribute.
- Private backup at `build/v1.2-audit/private/Worktree-Backup-v1.2.zip` includes the working source, current Git status and diffs, app configuration, documented Firestore rules and the unsigned APK. The deployed rules need a separately authorized export.
- The original release keystore remains at `C:\Users\SUNIL YADAV\GANASUNO-Signing\ganasuno-release.jks`. Its byte-verified private backup is in the sibling `private-backup-v1.2-20261205-001959` directory. Both are outside source and APK review archives.

## Distribution and GitHub review

- Retained GPL-3.0-only, original credits, SimpMusic attribution and the existing notices. The worktree archive is application source for review. Exact third-party archives and notices, source build/generation evidence, and upstream lineage are pending for the changed graph. See [third-party notices](../THIRD_PARTY.md).
- Provider access, background streaming, caching, lyrics, thumbnails, bundled artwork rights and the public privacy policy need approval and evidence before distribution. GPL software grants do not establish music rights. [YouTube terms](https://www.youtube.com/t/terms) · [YouTube API policies](https://developers.google.com/youtube/terms/developer-policies)
- The protected production workflow requires the reviewed source manifest and the Android Firebase build secret. A public release also requires resolving project test failures and the owner approving distribution. The proposed commit message is `Prepare GANASUNO 1.2 release candidate`. The proposed tag is `v1.2`. [Release notes and asset list](releases/v1.2.md)
- The verified published v1.1 certificate SHA-256 is `d57b60ca7a0fd76e4eca506d0ffe21d303a803b321d264e8259053d7e296b84b`. Permanent signing requires secure local password entry using the original key. [Signing procedure](RELEASE_SETUP.md)

## Phase 4 files

- Version, security fixes and UI lint fixes in `app/build.gradle.kts`, `MainActivity.kt`, `CloudLibrarySync.kt`, `PlaylistRows.kt`, `AddSongsView.kt`, `PlaylistSelectionSheet.kt`, `StereoEffectsDialog.kt` and the bundled release notes.
- Updated Firebase emulator fixtures, the verified dependency checksum list and the generated release inventory.
- Added the shared GitHub Actions Firebase configuration step to Android build, signing-test and release workflows. No credentials were added to GitHub.
- Updated README, CHANGELOG, release setup and third-party notes. Added v1.2 release notes, the privacy draft and this report. Earlier working-tree changes remain in place.
