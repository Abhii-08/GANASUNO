package com.abhi.ganasuno.ui

/** Pure logic shared by the animation and JVM tests. */
object PlaylistGreeting {
    const val SOURCE_KEY = "ganasuno.playback.source.v37"
    const val PERIOD_MS = 4000L
    const val FLIP_MS = 750L

    fun greeting(hour: Int): String = when (hour) {
        in 5..11 -> "Good Morning"
        in 12..16 -> "Good Afternoon"
        else -> "Good Evening"
    }

    private val letter = Regex("\\p{L}")

    fun initial(username: String?): String? {
        val uppercase = username?.let { letter.find(it)?.value }?.uppercase() ?: return null
        return String(Character.toChars(uppercase.codePointAt(0)))
    }

    // The card reaches edge-on, swaps faces, then returns to a readable orientation.
    fun angle(fraction: Float): Float = if (fraction < .5f) fraction * 180f else (fraction - 1f) * 180f
}
