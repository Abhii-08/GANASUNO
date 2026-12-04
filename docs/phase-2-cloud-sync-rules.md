# Phase 2 initial rules proposal (superseded)

The current app uses the deployed owner-only namespaces in
[Phase 2 Firestore paths](phase-2-cloud-sync-paths.md). The proposal below
is retained as the historical emulator fixture. It is unnecessary for the repair.

Insert this block inside the existing `match /databases/{database}/documents`.
Keep the root profile match and the Phase 1 preferences validation. The project
rules are managed in Firebase. Review overlapping recursive allows before
publishing, because another matching allow can bypass the restrictions below.

If existing private data requires verified email claims, include that condition
in `libraryOwner` as well. The app uses paginated reads limited to 100 records.

```text
function libraryOwner(uid) {
  return request.auth != null && request.auth.uid == uid;
}

function cloudSyncState(uid) {
  return /databases/$(database)/documents/users/$(uid)/settings/cloudSyncState;
}

function syncDeleting(uid) {
  return exists(cloudSyncState(uid)) && get(cloudSyncState(uid)).data.deleting == true;
}

function libraryCollection(bucket) {
  return bucket in ['libraryRecords', 'listeningRecords', 'searchRecords'];
}

function validSyncRecord(bucket, id, row) {
  return id.matches('^[a-f0-9]{64}$')
    && row.keys().hasOnly([
      'schemaVersion', 'kind', 'body', 'eventAt', 'deleted', 'revision',
      'operation', 'createdAt', 'updatedAt'
    ])
    && row.schemaVersion == 1 && row.revision is int && row.revision > 0
    && row.operation is string && row.operation.matches('^[a-f0-9-]{36}$')
    && row.deleted is bool && row.body is string
    && (row.deleted ? row.body == '{}' : row.body.size() > 2)
    && row.eventAt is timestamp && row.createdAt is timestamp
    && row.updatedAt == request.time
    && (
      (bucket == 'libraryRecords'
        && row.kind in ['playlist', 'entry', 'favorite', 'album', 'artist', 'option', 'language']
        && row.body.size() <= (row.kind == 'playlist' ? 33000 : 5000)
        && row.eventAt == timestamp.value(0))
      || (bucket == 'listeningRecords' && row.kind == 'history' && row.body.size() <= 3000
        && row.eventAt <= request.time + duration.value(5, 'm')
        && (row.deleted || row.eventAt >= request.time - duration.value(31, 'd')))
      || (bucket == 'searchRecords' && row.kind == 'search' && row.body.size() <= 1000
        && row.eventAt <= request.time + duration.value(5, 'm'))
    );
}

match /users/{uid}/{bucket}/{id} {
  allow get: if libraryOwner(uid) && libraryCollection(bucket);
  allow list: if libraryOwner(uid) && libraryCollection(bucket)
    && request.query.limit <= 100;
  allow create: if libraryOwner(uid) && libraryCollection(bucket) && !syncDeleting(uid)
    && validSyncRecord(bucket, id, request.resource.data)
    && request.resource.data.revision == 1
    && request.resource.data.createdAt == request.time;
  allow update: if libraryOwner(uid) && libraryCollection(bucket) && !syncDeleting(uid)
    && validSyncRecord(bucket, id, request.resource.data)
    && request.resource.data.kind == resource.data.kind
    && request.resource.data.revision == resource.data.revision + 1
    && request.resource.data.createdAt == resource.data.createdAt;
  allow delete: if libraryOwner(uid) && libraryCollection(bucket)
    && (syncDeleting(uid) || (bucket == 'listeningRecords'
        && resource.data.eventAt < request.time - duration.value(30, 'd')));
}

match /users/{uid}/settings/cloudSyncState {
  function validSignal() {
    return request.resource.data.keys().hasOnly(['schemaVersion', 'nonce', 'deleting', 'updatedAt'])
      && request.resource.data.schemaVersion == 1
      && request.resource.data.nonce is string
      && request.resource.data.nonce.matches('^[a-f0-9-]{36}$')
      && request.resource.data.deleting is bool
      && request.resource.data.updatedAt == request.time;
  }
  allow get: if libraryOwner(uid);
  allow create: if libraryOwner(uid) && validSignal();
  allow update: if libraryOwner(uid) && validSignal()
    && (!resource.data.deleting || request.resource.data.deleting);
}
```

Inside the **existing** `/users/{uid}/settings/musicPreferences` match, add
`&& !syncDeleting(uid)` to its existing create and update conditions. Add
`allow delete: if libraryOwner(uid) && syncDeleting(uid);` inside that match.
Keep the existing get validation and ownership restrictions. Add the same
`!syncDeleting(uid)` condition to existing root profile creates and updates so
another signed-in device cannot recreate the profile during deletion. The deletion
marker contains only a random nonce, schema version, server time and boolean.
It stays in Firestore after confirmed account deletion to stop other devices
from recreating records with a still-valid session.

Use the Rules Playground or Emulator Suite to exercise owner reads and writes,
another UID, anonymous reads, unbounded queries, incorrect revision, forged
timestamps, deletion blocking, and retention cleanup. No composite indexes are
needed by the client queries. Exempt the `body` field from single-field indexes
for the three new collections if desired to reduce index storage.

No Cloud Functions, Firebase Storage or TTL billing are required. History
uploads are limited to a rolling 30-day local window and use client-driven
cleanup of up to 500 expired records per opted-in day. A dormant account does
not run cleanup. Library and search tombstones remain until account deletion
to guard against stale restores.

The emulator check in `tests/phase2_firestore_rules_test.mjs` takes the wrapped
rules block as `firestore.rules` in its working directory. With
`firebase@11.6.1` and `@firebase/rules-unit-testing@4.0.1` available there, run it
under the Firestore Emulator on port 8881 using the demo project
`demo-ganasuno-phase2`. The check uses synthetic accounts and sample records.
