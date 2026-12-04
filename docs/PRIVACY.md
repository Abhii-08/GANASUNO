# GANASUNO privacy policy draft

This draft describes the v1.2 candidate as built. Abhishek must confirm the operator contact, retention and deletion arrangements before publishing it as the service's privacy policy.

## Accounts and cloud sync

Guest mode stores the library and settings on the device. Signing in through Google or email uses Firebase Authentication. Account details used by the app can include an email address, Firebase UID, display name and profile photo URL. Firebase manages authentication credentials. Password entries are used for authentication or reauthentication.

The app can sync playlist names and songs, favourites, artist preferences and supported settings to Firestore under the signed-in UID. Listening and search history sync are separate settings. Cloud songs use metadata and identifiers. Local audio files and local-only references remain on the device, or in a user-created export. Account switching changes the local library namespace. Sign-out stops the account listener and keeps local account data available for later sign-in.

Account deletion requires reauthentication and attempts to delete supported Firestore collections before deleting the sign-in account. Review the remaining deletion marker and legacy data process before publishing deletion or retention guarantees. Exports are controlled by their owner.

## Playback and integrations

Online providers receive requests needed to search, stream and display content. Those requests can reveal IP address, search terms, song or artist identifiers and ordinary network metadata. Optional actions such as lyrics, metadata lookup, scrobbling and user-configured integrations can contact their selected providers. The app bundles the Firebase Analytics SDK. The maintainer must confirm collection settings and retention in Firebase, and document actual settings and choices before public release.

The FOSS release omits the Full edition's manual crash-report transport. Diagnostics can be kept locally or shared at the user's request. Music, artwork, lyrics and third-party service handling remain subject to the applicable provider terms.

## Controls

Use Profile to sign out or request account deletion. Use Cloud Sync under Storage & Backups to control optional synchronization and view confirmed transfer status. Backups can contain personal listening information and should be stored privately. A verified privacy contact and applicable policy effective date are release prerequisites.
