import com.abhi.ganasuno.ui.PlaylistGreeting as G
fun main() {
    var n = 0
    fun checkThat(ok: Boolean) { check(ok); n++ }
    for (hour in 0..23) {
        val greeting = when (hour) {
            in 5..11 -> "Good Morning"
            in 12..16 -> "Good Afternoon"
            else -> "Good Evening"
        }
        checkThat(G.greeting(hour) == greeting)
    }
    checkThat(G.initial(null) == null)
    checkThat(G.initial("123") == null)
    checkThat(G.initial("  élan") == "É")
    checkThat(G.initial("𐐨") == "𐐀")
    checkThat(G.initial("ßeta") == "S")
    checkThat(G.PERIOD_MS == 4000L && G.FLIP_MS in 650L..850L)
    for (step in 0..100) checkThat(G.angle(step/100f) in -90f..90f)
    checkThat(G.angle(0f)==0f && G.angle(.5f)==-90f && G.angle(1f)==0f)
    println("$n greeting and rotation JVM assertions passed")
}
