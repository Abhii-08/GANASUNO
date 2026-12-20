package com.abhi.ganasuno.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarSongsTest {
    private fun song(n: Int, title: String, artist: String = "Simran", album: String = "") =
        Song("track" + n.toString().padStart(6, '0'), title, artist, "3:20", "", album = album)

    private fun local(n: Int) = song(n, "Song $n").let {
        val uri = "content://music/$n"
        it.copy(id = "local:$uri", localUri = uri)
    }

    private val seed = song(0, "Chann", album = "Savera")
    private val model = SimilarSongs(seed)

    @Test fun albumAndCollaboratorBeatLooseConnections() {
        val duet = song(1, "Raah", "Aman feat. SIMRAN", "Savera")
        val related = song(2, "Lehar", "Noor")
        val neighbour = song(3, "Dil", "Eva")
        val unrelated = song(4, "Far away", "Simran 2")
        val signals = SimilarSongs.Signals(relatedArtists = listOf("Noor"), samePlaylist = setOf(neighbour.id),
            favourites = setOf(unrelated.id), chosenArtists = listOf("Simran 2"))
        val ranked = model.rank(listOf(unrelated, related, neighbour, duet), signals = signals)
        assertEquals(listOf(duet, neighbour, related), ranked)
    }

    @Test fun languageConflictIsRejectedEvenForTheSameSinger() {
        val mix = SimilarSongs(seed.copy(title = "Punjabi Lo-Fi"), "Hindi favourites")
        val close = song(1, "Raat Punjabi lofi", "Noor")
        val wrong = song(2, "Hindi Lo-Fi")
        val unlabeled = song(3, "Hawa", "Aman")
        assertEquals(listOf(close, unlabeled), mix.rank(listOf(wrong), listOf(unlabeled, close)))
        assertEquals(listOf("punjabi lofi songs", "Simran punjabi lofi songs"), mix.queries())
    }

    @Test fun searchContextRecognisesSynonymsAndDoesNotSendPrivateLabels() {
        val mix = SimilarSongs(seed, "Abhi's private Bollywood romantic playlist 2026")
        val similar = song(1, "Hindi Love", "Noor")
        assertEquals(listOf(similar), mix.rank(listOf(similar, song(2, "English Love"))))
        assertEquals(listOf("hindi romantic songs", "Simran hindi romantic songs"), mix.queries())
        assertEquals(listOf("Simran songs mix", "Savera songs"), model.queries())
        assertEquals(listOf("Simran songs mix"), model.queries(hasAlbumOverride = true))
    }

    @Test fun sourceAndSeedMustBeSafeToSearch() {
        assertTrue(SimilarSongs(local(1)).queries().isEmpty())
        assertTrue(SimilarSongs(seed.copy(id = "malformed")).queries().isEmpty())
        assertTrue(SimilarSongs(seed.copy(live = true)).queries().isEmpty())
        assertTrue(SimilarSongs(seed.copy(live = true)).rank(listOf(song(1, "New"))).isEmpty())
        assertTrue(SimilarSongs(seed.copy(artist = "", album = "")).queries().isEmpty())
    }

    @Test fun duplicateIdsVersionsLiveBlockedSkippedAndQueuedTracksAreRemoved() {
        val keep = song(1, "Raah")
        val denied = song(2, "Denied")
        val skipped = song(3, "Skipped")
        val queued = song(4, "Queued")
        val tracks = listOf(seed, seed.copy(id = keep.id, title = "Chann (Official Audio)"),
            song(5, "Chann (Remix)", "Another Artist"), song(6, "Live").copy(live = true),
            song(7, "Invalid").copy(id = "bad"), song(8, ""), denied, skipped, queued)
        val signals = SimilarSongs.Signals(skips = mapOf(skipped.id to 3))
        val result = model.rank(tracks.drop(2) + seed + song(9, "Chann (Official Audio)") + keep,
            listOf(keep, song(10, "RAAH - Lyrics")), signals, setOf(queued.id)) { it.id != denied.id }
        assertEquals(listOf(keep), result)
    }

    @Test fun explicitFilterRunsBeforeLimitAndKeepsEligibleFallbacks() {
        val pool = (1..8).map { song(it, "Song $it") }
        val denied = pool.take(5).map { it.id }.toSet()
        assertEquals(pool.drop(5).take(2), model.rank(pool, limit = 2) { it.id !in denied })
        assertTrue(model.rank(pool, limit = 0).isEmpty())
    }

    @Test fun recentlyHeardAndEarlySkippedSongsLoseToFreshSongs() {
        val recent = song(1, "Recently heard")
        val skipped = song(2, "Early skip")
        val fresh = song(3, "Fresh")
        val favourite = song(4, "Favourite")
        val signals = SimilarSongs.Signals(recent = setOf(recent.id), skips = mapOf(skipped.id to 1),
            favourites = setOf(favourite.id))
        assertEquals(listOf(favourite, fresh, recent, skipped),
            model.rank(listOf(skipped, recent, fresh, favourite), signals = signals))
    }

    @Test fun comparableArtistsAlternateWithoutDiscardingTheLastSongs() {
        val first = song(1, "Sunrise")
        val second = song(2, "Midday")
        val third = song(3, "Sunset")
        val other = song(4, "Moonrise", "Noor")
        val signals = SimilarSongs.Signals(relatedArtists = listOf("Noor"))
        assertEquals(listOf(first, other, second, third),
            model.rank(listOf(first, second, third, other), signals = signals))
    }

    @Test fun localOnlyNeverReturnsStreamsOrAnInvalidOrUnreadableUri() {
        val localSeed = local(1)
        val missing = local(2)
        val valid = local(3)
        val invalid = local(4).copy(localUri = "file:///wrong")
        val stream = song(5, "Online")
        val pool = listOf(localSeed, missing, invalid, valid, stream)
        assertEquals(listOf(valid), SimilarSongs(localSeed).rank(pool, listOf(stream)) { it != missing })
        assertEquals(listOf(localSeed, missing, valid), model.rank(pool, offline = true))
        assertEquals(listOf(stream), model.rank(pool))
    }

    @Test fun albumOverridesInfluenceRankingWithoutChangingOriginalMetadata() {
        val track = song(1, "Duet", "Noor", "Original")
        val signals = SimilarSongs.Signals(albums = mapOf(seed.id to "Custom", track.id to "custom"))
        assertEquals(listOf(track), model.rank(listOf(track), signals = signals))
        assertEquals("Original", track.album)
    }

    @Test fun unknownAlbumAndMissingArtistDoNotMatchEverything() {
        val blank = SimilarSongs(seed.copy(artist = "", album = ""))
        val unknown = song(1, "Other", "")
        assertTrue(blank.rank(listOf(unknown), listOf(song(2, "Unrelated", "Noor"))).isEmpty())
        assertFalse(blank.rank(listOf(unknown), signals = SimilarSongs.Signals(samePlaylist = setOf(unknown.id))).isEmpty())
    }

    @Test fun repeatedRefillsStayBoundedAndRespectEveryPreviousId() {
        val pool = (1..75).map { song(it, "Track $it") }
        val ids = mutableSetOf(seed.id)
        repeat(5) {
            val batch = model.rank(pool, excluded = ids, limit = 15)
            assertEquals(15, batch.size)
            assertTrue(batch.all { ids.add(it.id) })
        }
        assertTrue(model.rank(pool, excluded = ids).isEmpty())
    }
}
