# Phase 2 Firestore paths

The app uses the existing owner-scoped paths under `users/{uid}`.

| Path | Records |
| --- | --- |
| `playlists/{id}` | Playlist headers and ordered track entries. Each entry references its playlist ID. |
| `favorites/{id}` | Song, album and followed-artist records. |
| `history/{id}` | Listening history when enabled. |
| `settings/accountPreferences/items/{id}` | Supported account preferences. |
| `settings/searchHistory/items/{id}` | Search history when enabled. |
| `settings/cloudSyncState` | Per-account change signal. |
| `settings/musicPreferences` | Existing Phase 1 artist preferences. |

The durable local journal keeps the same logical record keys and pending
operations. The repair changes their Firestore destinations and cursors.
An empty installation pulls cloud records before processing queued changes.
Local or guest data is merged only with consent. The app skips documents in
these collections that lack its journal envelope during ordinary restore.

The earlier rules proposal uses obsolete collection names. The repair did not
deploy rules. Its paths fit the owner-only recursive rules described for the
project.
