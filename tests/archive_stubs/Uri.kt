package android.net

class Uri private constructor(private val raw: String) {
    val lastPathSegment: String? get() = java.net.URI(raw).path?.substringAfterLast('/')

    companion object {
        fun parse(value: String) = Uri(value)
    }
}
