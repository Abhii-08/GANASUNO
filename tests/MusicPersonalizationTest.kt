import com.abhi.ganasuno.data.ArtistSelection
import com.abhi.ganasuno.data.MusicArtist
import com.abhi.ganasuno.data.MusicRanking
import com.abhi.ganasuno.data.Song
import com.abhi.ganasuno.player.EndlessQueuePolicy

fun main() {
    val artists = (1..9).map { MusicArtist("UC" + it.toString().padStart(22, 'x'), "Artist $it") }
    check(!ArtistSelection.valid(artists.take(2)))
    check(ArtistSelection.valid(artists.take(3)))
    check(ArtistSelection.valid(artists.take(8)))
    check(!ArtistSelection.valid(artists))
    check(!ArtistSelection.valid(listOf(artists[0], artists[1], artists[0].copy(name = "Alternate name"))))
    check(!ArtistSelection.valid(listOf(artists[0], artists[1], MusicArtist("artist name", "Invalid"))))
    check(!artists.first().copy(photoURL = "file:///artist").valid())

    val seed = Song("seed", "Sad Punjabi Songs", artists[0].name, "", "")
    val chosen = Song("chosen", "Punjabi Love", artists[0].name, "", "")
    val skipped = chosen.copy(id = "skipped", title = "Punjabi Sad")
    val related = Song("related", "New Single", artists[1].name, "", "")
    val unrelated = Song("unrelated", "Other track", artists[2].name, "", "")
    check(MusicRanking.autoplayQuery(seed) == "punjabi sad songs")
    check(MusicRanking.autoplayQuery(seed.copy(title = "Track")) == "Artist 1 songs mix")
    check(MusicRanking.autoplayQuery(seed.copy(title = "Lo-Fi Mix")) == "lofi songs")
    check(MusicRanking.similarContext(seed, skipped) == 2)
    check(MusicRanking.artistMatch(chosen.copy(artist = "Artist 1 & Artist 2"), "Artist 1"))
    check(!MusicRanking.artistMatch(chosen.copy(artist = "Artist 10"), "Artist 1"))

    val result = MusicRanking.rank(
        listOf(unrelated, related, skipped, chosen, chosen, skipped.copy(id = "live", live = true)),
        listOf("Artist 1"), emptyList(), emptyList(), listOf("Punjabi music"), "pa",
        mapOf("skipped" to 5), listOf("Artist 2"),
    )
    check(result.map { it.id } == listOf("chosen", "related", "unrelated", "skipped"))
    check(EndlessQueuePolicy.fresh(listOf(chosen, related), listOf(related, unrelated),
        setOf("chosen"), Song::id).map { it.id } == listOf("related", "unrelated"))
    check(!EndlessQueuePolicy.shouldRefill(true, false, false, true, false, 0))
    check(!EndlessQueuePolicy.shouldRefill(true, true, false, false, false, 0))
    check(EndlessQueuePolicy.shouldRefill(true, true, false, true, false, 5))

    println("18 music personalization assertions passed")
}
