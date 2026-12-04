package com.abhi.ganasuno.data

import android.content.Context
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.Source
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

internal class MusicPreferences(context: Context) {
    private val cache = context.getSharedPreferences("music_artist_preferences", Context.MODE_PRIVATE)

    private fun key(uid: String?) = if (uid == null) "guest" else "account:$uid"

    fun cached(uid: String?): List<MusicArtist> = runCatching {
        val rows = JSONArray(cache.getString(key(uid), "[]"))
        (0 until rows.length()).map { index ->
            val row = rows.getJSONObject(index)
            MusicArtist(row.getString("id"), row.getString("name"), row.getString("photoURL"))
        }.takeIf(ArtistSelection::valid).orEmpty()
    }.getOrDefault(emptyList())

    private fun remember(uid: String?, artists: List<MusicArtist>) {
        val rows = JSONArray(artists.map { JSONObject(fields(it)) })
        cache.edit().putString(key(uid), rows.toString()).apply()
    }

    /** A null result means the server confirmed onboarding is incomplete. */
    suspend fun restore(accounts: ProfileAccounts, account: FirebaseUser): List<MusicArtist>? {
        val document = accounts.musicPreferences(account)
        val snapshot = withTimeoutOrNull(10_000) { document.get(Source.SERVER).await() }
            ?: throw AccountMessage("Music preferences could not be checked. Try again when online.")
        accounts.musicPreferences(account) // Verify the account still owns this operation.
        if (!snapshot.exists() || snapshot.getBoolean("onboardingCompleted") == false) {
            cache.edit().remove(key(account.uid)).apply()
            return null
        }
        val rows = snapshot.get("favouriteArtists") as? List<*>
        val artists = rows.orEmpty().mapNotNull {
            val row = it as? Map<*, *> ?: return@mapNotNull null
            MusicArtist(row["id"] as? String ?: return@mapNotNull null,
                row["name"] as? String ?: return@mapNotNull null, row["photoURL"] as? String ?: "")
        }
        if (snapshot.getBoolean("onboardingCompleted") != true || !ArtistSelection.valid(artists) ||
            snapshot.getLong("schemaVersion") != 1L || snapshot.get("favouriteArtistIds") != artists.map { it.id }
        ) throw AccountMessage("Saved music preferences could not be read.")
        remember(account.uid, artists)
        return artists
    }

    suspend fun save(accounts: ProfileAccounts?, account: FirebaseUser?, artists: List<MusicArtist>) {
        require(ArtistSelection.valid(artists))
        if (account == null) {
            check(accounts?.user == null)
            remember(null, artists)
            return
        }
        requireNotNull(accounts)
        val document = accounts.musicPreferences(account)
        val rows = artists.map(::fields)
        val ids = artists.map { it.id }
        val confirmed = withTimeoutOrNull(12_000) {
            document.firestore.runTransaction { transaction ->
                accounts.musicPreferences(account)
                val old = transaction.get(document)
                if (old.get("favouriteArtists") != rows || old.get("favouriteArtistIds") != ids ||
                    old.getBoolean("onboardingCompleted") != true || old.getLong("schemaVersion") != 1L ||
                    old.getTimestamp("createdAt") == null || old.getTimestamp("updatedAt") == null
                ) {
                    transaction.set(document, mapOf(
                        "favouriteArtistIds" to ids, "favouriteArtists" to rows,
                        "onboardingCompleted" to true, "schemaVersion" to 1,
                        "createdAt" to (old.getTimestamp("createdAt") ?: FieldValue.serverTimestamp()),
                        "updatedAt" to FieldValue.serverTimestamp(),
                    ))
                }
                Unit
            }.await()
            true
        }
        if (confirmed != true) throw AccountMessage("Save could not be confirmed. Check your connection and retry.")
        accounts.musicPreferences(account)
        remember(account.uid, artists)
    }

    private fun fields(artist: MusicArtist) = mapOf(
        "id" to artist.id, "name" to artist.name, "photoURL" to artist.photoURL,
    )
}
