# Firestore rules for music preferences

The app uses one document per authenticated account at
`users/{uid}/settings/musicPreferences`. Keep the existing `users/{uid}`
profile rules. If the deployed rules only match that exact parent path, add
the following match inside `match /databases/{database}/documents` and review
it in the Firebase Rules Playground or Emulator Suite before publishing.
If the project also requires verified emails for private user data, keep
that restriction in `owner()`. Audit existing recursive matches because any
matching allow rule can grant access.

```text
match /users/{uid}/settings/musicPreferences {
  function owner() {
    return request.auth != null && request.auth.uid == uid;
  }

  function validArtist(artist, id) {
    return artist is map && artist.keys().hasOnly(['id', 'name', 'photoURL'])
      && artist.id is string && artist.id == id
      && artist.id.matches('^(UC[A-Za-z0-9_-]{22}|MPLA[A-Za-z0-9_-]{8,64})$')
      && artist.name is string && artist.name.size() > 0 && artist.name.size() <= 160
      && artist.photoURL is string && artist.photoURL.size() <= 1024
      && (artist.photoURL == '' || artist.photoURL.matches('^https://.+$'));
  }

  function validPreferences(data) {
    let ids = data.favouriteArtistIds;
    let artists = data.favouriteArtists;
    return data.keys().hasOnly([
        'favouriteArtistIds', 'favouriteArtists', 'onboardingCompleted',
        'createdAt', 'updatedAt', 'schemaVersion'
      ])
      && ids is list && artists is list && ids.size() == artists.size()
      && ids.size() >= 3 && ids.size() <= 8 && ids.toSet().size() == ids.size()
      && validArtist(artists[0], ids[0]) && validArtist(artists[1], ids[1])
      && validArtist(artists[2], ids[2])
      && (ids.size() < 4 || validArtist(artists[3], ids[3]))
      && (ids.size() < 5 || validArtist(artists[4], ids[4]))
      && (ids.size() < 6 || validArtist(artists[5], ids[5]))
      && (ids.size() < 7 || validArtist(artists[6], ids[6]))
      && (ids.size() < 8 || validArtist(artists[7], ids[7]))
      && data.onboardingCompleted == true && data.schemaVersion == 1
      && data.createdAt is timestamp && data.updatedAt == request.time;
  }

  allow get: if owner();
  allow create: if owner() && validPreferences(request.resource.data)
    && request.resource.data.createdAt == request.time;
  allow update: if owner() && validPreferences(request.resource.data)
    && request.resource.data.createdAt == resource.data.createdAt;
}
```

Check that the owner can get a missing document, create with three valid
artists, update with eight, and preserve `createdAt`. Check denial for
another UID, unauthenticated access, list requests, duplicate IDs, unknown
fields, timestamp changes and out-of-range lists.

Plan for one server read per account session or cold launch and one
transaction read plus at most one write per save. An unchanged save
uses the transaction read only. Transaction contention and explicit retry
can add reads. Guest preferences and listening signals stay on the device.
