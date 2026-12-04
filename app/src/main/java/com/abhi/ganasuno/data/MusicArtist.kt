package com.abhi.ganasuno.data

internal data class MusicArtist(val id: String, val name: String, val photoURL: String = "") {
    private companion object {
        val providerId = Regex("(UC[A-Za-z0-9_-]{22}|MPLA[A-Za-z0-9_-]{8,64})")
    }

    fun valid(): Boolean = id.matches(providerId) &&
        name.isNotBlank() && name.length <= 160 &&
        (photoURL.isEmpty() || (photoURL.startsWith("https://") && photoURL.length <= 1024))
}

internal object ArtistSelection {
    const val MIN = 3
    const val MAX = 8

    fun valid(artists: List<MusicArtist>): Boolean =
        artists.size in MIN..MAX && artists.all(MusicArtist::valid) &&
            artists.map { it.id }.toSet().size == artists.size
}
